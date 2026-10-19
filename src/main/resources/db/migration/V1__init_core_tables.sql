-- V1__init_core_tables.sql
-- KnowledgeHub AI 核心表：users + knowledge_bases
-- 约定：字符集 utf8mb4；时间字段 DATETIME(3) 统一存 UTC；
--       created_at/updated_at 第 2 周接入 MyBatis-Plus 后由自动填充接管，
--       数据库侧的 DEFAULT 只兜底（直接执行 SQL 的场景）。
-- 本脚本禁止修改：已执行过的 Flyway 脚本改了 checksum 会校验失败，
-- 要变更就新建 V2__xxx.sql。
CREATE TABLE users (
                       id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，用户ID',
                       username      VARCHAR(64)  NOT NULL COMMENT '登录名，唯一；应用层统一转小写后入库',
                       email         VARCHAR(255) NOT NULL COMMENT '邮箱，唯一；应用层统一转小写后入库',
                       password_hash VARCHAR(255) NOT NULL COMMENT '密码哈希，BCrypt；禁止存明文',
                       display_name  VARCHAR(64)  NOT NULL COMMENT '显示昵称',
                       status        TINYINT      NOT NULL DEFAULT 1 COMMENT '账号状态：1-正常 0-禁用',
                       created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                       updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
                       PRIMARY KEY (id),
                       UNIQUE KEY uk_users_username (username),
                       UNIQUE KEY uk_users_email (email)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

CREATE TABLE knowledge_bases (
                                 id          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键，知识库ID',
                                 owner_id    BIGINT        NOT NULL COMMENT '所属用户ID，对应 users.id',
                                 name        VARCHAR(128)  NOT NULL COMMENT '知识库名称，同一用户下唯一',
                                 description VARCHAR(512)  NULL COMMENT '知识库简介，可为空',
                                 deleted     TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0-未删除 1-已删除',
                                 created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                                 updated_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
                                 PRIMARY KEY (id),
                                 UNIQUE KEY uk_kb_owner_name (owner_id, name),
                                 KEY idx_kb_owner_created (owner_id, created_at),
                                 CONSTRAINT fk_kb_owner FOREIGN KEY (owner_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库表';
