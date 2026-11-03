package com.knowledgehub.conversation.dto;

import com.knowledgehub.conversation.entity.Conversation;

import java.time.LocalDateTime;

/**
 * 会话列表项。
 *
 * 为什么不返回消息条数：
 *   它需要一条 COUNT 子查询或冗余列。列表页展示"几条消息"的价值很低，
 *   而代价是每次列表查询多一次聚合。如果将来确实需要，正确做法是加冗余列
 *   （与 last_message_at 同样的取舍），而不是让列表接口去 count。
 *
 * @param lastMessageAt 最后活跃时间；新建未提问时为 null，
 *                      前端据此显示"尚无对话"而不是格式化的空时间
 */
public record ConversationView(
        long id,
        String title,
        LocalDateTime lastMessageAt,
        LocalDateTime createdAt) {

    public static ConversationView from(Conversation conversation) {
        return new ConversationView(
                conversation.getId(),
                conversation.getTitle(),
                conversation.getLastMessageAt(),
                conversation.getCreatedAt());
    }
}
