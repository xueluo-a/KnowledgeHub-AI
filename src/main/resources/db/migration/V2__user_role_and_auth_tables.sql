-- V2__user_role_and_auth_tables.sql
-- 第 2 周增量：users 增加全局角色列；新建刷新令牌表（登出/轮换可撤销）与知识库成员表（第二层 ACL）
--
-- 为什么不改 V1：
--   V1 已经在开发库执行过，Flyway 用 checksum 校验脚本内容，改动会让下次启动直接失败。
--   结构演进只能靠新增脚本，脚本序列本身就是数据库的演进史。
--
-- 时间约定沿用 V1：DATETIME(3) 存 UTC，不做 ON UPDATE CURRENT_TIMESTAMP
--   （自动填充由 MyBatis-Plus 的 MetaObjectHandler 接管，避免"应用写 UTC、数据库写本地时区"的错乱）。

-- ---------------------------------------------------------------------------
-- 1) users 增加全局角色：第一层 ACL 的判定依据
--    两层 ACL：
--      第一层 全局角色（USER / ADMIN）—— 能做什么类型的操作
--      第二层 知识库成员角色（OWNER / EDITOR / VIEWER）—— 能操作哪一个知识库
--    默认 USER：存量用户和历史注册路径都不需要单独回填。
-- ---------------------------------------------------------------------------
ALTER TABLE users ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT 'USER' COMMENT '全局角色：USER-普通用户 ADMIN-管理员';

-- ---------------------------------------------------------------------------
-- 2) 刷新令牌表
--    为什么需要它：JWT 是无状态的，签出去就收不回来。若只发一个长效 access token，
--    登出只能等它自然过期。所以拆成「短期 access token（15 分钟，不落库）+ 长期
--    refresh token（7 天，落库可撤销）」，登出 = 把 refresh token 标记为撤销。
--    为什么存哈希而不是明文：数据库泄露时，明文 refresh token 等于把所有人的会话交出去；
--    存 SHA-256 摘要后，攻击者拿到摘要也无法反推出令牌。
-- ---------------------------------------------------------------------------
CREATE TABLE user_refresh_tokens (
                                     id         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
                                     user_id    BIGINT      NOT NULL COMMENT '所属用户ID，对应 users.id',
                                     token_hash CHAR(64)    NOT NULL COMMENT '刷新令牌的 SHA-256 十六进制摘要，定长 64；不存明文',
                                     issued_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '签发时间（UTC）',
                                     expires_at DATETIME(3) NOT NULL COMMENT '过期时间（UTC），由应用按 refresh-token-ttl 计算后写入',
                                     revoked    TINYINT     NOT NULL DEFAULT 0 COMMENT '是否已撤销：0-有效 1-已撤销（登出或轮换）',
                                     revoked_at DATETIME(3) NULL COMMENT '撤销时间（UTC），未撤销时为 NULL',
                                     PRIMARY KEY (id),
    -- 唯一索引：按哈希精确查令牌（登录态校验路径），同时防止同一哈希重复写入
                                     UNIQUE KEY uk_urt_token_hash (token_hash),
    -- 联合索引：登出全部设备 / 清理某用户过期令牌时按 (user_id, revoked) 过滤
                                     KEY idx_urt_user_revoked (user_id, revoked),
    -- 用户被物理删除时令牌自动清理，避免孤儿数据
                                     CONSTRAINT fk_urt_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='刷新令牌表';

-- ---------------------------------------------------------------------------
-- 3) 知识库成员表：第二层 ACL 的落地表
--    为什么不用 knowledge_bases.owner_id 一个字段搞定：知识库要能共享给多个同事，
--    每人权限还不同（有人只读、有人可编辑），单字段表达不了多对多。
--    owner 同时写入一行 member_role='OWNER'，让"谁能访问这个库"只有一条查询路径，
--    不需要在业务代码里 union owner_id 和成员表。
-- ---------------------------------------------------------------------------
CREATE TABLE kb_members (
                            id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
                            kb_id       BIGINT      NOT NULL COMMENT '知识库ID，对应 knowledge_bases.id',
                            user_id     BIGINT      NOT NULL COMMENT '成员用户ID，对应 users.id',
                            member_role VARCHAR(16) NOT NULL DEFAULT 'VIEWER' COMMENT '成员角色：OWNER-拥有者 EDITOR-可编辑 VIEWER-只读',
                            created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                            updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
                            PRIMARY KEY (id),
    -- 唯一索引：同一用户在同一知识库只能有一条成员记录，同时是"取某人某库角色"的查询路径
                            UNIQUE KEY uk_kbm_kb_user (kb_id, user_id),
    -- 单列索引：反查"我参与了哪些知识库"（知识库列表页）
                            KEY idx_kbm_user (user_id),
                            CONSTRAINT fk_kbm_kb FOREIGN KEY (kb_id) REFERENCES knowledge_bases (id) ON DELETE CASCADE,
                            CONSTRAINT fk_kbm_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库成员表（第二层 ACL）';
