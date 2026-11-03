package com.knowledgehub.conversation.service;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.conversation.chat.ChatCompletion;
import com.knowledgehub.conversation.chat.ChatCompletionClient;
import com.knowledgehub.conversation.chat.ChatTurn;
import com.knowledgehub.conversation.dto.ChatReplyView;
import com.knowledgehub.conversation.dto.ChatRequest;
import com.knowledgehub.conversation.dto.CitationView;
import com.knowledgehub.conversation.dto.ConversationView;
import com.knowledgehub.conversation.entity.Conversation;
import com.knowledgehub.conversation.entity.Message;
import com.knowledgehub.conversation.entity.MessageSource;
import com.knowledgehub.conversation.enums.MessageRole;
import com.knowledgehub.conversation.enums.RefusalReason;
import com.knowledgehub.conversation.mapper.ConversationMapper;
import com.knowledgehub.conversation.mapper.MessageMapper;
import com.knowledgehub.conversation.mapper.MessageSourceMapper;
import com.knowledgehub.retrieval.search.RetrievalService;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchResult;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RAG 主链路的集成测试：检索 → 组装上下文 → 调模型 → 校验引用 → 落库。
 *
 * 为什么 RetrievalService 与 ChatCompletionClient 都用 @MockitoBean 替换：
 *   两者都是**外部系统**（ES 与付费模型服务）。用真实 ES 需要先播种文档、解析、
 *   切分、向量化、建索引——那验证的是第 6~8 周已经单独测过的链路，
 *   却让本测试的失败原因变得无法定位（是检索错了还是落库错了？）。
 *   而真实模型服务按 token 计费、受限流影响、结果还带采样随机性，
 *   让测试依赖它等于让 CI 依赖第三方状态。
 *   这与第 8 周保留 FixedEmbeddingProvider 是同一条判据：
 *   边界上的外部服务用可控替身，替身之外的每一行都跑真实代码（真实 MySQL、
 *   真实 MyBatis XML、真实事务）。
 *
 * 检索本身的正确性由第 7 周的 RetrievalServiceImplTest 与索引测试覆盖，
 * 本类只关心"拿到 hits 之后发生了什么"。
 *
 * 为什么这一层测试不可省：
 *   引用编号与 chunk 的对应关系、拒答时是否还写引用、用户消息与回答是否
 *   在同一个事务语义下落地——这些跨表行为只在真实数据库上才能验证。
 *   单元测试无法发现"唯一索引 (message_id, citation_no) 冲突"这类问题。
 */
class ChatServiceIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private ChatService chatService;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ConversationMapper conversationMapper;

    @Autowired
    private MessageMapper messageMapper;

    @Autowired
    private MessageSourceMapper messageSourceMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private RetrievalService retrievalService;

    @MockitoBean
    private ChatCompletionClient completionClient;

    // ------------------------------------------------------------------
    // 正常路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("回答落库，引用按 [n] 映射到真实 chunk，quote_text 存原文")
    void answerIsPersistedWithCitations() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        SearchHit first = hit(11L, 21L, "产品手册.pdf", 0, "支持 PDF 与 Word。");
        SearchHit second = hit(12L, 21L, "产品手册.pdf", 1, "不支持 Excel。");
        stubRetrieval(first, second);
        stubAnswer("支持 PDF 与 Word [1]，不支持 Excel [2]。");

        ChatReplyView reply = chatService.chat(userId, conversationId,
                new ChatRequest("支持哪些格式？", null, null));

        assertThat(reply.answer().refused()).isFalse();
        assertThat(reply.answer().sources()).hasSize(2);
        CitationView cite1 = reply.answer().sources().get(0);
        assertThat(cite1.citationNo()).isEqualTo(1);
        assertThat(cite1.chunkId()).isEqualTo(11L);
        assertThat(cite1.documentName()).isEqualTo("产品手册.pdf");
        // quote_text 来自召回结果而非模型输出：引用是"对当时原文的承诺"
        assertThat(cite1.quoteText()).isEqualTo("支持 PDF 与 Word。");
        assertThat(cite1.pageStart()).isEqualTo(3);
        assertThat(cite1.pageEnd()).isEqualTo(5);

        // 数据库里的三张表都要对上：messages 两条、message_sources 两条
        assertThat(countMessages(conversationId)).isEqualTo(2);
        assertThat(countSources(reply.assistantMessageId())).isEqualTo(2);

        MessageSource stored = messageSourceMapper.selectByMessageIds(
                List.of(reply.assistantMessageId())).get(0);
        assertThat(stored.getChunkId()).isEqualTo(11L);
        assertThat(stored.getQuoteText()).isEqualTo("支持 PDF 与 Word。");
        assertThat(stored.getDocumentName()).isEqualTo("产品手册.pdf");
    }

    @Test
    @DisplayName("首轮提问把占位标题换成问题摘要")
    void firstQuestionNamesTheConversation() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        stubRetrieval(hit(11L, 21L, "手册.pdf", 0, "内容"));
        stubAnswer("答案 [1]。");

        chatService.chat(userId, conversationId,
                new ChatRequest("解析器支持哪些文件格式", null, null));

        Conversation conversation = conversationMapper.selectById(conversationId);
        assertThat(conversation.getTitle()).isEqualTo("解析器支持哪些文件格式");
        assertThat(conversation.getLastMessageAt()).isNotNull();
    }

    @Test
    @DisplayName("第二轮会把上一轮历史带进 prompt，并剥离其中的引用标记")
    void secondTurnCarriesHistoryWithoutCitationMarkers() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        // 手工播种上一轮：一条问、一条答，回答里带 [2]
        insertMessage(conversationId, MessageRole.USER, "支持哪些格式？");
        insertMessage(conversationId, MessageRole.ASSISTANT, "支持 PDF [2]。");

        stubRetrieval(hit(11L, 21L, "手册.pdf", 0, "内容"));
        stubAnswer("也支持 Word [1]。");

        chatService.chat(userId, conversationId, new ChatRequest("那 Word 呢？", null, null));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatTurn>> captor = ArgumentCaptor.forClass(List.class);
        verify(completionClient).complete(anyString(), captor.capture());

        List<ChatTurn> turns = captor.getValue();
        // 历史 2 条 + 本轮问题 1 条
        assertThat(turns).hasSize(3);
        assertThat(turns.get(0).content()).isEqualTo("支持哪些格式？");
        // 上一轮的 [2] 指上一轮的上下文，本轮编号完全重排，必须剥离
        assertThat(turns.get(1).content()).isEqualTo("支持 PDF。");
        assertThat(turns.get(2).content()).isEqualTo("那 Word 呢？");
        assertThat(turns.get(2).role()).isEqualTo(MessageRole.USER);
    }

    // ------------------------------------------------------------------
    // 拒答路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("检索无召回：不调模型，直接 NO_CONTEXT 拒答")
    void noRecallRefusesWithoutCallingModel() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        stubRetrieval();

        ChatReplyView reply = chatService.chat(userId, conversationId,
                new ChatRequest("完全无关的问题", null, null));

        assertThat(reply.answer().refused()).isTrue();
        assertThat(reply.answer().refusalReason()).isEqualTo(RefusalReason.NO_CONTEXT.code());
        assertThat(reply.answer().content())
                .isEqualTo(RefusalReason.NO_CONTEXT.userMessage());
        assertThat(reply.answer().sources()).isEmpty();
        // 省掉一次按 token 计费的调用——这是拒答路径最实际的收益
        verify(completionClient, never()).complete(anyString(), anyList());
        // 拒答仍然是"正常返回"：用户消息与回答都落库，history 保持完整
        assertThat(countMessages(conversationId)).isEqualTo(2);
    }

    @Test
    @DisplayName("模型没标引用：整条替换为固定话术，且不写引用")
    void answerWithoutCitationIsRefused() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        stubRetrieval(hit(11L, 21L, "手册.pdf", 0, "内容"));
        stubAnswer("这是一个完全没有来源标注的回答。");

        ChatReplyView reply = chatService.chat(userId, conversationId,
                new ChatRequest("问题", null, null));

        assertThat(reply.answer().refused()).isTrue();
        assertThat(reply.answer().refusalReason()).isEqualTo(RefusalReason.NO_CITATION.code());
        // 原始回答不落库：它没有来源，留着就等于允许"无出处的结论"进入历史
        assertThat(reply.answer().content())
                .isEqualTo(RefusalReason.NO_CITATION.userMessage());
        assertThat(countSources(reply.assistantMessageId())).isZero();
    }

    @Test
    @DisplayName("引用全部越界：INVALID_CITATION 拒答")
    void allInvalidCitationsAreRefused() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        stubRetrieval(hit(11L, 21L, "手册.pdf", 0, "内容"));
        stubAnswer("结论 [7]。");

        ChatReplyView reply = chatService.chat(userId, conversationId,
                new ChatRequest("问题", null, null));

        assertThat(reply.answer().refusalReason()).isEqualTo(RefusalReason.INVALID_CITATION.code());
        assertThat(countSources(reply.assistantMessageId())).isZero();
    }

    @Test
    @DisplayName("部分引用越界：保留合法引用，回答仍然可用")
    void partialInvalidCitationsKeepValidOnes() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        stubRetrieval(hit(11L, 21L, "手册.pdf", 0, "内容"));
        stubAnswer("结论 [1]，另外 [7]。");

        ChatReplyView reply = chatService.chat(userId, conversationId,
                new ChatRequest("问题", null, null));

        assertThat(reply.answer().refused()).isFalse();
        assertThat(reply.answer().sources()).hasSize(1);
        assertThat(reply.answer().sources().get(0).citationNo()).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 权限与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("别人的会话一律 404（不暴露它是否存在）")
    void otherUsersConversationIsNotFound() {
        long owner = seedUser();
        long stranger = seedUser();
        long conversationId = createConversation(owner);

        assertThatThrownBy(() -> chatService.chat(stranger, conversationId,
                new ChatRequest("问题", null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        // 越权请求不该留下任何痕迹
        assertThat(countMessages(conversationId)).isZero();
    }

    @Test
    @DisplayName("已删除的会话无法继续提问")
    void deletedConversationIsNotFound() {
        long userId = seedUser();
        long conversationId = createConversation(userId);
        conversationService.delete(userId, conversationId);

        assertThatThrownBy(() -> chatService.chat(userId, conversationId,
                new ChatRequest("问题", null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    }

    // ------------------------------------------------------------------
    // 播种与断言辅助
    // ------------------------------------------------------------------

    private long seedUser() {
        String username = "u-" + System.nanoTime();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status) "
                        + "VALUES (?, ?, 'hash', 'U', 1)", username, username + "@example.com");
        return jdbcTemplate.queryForObject(
                "SELECT id FROM users WHERE username = ?", Long.class, username);
    }

    private long createConversation(long userId) {
        ConversationView view = conversationService.create(userId, null);
        return view.id();
    }

    private void insertMessage(long conversationId, MessageRole role, String content) {
        Message message = new Message();
        message.setConversationId(conversationId);
        message.setRole(role.name());
        message.setContent(content);
        message.setRefused(false);
        messageMapper.insert(message);
    }

    /** 固定一条 chunk 的命中结果。页码用 3~5 覆盖"跨页"分支。 */
    private static SearchHit hit(long chunkId, long documentId, String documentName,
                                int chunkIndex, String content) {
        return new SearchHit(chunkId, documentId, 7L, documentName, chunkIndex,
                content, 3, 5, 0.91d);
    }

    private void stubRetrieval(SearchHit... hits) {
        when(retrievalService.search(anyLong(), any())).thenReturn(
                new SearchResult(SearchMode.HYBRID, List.of(hits), hits.length, hits.length, 8L));
    }

    private void stubAnswer(String content) {
        when(completionClient.modelId()).thenReturn("test-fixed-chat");
        when(completionClient.complete(anyString(), anyList())).thenReturn(
                new ChatCompletion(content, "test-fixed-chat", 800, 40));
    }

    private int countMessages(long conversationId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM messages WHERE conversation_id = ?",
                Integer.class, conversationId);
        return count == null ? 0 : count;
    }

    private int countSources(long messageId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM message_sources WHERE message_id = ?",
                Integer.class, messageId);
        return count == null ? 0 : count;
    }
}
