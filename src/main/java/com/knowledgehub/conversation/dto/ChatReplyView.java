package com.knowledgehub.conversation.dto;

/**
 * 提问的响应体。
 *
 * 为什么同时返回 userMessageId 与 assistantMessageId：
 *   前端在"乐观更新"之后需要用真实 id 替换本地临时 id，否则后续
 *   "引用这条消息做反馈"之类的功能会把临时 id 发给服务端。
 *   两个 id 都给，前端一次替换完，不需要再查一次会话详情。
 *
 * 为什么把整个 MessageView 返回而不是只返回文本：
 *   引用（sources）、拒答标记、用量、耗时都要一起给。分成多个请求取，
 *   就会出现"文本已经显示、引用还没到的中间态"。
 *
 * 注意拒答也是 200：
 *   refused=true 是产品的正常输出，不是接口故障。理由见 RefusalReason 类注释——
 *   用 4xx/5xx 会让前端错误提示、监控告警率、SLA 成功率统计全部失真。
 *   而"模型真的调不通"是 LLM_UNAVAILABLE(503)，那是另一回事。
 *
 * @param conversationId   会话 id（前端可能刚刚才创建它）
 * @param userMessageId    本轮用户消息的 id
 * @param assistantMessageId 本轮回答的 id（拒答时同样有，内容是不同的固定话术）
 * @param answer           回答视图，含引用
 */
public record ChatReplyView(
        long conversationId,
        long userMessageId,
        long assistantMessageId,
        MessageView answer) {
}
