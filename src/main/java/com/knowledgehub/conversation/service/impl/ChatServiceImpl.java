package com.knowledgehub.conversation.service.impl;

import com.knowledgehub.common.web.RequestContext;
import com.knowledgehub.conversation.acl.ConversationGuard;
import com.knowledgehub.conversation.chat.ChatCompletion;
import com.knowledgehub.conversation.chat.ChatCompletionClient;
import com.knowledgehub.conversation.citation.CitationBinder;
import com.knowledgehub.conversation.citation.CitationBinding;
import com.knowledgehub.conversation.citation.CitationRef;
import com.knowledgehub.conversation.config.ChatProperties;
import com.knowledgehub.conversation.dto.ChatReplyView;
import com.knowledgehub.conversation.dto.ChatRequest;
import com.knowledgehub.conversation.dto.MessageView;
import com.knowledgehub.conversation.entity.Conversation;
import com.knowledgehub.conversation.entity.Message;
import com.knowledgehub.conversation.entity.MessageSource;
import com.knowledgehub.conversation.enums.MessageRole;
import com.knowledgehub.conversation.enums.RefusalReason;
import com.knowledgehub.conversation.mapper.ConversationMapper;
import com.knowledgehub.conversation.mapper.MessageMapper;
import com.knowledgehub.conversation.mapper.MessageSourceMapper;
import com.knowledgehub.conversation.rag.AssembledContext;
import com.knowledgehub.conversation.rag.ContextAssembler;
import com.knowledgehub.conversation.rag.ContextSnippet;
import com.knowledgehub.conversation.rag.RagPrompt;
import com.knowledgehub.conversation.rag.RagPromptBuilder;
import com.knowledgehub.conversation.service.ChatService;
import com.knowledgehub.conversation.util.ConversationTitle;
import com.knowledgehub.retrieval.dto.RetrievalQuery;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchResult;
import com.knowledgehub.retrieval.search.RetrievalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * RAG 问答主链路。
 *
 * ============================ 一、为什么是三段式 ============================
 *
 * 一次问答由三种性质完全不同的操作拼成：
 *   A. 纯数据库写（落用户消息、落回答、落引用）—— 毫秒级，需要事务
 *   B. 网络调用（ES 检索、模型生成）—— 秒级，绝对不能进事务
 *   C. 纯计算（组装上下文、拼 prompt、校验引用）—— 微秒级，无副作用
 *
 * 如果图省事把整个方法包一个 @Transactional：
 *   一次问答会持有一个数据库连接与一个行锁，长达"模型生成时间 + 60 秒超时"。
 *   十个并发提问就能把连接池占满（默认 10），此时所有其它接口——
 *   包括登录、文档列表——都会因为拿不到连接而超时。
 *   也就是说：**模型慢会连带整个服务不可用**，而这两件事本该毫无关系。
 *   这是把网络 IO 圈进事务最典型的后果，第 4 周上传接口踩过同类的坑。
 *
 * 所以事务边界是程序化控制的（{@link TransactionTemplate}），而不是声明式的：
 *   {@code @Transactional} 无法表达"方法内只有中间两段在事务里"，
 *   而拆成两个 bean 会把"一次问答的时序"拆散到两个文件里——
 *   时序恰恰是这个类最需要一眼看完的东西。
 *
 * 为什么平台事务管理器是自己注入并构造 TransactionTemplate，而不是直接注入
 * Spring Boot 自动配置的 TransactionTemplate bean：
 *   我们要显式设置超时。Boot 的默认模板没有超时（等于无限等），
 *   而"一个数据库 UPDATE 卡住导致请求永不返回"是完全可能发生的
 *   （锁等待、网络分区）。5 秒超时保证最坏情况有界。
 *   顺带也避免了对"自动配置是否恰好存在"的隐式依赖。
 *
 * ============================ 二、为什么用户消息先落库 ============================
 *
 * 顺序是：落用户消息 → 检索 → 调模型 → 落回答。
 * 如果改成"模型成功之后一起落库"，那么模型超时（60 秒后 503）时，
 * 用户刷新页面会看不到自己刚问的问题——他会以为"提交失败了"，
 * 于是再问一遍，而实际上第一次的请求已经在服务端跑完了 60 秒。
 * 先落用户消息，最坏情况下留下的是"有问无答"：这是真实发生过的对话状态，
 * 模型在下一轮也能理解（它看到用户问了一个没有得到回答的问题）。
 *
 * ============================ 三、拒答为什么是正常返回 ============================
 *
 * 拒答走 HTTP 200 + refused=true，不是 4xx/5xx。理由在 RefusalReason 的类注释里：
 * "知识库里没有相关内容"是产品输出，不是接口故障。
 * 如果把它做成 500，监控的告警率、SLA 的成功率、前端的错误提示会全部失真——
 * 用户问了个库外的问题，运维却收到告警。
 */
@Service
public class ChatServiceImpl implements ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatServiceImpl.class);

    /**
     * 单个数据库事务的超时（秒）。
     *
     * 5 秒的依据：这两段事务各自最多 1 条 INSERT + 1 条 UPDATE + 一次批量 INSERT
     * （最多 8 行），正常在 10 毫秒内完成。5 秒意味着"已经严重不正常"，
     * 此时宁可让这次请求失败，也不要把连接和锁继续占着——
     * 因为后面还有别的请求在等连接池。
     */
    private static final int TX_TIMEOUT_SECONDS = 5;

    private final ConversationGuard guard;

    private final ConversationMapper conversationMapper;

    private final MessageMapper messageMapper;

    private final MessageSourceMapper messageSourceMapper;

    private final RetrievalService retrievalService;

    private final ContextAssembler contextAssembler;

    private final RagPromptBuilder promptBuilder;

    private final CitationBinder citationBinder;

    private final ChatCompletionClient completionClient;

    private final ChatProperties properties;

    private final TransactionTemplate itemTransaction;

    public ChatServiceImpl(
            ConversationGuard guard,
            ConversationMapper conversationMapper,
            MessageMapper messageMapper,
            MessageSourceMapper messageSourceMapper,
            RetrievalService retrievalService,
            ContextAssembler contextAssembler,
            RagPromptBuilder promptBuilder,
            CitationBinder citationBinder,
            ChatCompletionClient completionClient,
            ChatProperties properties,
            PlatformTransactionManager transactionManager) {
        this.guard = guard;
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.messageSourceMapper = messageSourceMapper;
        this.retrievalService = retrievalService;
        this.contextAssembler = contextAssembler;
        this.promptBuilder = promptBuilder;
        this.citationBinder = citationBinder;
        this.completionClient = completionClient;
        this.properties = properties;
        this.itemTransaction = new TransactionTemplate(transactionManager);
        this.itemTransaction.setTimeout(TX_TIMEOUT_SECONDS);
    }

    @Override
    public ChatReplyView chat(Long userId, Long conversationId, ChatRequest request) {
        long startedAt = System.currentTimeMillis();
        String question = request.question().trim();
        ChatProperties.Rag rag = properties.getRag();

        // ---------- 阶段 0：读（会话归属 + 历史） ----------
        //
        // 历史必须在"写入本轮用户消息"之前取。否则本轮问题会出现在历史里，
        // 随后又被作为"当前问题"追加一次，模型会看到同一个问题连着问了两遍，
        // 表现为回答开始复述或反问"你已经问过了"。
        // 这个顺序错误不会报任何错，只会让回答质量莫名下降，所以单独注明。
        Conversation conversation = guard.requireOwned(userId, conversationId);
        List<Message> history = loadHistory(conversationId, rag.getHistoryTurns());

        // ---------- 阶段 1：写用户消息（短事务） ----------
        LocalDateTime askedAt = LocalDateTime.now(ZoneOffset.UTC);
        Message userMessage = buildUserMessage(conversationId, question, askedAt);
        // 首轮提问时把占位标题换成问题摘要。null 表示"本次不动标题"。
        String autoTitle = ConversationTitle.isPlaceholder(conversation.getTitle())
                ? ConversationTitle.summarize(question)
                : null;

        itemTransaction.executeWithoutResult(status -> {
            messageMapper.insert(userMessage);
            int touched = conversationMapper.touchLastMessage(
                    conversationId, askedAt, askedAt, autoTitle);
            if (touched == 0) {
                // 会话在"校验归属"与"写消息"之间被并发删除了。
                // 不抛异常：用户消息已经落库，此时回滚只会让用户丢掉自己刚问的问题，
                // 而这条消息本身没有错。留下一个 lastMessageAt 没更新的会话是无害的
                // （它已经不可见了，所有读取都以 deleted = 0 为前提）。
                log.warn("conversation disappeared while recording user message: id={}", conversationId);
            }
        });

        // ---------- 阶段 2：检索 + 模型调用（无事务，含网络 IO） ----------
        SearchMode mode = SearchMode.parse(request.mode());
        int topK = resolveTopK(request.topK(), rag.getTopK());
        SearchResult searchResult = retrievalService.search(
                userId, new RetrievalQuery(question, mode.name(), topK));
        AssembledContext context = contextAssembler.assemble(searchResult.hits());

        CitationBinding binding = null;
        RefusalReason refusal = null;
        ChatCompletion completion = null;

        if (context.size() < rag.getMinHits()) {
            // 无召回就拒答，不调模型。省掉一次几千 token 的付费调用，
            // 而且这次调用的结果本来也会因为"没有引用"被判 NO_CITATION——
            // 两条路都会拒答，区别只在于是否白花一次钱和十秒钟。
            refusal = RefusalReason.NO_CONTEXT;
            log.info("refused before model call: conversationId={}, hits={}, minHits={}",
                    conversationId, searchResult.hits().size(), rag.getMinHits());
        } else {
            RagPrompt prompt = promptBuilder.build(question, history, context);
            completion = completionClient.complete(prompt.systemPrompt(), prompt.turns());
            binding = citationBinder.bind(completion.content(), context);
            if (binding.isRefused()) {
                refusal = binding.refusal();
            }
        }

        // 延迟只算到"拿到可展示内容"为止，不含落库。
        // 含落库的话，这个数字里混进了数据库抖动，而它本该反映"用户等了多久"。
        int latencyMs = (int) (System.currentTimeMillis() - startedAt);

        // ---------- 阶段 3：写回答与引用（短事务） ----------
        LocalDateTime answeredAt = LocalDateTime.now(ZoneOffset.UTC);
        boolean refused = refusal != null;
        String answerContent = refused ? refusal.userMessage() : completion.content();

        Message answer = new Message();
        answer.setConversationId(conversationId);
        answer.setRole(MessageRole.ASSISTANT.name());
        answer.setContent(answerContent);
        answer.setRetrievalMode(searchResult.mode().name());
        answer.setRefused(refused);
        answer.setRefusalReason(refused ? refusal.code() : null);
        answer.setHitCount(searchResult.hits().size());
        answer.setContextCharCount(context.totalChars());
        answer.setModel(completion == null ? null : completion.model());
        answer.setPromptTokens(completion == null ? null : completion.promptTokens());
        answer.setCompletionTokens(completion == null ? null : completion.completionTokens());
        answer.setLatencyMs(latencyMs);
        answer.setRequestId(RequestContext.getRequestId());

        // 拒答时不落引用：拒答的意思是"这条回答不基于任何来源"，
        // 此时如果还留着绑定到上下文里的引用，前端会渲染出一段"没有结论但有来源"的怪东西。
        List<MessageSource> sources = refused
                ? List.of()
                : toSources(binding.refs(), answeredAt);

        itemTransaction.executeWithoutResult(status -> {
            messageMapper.insert(answer);
            if (!sources.isEmpty()) {
                // messageId 只能在这里补：自增主键在 insert 之后才回填。
                // 这也是 CitationBinder 不直接产出实体的原因（见 CitationRef 注释）。
                for (MessageSource source : sources) {
                    source.setMessageId(answer.getId());
                }
                int inserted = messageSourceMapper.insertBatch(sources);
                if (inserted != sources.size()) {
                    // 批量 INSERT 的影响行数与入参条数不等，说明有一部分没写进去。
                    // 抛异常让事务回滚：一条回答的引用不完整，比没有回答更危险——
                    // 用户会以为"只有这么几个来源"，而我们无法从数据上分辨这一点。
                    throw new IllegalStateException("citation batch insert mismatch: expected="
                            + sources.size() + ", actual=" + inserted);
                }
            }
            conversationMapper.touchLastMessage(conversationId, answeredAt, answeredAt, null);
        });

        log.info("chat answered: conversationId={}, mode={}, hits={}, contextSnippets={}, "
                        + "contextChars={}, citations={}, refused={}, refusalReason={}, "
                        + "model={}, latencyMs={}",
                conversationId, searchResult.mode(), searchResult.hits().size(),
                context.size(), context.totalChars(),
                sources.size(), refused, refused ? refusal.code() : null,
                answer.getModel(), latencyMs);

        return new ChatReplyView(
                conversationId,
                userMessage.getId(),
                answer.getId(),
                MessageView.from(answer, sources));
    }

    /**
     * 取最近若干轮历史。
     *
     * 为什么是 turns × 2：一轮 = 1 问 + 1 答。数据库里每个消息一行，
     * 所以"3 轮"对应 6 条消息。写成 turns × 2 而不是让调用方算，
     * 是因为"一轮等于两条"这个换算一旦散落，就会出现"配了 3 轮实际只带 3 条消息"
     * 这种看起来没问题的偏差——3 条消息里最后一条是用户问题，
     * 相当于只带了一个半轮，指代解析会失效。
     *
     * historyTurns = 0 时不查库：单轮模式是个明确的配置选择，
     * 不该为它多发一次查询。
     */
    private List<Message> loadHistory(Long conversationId, int historyTurns) {
        if (historyTurns <= 0) {
            return List.of();
        }
        return messageMapper.selectRecent(conversationId, historyTurns * 2);
    }

    /**
     * 归一化召回条数。
     *
     * 为什么客户端传的 topK 要压回配置值，而不是只用配置值：
     *   评测期（第 10 周）需要按请求比较不同 topK 的效果，所以参数要能透传。
     * 为什么必须压回而不是放开：
     *   上下文最多进 maxContextChunks 条，但**检索**的 topK 越大，
     *   ES 要跑的 kNN 候选越多、延迟越高。放任客户端传 1000，
     *   等于开了一个"用一次请求拖慢检索集群"的口子。
     *   min 而不是直接忽略，是为了让"传了更小的值"生效——
     *   那是合法的调优方向。
     */
    private static int resolveTopK(Integer requested, int configured) {
        if (requested == null || requested < 1) {
            return configured;
        }
        return Math.min(requested, configured);
    }

    private static Message buildUserMessage(Long conversationId, String question, LocalDateTime createdAt) {
        Message message = new Message();
        message.setConversationId(conversationId);
        message.setRole(MessageRole.USER.name());
        message.setContent(question);
        // USER 消息不参与引用校验，refused 明确置 false 而不是留给数据库默认值：
        // 实体字段与列默认值保持一致，读出来再写回去不会产生"值没变但看起来变了"的困惑。
        message.setRefused(false);
        return message;
    }

    /**
     * 把校验通过的引用转成实体（除 messageId 外的全部字段）。
     *
     * quote_text 用的是 hit.content()（召回时的原始全文），而不是
     * snippet.text()（可能被字符预算截断过的版本）。引用展示的目的是让用户核对原文，
     * 存截断版会让"核对"永远差一截。
     */
    private static List<MessageSource> toSources(List<CitationRef> refs, LocalDateTime createdAt) {
        List<MessageSource> sources = new ArrayList<>(refs.size());
        for (CitationRef ref : refs) {
            ContextSnippet snippet = ref.snippet();
            SearchHit hit = snippet.hit();

            MessageSource source = new MessageSource();
            source.setCitationNo(ref.citationNo());
            source.setChunkId(hit.chunkId());
            source.setDocumentId(hit.documentId());
            source.setKbId(hit.kbId());
            // document_name 在库里是 NOT NULL。索引里的名字理论上总有值，
            // 但 ES 文档缺字段时取出来就是 null——空串比让整个事务因为约束失败而回滚好，
            // 而且这种"名字丢了"的情况会在页面上立刻显眼，不会长期潜伏。
            source.setDocumentName(hit.documentName() == null ? "" : hit.documentName());
            source.setChunkIndex(hit.chunkIndex());
            source.setPageStart(hit.pageStart());
            source.setPageEnd(hit.pageEnd());
            source.setQuoteText(hit.content());
            source.setScore(hit.score());
            source.setCreatedAt(createdAt);
            sources.add(source);
        }
        return sources;
    }
}
