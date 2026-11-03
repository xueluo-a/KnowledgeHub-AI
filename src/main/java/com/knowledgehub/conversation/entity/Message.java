package com.knowledgehub.conversation.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * messages 表映射。
 *
 * 这张表没有 deleted 列，也没有 @TableLogic：
 *   消息的可见性完全由"它所属的会话是否被删"决定。所有读取消息的路径都以会话为入口
 *   （先校验会话属于当前用户，再查消息），而会话列表已经滤掉了 deleted != 0 的行。
 *   给消息加 deleted 的结果是所有查询多一个永远为真的条件，收益为零。
 *   详细理由见 V8 脚本里 conversations 表的长注释。
 *
 * role 存 String 而不是枚举：
 *   与 documents.status 的处理一致——直接映射枚举需要 TypeHandler，
 *   且库里出现未知值时会在读取阶段抛底层异常（信息是"没有枚举常量 XXX"）。
 *   存 String 后在明确的位置调 MessageRole.fromValue()，错误能被翻译成业务语义。
 *
 * refused 用 Boolean 而不是 Integer：
 *   TINYINT 列通过 JDBC 的 getBoolean 读取是标准行为（0=false，非 0=true），
 *   写入时 setBoolean 会落成 1/0。不像 status 那样需要"存 String 以防未知值"——
 *   布尔只有两种取值，不存在"未知值"这种演进需求。
 */
@Getter
@Setter
@TableName("messages")
public class Message {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long conversationId;

    /** 取值必须属于 MessageRole（USER / ASSISTANT），由 Service 保证。 */
    private String role;

    /** 用户问题是原始文本；助手回答含 [1][2] 这类引用标记。 */
    private String content;

    /** 检索模式（KEYWORD / VECTOR / HYBRID），仅 ASSISTANT 有值。 */
    private String retrievalMode;

    /** 是否拒答。默认 false，只有 ASSISTANT 消息可能为 true。 */
    private Boolean refused;

    /** 拒答原因码，仅 refused = true 时非空。取值见 RefusalReason。 */
    private String refusalReason;

    /** 检索召回的 chunk 条数（去重后）。 */
    private Integer hitCount;

    /** 实际拼进 prompt 的上下文总字符数。用于观察上下文预算是否长期被打满。 */
    private Integer contextCharCount;

    private String model;

    private Integer promptTokens;

    private Integer completionTokens;

    /** 端到端耗时（毫秒），从发起检索到拿到回答。不含落库时间。 */
    private Integer latencyMs;

    /** 触发本次问答的 HTTP requestId，用于串起日志。 */
    private String requestId;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
