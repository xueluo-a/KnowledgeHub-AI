package com.knowledgehub.conversation.chat;

/**
 * 一次模型调用的结果。
 *
 * 为什么把 token 用量带出来：
 *   它是"这次问答花了多少钱"的唯一直接证据。RAG 的成本大头是输入 token
 *   （8 条上下文动辄几千 token），而输入 token 数完全由我们的上下文预算决定。
 *   把它落库，才能在第 10 周回答"调小上下文预算能省多少钱、掉了多少召回"。
 *   如果只在日志里打，做这类分析就得去扒日志。
 *
 * 为什么没有 finishReason：
 *   V2 不做流式、不做 tool call，finishReason 只在"被 maxTokens 截断"时有用。
 *   而那种情况表现为"回答突然断在半句"，从文本本身就能看出来，
 *   不需要一个字段来告诉调用方。真需要时再加，比现在带一个没人读的字段好。
 *
 * @param content          回答正文，含 [1][2] 这类引用标记（模型被要求按此格式作答）
 * @param model            实际生成该回答的模型标识；上游没返回时用配置里的模型名兜底
 * @param promptTokens     输入 token 数，上游未返回时为 null
 * @param completionTokens 输出 token 数，上游未返回时为 null
 */
public record ChatCompletion(
        String content,
        String model,
        Integer promptTokens,
        Integer completionTokens) {
}
