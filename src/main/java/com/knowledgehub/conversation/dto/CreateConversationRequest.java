package com.knowledgehub.conversation.dto;

import jakarta.validation.constraints.Size;

/**
 * 新建会话的请求体。
 *
 * 为什么 title 是可选的：会话列表需要标题，但用户在提问之前往往不知道该叫什么。
 *   缺省给一个占位标题（见 ConversationService 的 DEFAULT_TITLE），
 *   首轮提问时用问题摘要自动替换掉占位值——这样列表里不会出现一堆"新会话"，
 *   用户也不需要为了问一句话先想一个标题。
 *
 * 128 上限与 conversations.title 的 VARCHAR(128) 对齐。
 *   在这里挡住比让 MySQL 抛 "Data too long"（严格模式，用户拿到 500）好：
 *   400 带明确原因，前端能提示"标题太长"。
 *   注意 128 是**字符**数（VARCHAR 在 utf8mb4 下按字符计），
 *   而 Java 的 String.length() 是 UTF-16 code unit 数——两者在含 emoji
 *   （代理对）时会有偏差：一个 emoji 占 2 个 code unit 但在 MySQL 里只算 1 个字符。
 *   方向是"Java 侧更严格"，所以不会出现"校验通过但入库失败"。
 */
public record CreateConversationRequest(
        @Size(max = 128, message = "title must not exceed 128 characters")
        String title) {
}
