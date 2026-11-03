package com.knowledgehub.conversation.chat;

import java.util.List;

/**
 * 模型调用的边界（对话模块里唯一会碰 LLM 的地方）。
 *
 * 为什么要有这层接口，而不是在 ChatService 里直接注入 ChatModel：
 *   1) 测试不可能每次问答都真的调一次付费模型——那会让测试套件按 token 计费、
 *      受上游限流影响，而且同一个测试两次运行的结果可能不同（模型有采样）。
 *      这与第 8 周保留 FixedEmbeddingProvider 是同一条判据：
 *      外部付费服务不该成为测试的依赖。测试侧的确定性实现放在 src/test，
 *      生产侧只有 SpringAiChatCompletionClient 一个实现。
 *   2) 异常翻译需要一个位置。"上游 429 / 超时 / key 失效"要统一变成
 *      业务上的 LLM_UNAVAILABLE(503)，而不是让 Spring AI 的异常类型
 *      穿透到 Service 和 Controller。
 *   3) 日志脱敏需要一个位置。prompt 里含文档原文，绝不能打出来；
 *      把它收在实现类里，就能用一行注释把这条规矩钉死在唯一的出口上。
 *
 * 为什么参数是"一段 system + 一串对话"，而不是一个 Prompt 对象：
 *   这是 RAG 的最小完备形态——system 定规则与上下文，turns 是历史与当前问题。
 *   暴露更通用的 Prompt 抽象，等于允许调用方往里面塞任意角色的消息，
 *   那 system 只能有一条、必须排在最前这些约束就要靠调用方自觉。
 */
public interface ChatCompletionClient {

    /**
     * 发起一次同步调用。
     *
     * @param systemPrompt system 消息全文。包含回答规则与本轮检索到的上下文块。
     * @param turns        按时间正序排列的对话消息，最后一条必须是本轮用户问题。
     * @return 模型回答与用量统计
     * @throws com.knowledgehub.common.exception.BusinessException
     *         上游不可用（超时、限流、鉴权失败、返回空内容）时抛 LLM_UNAVAILABLE
     */
    ChatCompletion complete(String systemPrompt, List<ChatTurn> turns);

    /** 当前配置的模型标识，用于日志与落库兜底。 */
    String modelId();
}
