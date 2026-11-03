package com.knowledgehub.conversation.service;

import com.knowledgehub.conversation.dto.ChatReplyView;
import com.knowledgehub.conversation.dto.ChatRequest;

/**
 * RAG 问答。
 *
 * 为什么它是独立接口，而不是 ConversationService 上的一个方法：
 *   调用它会产生两次模型/检索外部调用、几秒延迟、以及两种"非错误但也不算成功"的
 *   结局（拒答）。把它挂在 CRUD 接口旁边，很容易被当成"顺手调一下"的廉价操作。
 *   独立接口 + 独立的失败语义，是让调用方意识到"这条路径很贵"的第一道提示。
 *
 * 本接口没有"流式"版本：SSE 在 V2 范围外。将来加的时候会是
 * {@code SseEmitter chatStream(...)} 另一个方法，而不是把返回值改成 Flux——
 * 那会迫使所有调用方（包括测试）都去理解响应式类型。
 */
public interface ChatService {

    /**
     * 就某会话提一个问题，返回带引用的回答。
     *
     * 行为约定（这些是调用方需要知道的，不该藏在实现里）：
     *   1) 用户消息先落库，再调模型。模型失败（503）时用户消息仍然存在——
     *      用户刷新页面能看到自己问过什么，而不是"问题消失了"。
     *   2) 检索无召回时**不调用模型**，直接返回拒答（refused=true，HTTP 200）。
     *   3) 模型调不通（超时/限流/鉴权）抛 LLM_UNAVAILABLE(503)，不写助手消息。
     *   4) 回答里的引用全部经服务端校验；一条合法引用都没有则整条替换为固定拒答话术。
     *
     * @param userId         当前登录用户（Service 层只收显式参数，不读 SecurityContext）
     * @param conversationId 目标会话，必须是该用户的
     * @throws com.knowledgehub.common.exception.BusinessException
     *         404 会话不存在/不属于该用户；503 模型不可用
     */
    ChatReplyView chat(Long userId, Long conversationId, ChatRequest request);
}
