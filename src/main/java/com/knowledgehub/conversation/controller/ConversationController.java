package com.knowledgehub.conversation.controller;

import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.conversation.dto.ChatReplyView;
import com.knowledgehub.conversation.dto.ChatRequest;
import com.knowledgehub.conversation.dto.ConversationDetailView;
import com.knowledgehub.conversation.dto.ConversationQuery;
import com.knowledgehub.conversation.dto.ConversationView;
import com.knowledgehub.conversation.dto.CreateConversationRequest;
import com.knowledgehub.conversation.service.ChatService;
import com.knowledgehub.conversation.service.ConversationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 问答接口。
 *
 * 路径设计：提问挂在会话的消息集合下（POST /conversations/{id}/messages），
 * 而不是 POST /chat?conversationId=。
 *   理由是"提问"在语义上就是"往这个会话里追加一条消息"——路径表达了这个事实后，
 *   前端不需要理解"chat"和"message"是两个东西；将来加"只发用户消息不生成回答"
 *   （比如占位/预填）时，也只是同一个集合下的不同动作，路径不用推翻重来。
 *   而 conversationId 作为路径参数还有一个好处：它是必填的，漏传会 404 而不是
 *   静默创建新会话或落到默认会话上——那两种降级行为都会让用户的问题
 *   跑到一个他没预期的会话里。
 *
 * 为什么没有 "新建会话并立即提问" 的合并接口：
 *   会话创建是纯数据库写（毫秒级），提问是秒级且可能失败。合并之后，
 *   一次模型超时会让整个请求失败，前端拿不到新建会话的 id——
 *   用户重试就会产生一堆空会话。分开两个请求，最坏情况是"会话建好了但问题没答上"，
 *   用户在那个会话里再问一次即可。这是刻意选择的不便利。
 *
 * 本类不暴露任何 userId 参数：身份只从登录态取（第 1 周的约定），
 * Service 层收显式 userId，Controller 是它唯一的来源。
 */
@RestController
@RequestMapping("/api/v1")
public class ConversationController {

    private final ConversationService conversationService;

    private final ChatService chatService;

    public ConversationController(ConversationService conversationService, ChatService chatService) {
        this.conversationService = conversationService;
        this.chatService = chatService;
    }

    /**
     * 新建会话。
     *
     * 201 + Location 由前端自己拼（本接口没有返回 Location 头）：
     * 客户端的下一步是"往这个会话提问"，而那个地址是
     * /conversations/{id}/messages，与资源本身的地址不同。
     * 返回一个指向 /conversations/{id} 的 Location 会让人以为可以直接 PUT 它。
     */
    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ConversationView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody(required = false) CreateConversationRequest request) {
        return ApiResponse.success(
                conversationService.create(currentUserId(principal), request));
    }

    @GetMapping("/conversations")
    public ApiResponse<PageResult<ConversationView>> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @ModelAttribute ConversationQuery query) {
        return ApiResponse.success(
                conversationService.list(currentUserId(principal), query));
    }

    /**
     * 会话详情：会话 + 全部消息 + 每条回答的引用。
     *
     * 一次取完而不是"先取消息列表、再按消息 id 逐个取引用"：
     * 后者是一个会话 20 条回答 = 20 次请求，而且前端要处理"部分引用已到"的中间态。
     */
    @GetMapping("/conversations/{conversationId}")
    public ApiResponse<ConversationDetailView> detail(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long conversationId) {
        return ApiResponse.success(
                conversationService.detail(currentUserId(principal), conversationId));
    }

    /**
     * 删除会话（软删除）。
     *
     * 204 而不是 200 + 空 body：删除成功没有任何信息要返回，
     * 而 200 会让前端去猜 body 里该有什么。
     */
    @DeleteMapping("/conversations/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long conversationId) {
        conversationService.delete(currentUserId(principal), conversationId);
    }

    /**
     * 就本会话提一个问题（RAG 主链路）。
     *
     * 为什么是 200 而不是 201：
     *   虽然它创建了两条消息，但客户端关心的是"回答内容"本身，
     *   不是"有新消息资源被创建"。返回 201 会引导前端去 Location 里找资源，
     *   而回答已经完整地放在 body 里了。
     *
     * 注意：拒答（知识库里没有相关内容）同样是 200，靠 body 里的
     * answer.refused 区分。详见 RefusalReason 的类注释。
     */
    @PostMapping("/conversations/{conversationId}/messages")
    public ApiResponse<ChatReplyView> chat(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long conversationId,
            @Valid @RequestBody ChatRequest request) {
        return ApiResponse.success(
                chatService.chat(currentUserId(principal), conversationId, request));
    }

    /**
     * 从登录态取 userId，取不到就是 401。
     *
     * 不用 SecurityContextHolder 直接取：@AuthenticationPrincipal 已经把它
     * 翻译成类型安全的 UserPrincipal。再走一次隐式上下文，等于把"当前用户"
     * 又藏回一个看不见的地方——而"Service 只收显式 userId"正是为了消除它。
     */
    private static Long currentUserId(UserPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no principal in context");
        }
        return principal.id();
    }
}
