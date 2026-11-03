package com.knowledgehub.conversation.dto;

import java.util.List;

/**
 * 会话详情：会话本身 + 全部消息 + 每条回答的引用。
 *
 * 为什么消息不分页：
 *   一个会话的问答量天然有限（几十条），而多轮对话的价值恰恰在完整性——
 *   只取最近 20 条会让用户往上翻时看到断裂的上下文。
 *   真出现超长会话时，正确做法是"最近 N 条 + 游标向前加载"，
 *   那是前端交互设计问题（届时接口形状会变成 /messages?beforeId=...），
 *   不在这里预先猜一个分页参数出来。
 *
 * 为什么这里返回全部消息、而 prompt 里的历史只取最近几轮：
 *   两者是不同的事。这里服务于"人回看对话"，越多越好；
 *   prompt 里的历史服务于"模型理解指代"，越多越稀释。同一个会话，
 *   两个消费者，两套裁剪规则——所以裁剪发生在 RagPromptBuilder，不在这里。
 *
 * @param conversation 会话基本信息
 * @param messages     全部消息，按 id 升序（最老在前），与阅读顺序一致
 */
public record ConversationDetailView(
        ConversationView conversation,
        List<MessageView> messages) {
}
