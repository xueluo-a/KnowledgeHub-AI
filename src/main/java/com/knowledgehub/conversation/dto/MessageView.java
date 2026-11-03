package com.knowledgehub.conversation.dto;

import com.knowledgehub.conversation.entity.Message;
import com.knowledgehub.conversation.entity.MessageSource;
import com.knowledgehub.conversation.enums.MessageRole;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 一条消息的对外视图。
 *
 * 为什么 USER 与 ASSISTANT 用同一个视图、而不是两个类：
 *   前端渲染的是一个消息列表，两条消息在同一个循环里处理。分成两个类之后，
 *   前端要么写类型判断，要么服务端再用一个 oneOf 包起来——都比"多几个为 null 的字段"麻烦。
 *   代价是 USER 消息里 refused / model / tokens 这些字段永远是 null，
 *   这一点靠本类的注释和下面的 from 方法说清楚，而不是靠类型系统保证。
 *
 * 为什么把检索元数据（hitCount / contextCharCount / latencyMs）也返回：
 *   这是调试与评测的抓手。用户抱怨"答得不准"时，先看这三个数字就能分诊：
 *   hitCount=0 → 检索没召回（内容或索引问题）；hitCount=8 但 contextCharCount 远低于预算
 *   → 命中的都是短碎片；latencyMs 高 → 上游慢而不是我们的问题。
 *   不返回的话，每次排查都要去数据库里翻。
 *
 * 为什么不返回 prompt / 上下文原文：
 *   那是内部实现细节，且含用户文档原文。引用片段已经通过 sources 给了必要的最小信息。
 *
 * @param refusalReason 拒答原因码（NO_CONTEXT 等），非拒答时为 null。
 *                      同时给 code 与 message 两样：code 供前端做分支，
 *                      message 作为兜底展示（前端有自己文案时优先用自己的）。
 */
public record MessageView(
        long id,
        String role,
        String content,
        boolean refused,
        String refusalReason,
        String refusalMessage,
        String retrievalMode,
        Integer hitCount,
        Integer contextCharCount,
        String model,
        Integer promptTokens,
        Integer completionTokens,
        Integer latencyMs,
        LocalDateTime createdAt,
        List<CitationView> sources) {

    /**
     * 不带引用的转换（USER 消息、以及列表场景里不需要引用时）。
     */
    public static MessageView from(Message message) {
        return from(message, List.of());
    }

    /**
     * 带引用的转换。
     *
     * 参数是"已经按 messageId 分好组的引用"，而不是让本方法去查库：
     * 视图层不应该有数据访问能力，一旦有了，N+1 就是这么长出来的。
     *
     * @param sources 该消息的引用，按 citationNo 升序；无引用时传空列表
     */
    public static MessageView from(Message message, List<MessageSource> sources) {
        MessageRole role = MessageRole.fromValue(message.getRole());
        return new MessageView(
                message.getId(),
                role.name(),
                message.getContent(),
                Boolean.TRUE.equals(message.getRefused()),
                message.getRefusalReason(),
                refusalMessage(message.getRefusalReason()),
                message.getRetrievalMode(),
                message.getHitCount(),
                message.getContextCharCount(),
                message.getModel(),
                message.getPromptTokens(),
                message.getCompletionTokens(),
                message.getLatencyMs(),
                message.getCreatedAt(),
                sources.stream().map(CitationView::from).toList());
    }

    /**
     * 批量转换，并顺带把引用按 messageId 分组。
     *
     * 为什么分组逻辑放在这里、而不是让每个调用方自己写：
     *   详情页与"提问后返回回答"两条路径都需要它，写两遍就会出现
     *   "一处按 citationNo 排、另一处按 id 排"的不一致。
     *
     * @param messages    消息列表（顺序即返回顺序）
     * @param allSources  这些消息的全部引用（可以是别的消息的，会被忽略）
     */
    public static List<MessageView> fromAll(List<Message> messages,
                                           Map<Long, List<MessageSource>> allSources) {
        return messages.stream()
                .map(message -> from(message,
                        allSources.getOrDefault(message.getId(), List.of())))
                .toList();
    }

    /**
     * 把拒答原因码翻译成给用户看的话术。
     *
     * 为什么要从码反查话术，而不是在 Service 里写死一句话存进 content：
     *   content 里存的就是用户要看到的那句话（历史消息回放时不用再算），
     *   而这个字段只是给"前端想自己定制文案"的场景准备的备选。
     *   库里存的是码，文案随产品调整；码是稳定的，文案不是。
     *   若码是未知值（数据被绕过应用层写坏），返回 null 而不是抛异常——
     *   渲染一条历史消息不该因为一个未知的码而整页失败。
     */
    private static String refusalMessage(String reasonCode) {
        if (reasonCode == null || reasonCode.isBlank()) {
            return null;
        }
        try {
            return com.knowledgehub.conversation.enums.RefusalReason.valueOf(reasonCode).userMessage();
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }
}
