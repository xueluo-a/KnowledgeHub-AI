package com.knowledgehub.conversation.rag;

import com.knowledgehub.conversation.chat.ChatTurn;

import java.util.List;

/**
 * 一次问答的完整 prompt：一段 system + 一串对话消息。
 *
 * 为什么把 AssembledContext 也放进来（而不是只给两段字符串）：
 *   校验引用时需要知道"本轮上下文里到底有几个编号、每个编号指向哪条 chunk"。
 *   如果调用方拿到的只有字符串，就得把编号信息另外传一遍——
 *   于是"拼 prompt 用的编号"和"校验引用用的编号"成了两份数据，
 *   一旦某一处被改动（比如后来加了"跳过空 chunk 不占编号"），两处就会不一致，
 *   而这种不一致的表现是"引用看起来都对，但点开是别的文档"。
 *   一个 record 同时带出 prompt 与它的来源，是消除这类漂移最省的办法。
 *
 * @param systemPrompt system 消息全文（回答规则 + 编号化的参考资料）
 * @param turns        历史消息 + 本轮问题，按时间正序，最后一条必是本轮问题
 * @param context      本轮实际使用的上下文（引用校验的唯一依据）
 */
public record RagPrompt(
        String systemPrompt,
        List<ChatTurn> turns,
        AssembledContext context) {

    public RagPrompt {
        turns = List.copyOf(turns);
    }
}
