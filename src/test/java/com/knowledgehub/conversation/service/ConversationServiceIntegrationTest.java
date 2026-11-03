package com.knowledgehub.conversation.service;

import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.conversation.chat.ChatCompletion;
import com.knowledgehub.conversation.chat.ChatCompletionClient;
import com.knowledgehub.conversation.dto.ChatReplyView;
import com.knowledgehub.conversation.dto.ChatRequest;
import com.knowledgehub.conversation.dto.ConversationDetailView;
import com.knowledgehub.conversation.dto.ConversationQuery;
import com.knowledgehub.conversation.dto.ConversationView;
import com.knowledgehub.conversation.dto.CreateConversationRequest;
import com.knowledgehub.conversation.enums.MessageRole;
import com.knowledgehub.retrieval.search.RetrievalService;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchResult;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import static org.mockito.Mockito.when;

/**
 * 会话 CRUD 与列表排序的集成测试。
 *
 * 排序是本类最值得测的一点：会话列表按 last_message_at DESC 排，
 * 而这一列**可以为 NULL**（新建但未提问）。MySQL 的 DESC 会把 NULL 排在最后，
 * 正好符合"没聊过的沉底"；H2 的行为与它不一致——这正是第 8 周去掉 H2、
 * 改用真实容器的原因之一：一个"排序看起来对"的测试在 H2 上可能是假绿。
 *
 * 另一个重点是"软删除后列表里消失、但消息行还在"：
 * 会话软删除不级联删消息（理由见 V8 脚本）。如果哪天有人给 messages 加了
 * deleted 列并级联，这里的断言会立刻失败。
 *
 * 会话的 last_message_at 只能由"提问"写出，所以本类复用了 ChatService。
 * 直接把这一列 UPDATE 上去会绕过被验证的业务规则（"提问会更新活跃时间"），
 * 测试就退化成"验证我自己写的 SQL"。
 */
class ConversationServiceIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ChatService chatService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 两个外部依赖都替换掉：ES 与付费模型服务。
     * 判据与第 8 周保留 FixedEmbeddingProvider 一致——外部服务不该成为测试依赖。
     */
    @MockitoBean
    private RetrievalService retrievalService;

    @MockitoBean
    private ChatCompletionClient completionClient;

    @Test
    @DisplayName("新建会话：标题为空时用占位标题，lastMessageAt 为空")
    void createWithDefaultTitle() {
        long userId = seedUser();

        ConversationView view = conversationService.create(userId, null);

        assertThat(view.title()).isEqualTo("新会话");
        // 有会话没消息是合法状态。用当前时间填充会让列表显示"刚刚聊过"
        assertThat(view.lastMessageAt()).isNull();
    }

    @Test
    @DisplayName("列表按最近活跃倒序；未提问的会话排在最后")
    void listOrdersByRecentActivity() {
        long userId = seedUser();
        long silent = createConversation(userId, "没聊过的");
        long older = createConversation(userId, "先聊的");
        long newer = createConversation(userId, "后聊的");

        stubRag("答案 [1]。");
        chatService.chat(userId, older, new ChatRequest("问题一", null, null));
        chatService.chat(userId, newer, new ChatRequest("问题二", null, null));

        PageResult<ConversationView> page = conversationService.list(userId, new ConversationQuery());

        assertThat(page.getRecords()).extracting(ConversationView::id)
                // newer 是后聊的，排第一；older 第二；silent 的 last_message_at 为 NULL，沉底。
                // 顺序断言依赖 MySQL 对 NULL 的 DESC 排序行为，这是有意绑定的。
                .containsExactly(newer, older, silent);
        assertThat(page.getTotal()).isEqualTo(3);
    }

    @Test
    @DisplayName("列表只返回自己的会话")
    void listIsScopedToOwner() {
        long mine = seedUser();
        long other = seedUser();
        createConversation(mine, "我的");
        createConversation(other, "别人的");

        PageResult<ConversationView> page = conversationService.list(mine, new ConversationQuery());

        assertThat(page.getRecords()).extracting(ConversationView::title).containsExactly("我的");
    }

    @Test
    @DisplayName("详情：消息按 id 升序，引用随回答一起返回")
    void detailReturnsMessagesInReadingOrder() {
        long userId = seedUser();
        long conversationId = createConversation(userId, "会话");
        stubRag("答案 [1]。");
        ChatReplyView reply = chatService.chat(userId, conversationId,
                new ChatRequest("支持哪些格式？", null, null));

        ConversationDetailView detail = conversationService.detail(userId, conversationId);

        assertThat(detail.messages()).extracting(view -> view.role())
                .containsExactly(MessageRole.USER.name(), MessageRole.ASSISTANT.name());
        assertThat(detail.messages().get(1).id()).isEqualTo(reply.assistantMessageId());
        assertThat(detail.messages().get(1).sources()).hasSize(1);
        assertThat(detail.messages().get(1).sources().get(0).citationNo()).isEqualTo(1);
        // USER 消息没有任何检索元数据
        assertThat(detail.messages().get(0).sources()).isEmpty();
        assertThat(detail.messages().get(0).hitCount()).isNull();
    }

    @Test
    @DisplayName("删除是软删除：列表里消失，但消息行仍在")
    void deleteIsSoft() {
        long userId = seedUser();
        long conversationId = createConversation(userId, "要删的");
        stubRag("答案 [1]。");
        chatService.chat(userId, conversationId, new ChatRequest("问题", null, null));

        conversationService.delete(userId, conversationId);

        assertThat(conversationService.list(userId, new ConversationQuery()).getRecords()).isEmpty();
        // deleted 写的是本行 id（第 3 周约定），不是 1
        assertThat(jdbcTemplate.queryForObject(
                "SELECT deleted FROM conversations WHERE id = ?", Long.class, conversationId))
                .isEqualTo(conversationId);
        // 消息不级联删：它们的可见性由"父会话是否可见"决定
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM messages WHERE conversation_id = ?",
                Integer.class, conversationId)).isEqualTo(2);
    }

    @Test
    @DisplayName("重复删除返回 404（对外接口缺少资源就该 404，不静默成功）")
    void deleteIsIdempotentFromClientView() {
        long userId = seedUser();
        long conversationId = createConversation(userId, "要删的");

        conversationService.delete(userId, conversationId);

        // 注意这与第 8 周 finishDelete 的"affected==0 返回 false"不同：
        // 那是内部清理任务的幂等（重试时会再调一次），这是对外接口——
        // 第二次删除时资源已不可见，按"不存在"处理才是对的语义。
        assertThatThrownBy(() -> conversationService.delete(userId, conversationId))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    }

    @Test
    @DisplayName("详情：别人的会话返回 404，不泄露它是否存在")
    void detailOfOthersConversationIsNotFound() {
        long owner = seedUser();
        long stranger = seedUser();
        long conversationId = createConversation(owner, "私密会话");

        assertThatThrownBy(() -> conversationService.detail(stranger, conversationId))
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

    private long createConversation(long userId, String title) {
        return conversationService.create(userId, new CreateConversationRequest(title)).id();
    }

    /**
     * 让 RAG 链路返回一条带合法引用的回答（检索 1 条命中，模型回答标注 [1]）。
     */
    private void stubRag(String answer) {
        SearchHit hit = new SearchHit(11L, 21L, 7L, "手册.pdf", 0, "内容", 1, 1, 0.9d);
        when(retrievalService.search(anyLong(), any())).thenReturn(
                new SearchResult(SearchMode.HYBRID, List.of(hit), 1, 1, 3L));
        when(completionClient.modelId()).thenReturn("test-fixed-chat");
        when(completionClient.complete(anyString(), anyList())).thenReturn(
                new ChatCompletion(answer, "test-fixed-chat", 500, 20));
    }
}
