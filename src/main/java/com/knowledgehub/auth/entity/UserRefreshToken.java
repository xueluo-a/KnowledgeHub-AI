package com.knowledgehub.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * user_refresh_tokens 表映射。
 *
 * 只存 token 的 SHA-256 摘要（token_hash），不存明文令牌：
 * 数据库泄露时，明文 refresh token 等于把所有人的登录态一起交出去。
 */
@Getter
@Setter
@TableName("user_refresh_tokens")
public class UserRefreshToken {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 64 位十六进制摘要 */
    private String tokenHash;

    private LocalDateTime issuedAt;

    private LocalDateTime expiresAt;

    /** 0-有效 1-已撤销 */
    private Integer revoked;

    private LocalDateTime revokedAt;
}
