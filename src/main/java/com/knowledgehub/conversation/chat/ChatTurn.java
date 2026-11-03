package com.knowledgehub.conversation.chat;

import com.knowledgehub.conversation.enums.MessageRole;

/**
 * 一轮对话（发给模型的一条消息）。
 *
 * 为什么不直接用 Spring AI 的 Message 接口做参数：
 *   那会把 "conversation 模块依赖哪个 LLM 框架" 变成公开契约。
 *   现在 ChatCompletionClient 的实现随时可以换成别的 HTTP 客户端（甚至换成
 *   一个本地推理进程），只要它接受 String + List&lt;ChatTurn&gt;。
 *   这不是为换而换——第 10 周评测可能需要临时接一个不同的模型做对比，
 *   那时只改一个实现类，不动 prompt 组装与引用校验的任何一行。
 *
 * 为什么只保留 USER / ASSISTANT 两种角色：
 *   SYSTEM 由调用方通过独立参数传（只有一段，且必须放在最前面）；
 *   TOOL 在 V2 范围外。用一个只想表达两种取值的 record，比复用一个
 *   有四种取值的枚举更安全——后者会让"历史里能不能出现 SYSTEM"变成一个
 *   需要额外校验的问题。
 */
public record ChatTurn(MessageRole role, String content) {

    public static ChatTurn user(String content) {
        return new ChatTurn(MessageRole.USER, content);
    }

    public static ChatTurn assistant(String content) {
        return new ChatTurn(MessageRole.ASSISTANT, content);
    }
}
