package com.knowledgehub.conversation.enums;

/**
 * 消息角色。
 *
 * 为什么不用 Spring AI 的 MessageType 枚举：
 *   那是"发给模型的 prompt 里这条消息扮演什么角色"的概念，取值有 SYSTEM / USER /
 *   ASSISTANT / TOOL。数据库里只可能存 USER 与 ASSISTANT 两种——SYSTEM 是我们自己
 *   拼的提示词，不属于"用户的对话内容"；TOOL 在 V2 范围外（不做工具调用）。
 *   直接复用 MessageType 会让"库里能存哪些值"这个问题变成"Spring AI 支持哪些值"，
 *   将来框架加一个新角色，数据库和所有 switch 分支都会被牵连。
 *
 * 为什么不用 String 常量：角色是 switch 的分支依据，编译期能穷举比运行期比字符串安全。
 */
public enum MessageRole {

    /** 用户提问。 */
    USER,

    /** 助手回答。 */
    ASSISTANT;

    /**
     * 从数据库里的字符串转枚举。
     *
     * 库里出现未知值说明数据被绕过应用层写坏了，属于系统内部错误，
     * 对外只说"服务器内部错误"，真实值只进日志（与 KbRole.fromValue 同一处理方式）。
     */
    public static MessageRole fromValue(String value) {
        for (MessageRole role : values()) {
            if (role.name().equals(value)) {
                return role;
            }
        }
        throw new IllegalArgumentException("unknown message role: " + value);
    }
}
