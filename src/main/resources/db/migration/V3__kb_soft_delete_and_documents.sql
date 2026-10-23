-- V3__kb_soft_delete_and_documents.sql
-- 第 3 周增量：修正 knowledge_bases 的软删除方案（解除"软删除后无法重建同名"的缺陷）；
--              新建 documents 表，落地文档元数据与状态机字段。
--
-- 为什么必须动 knowledge_bases 的唯一索引：
--   V1 建的是 UNIQUE KEY (owner_id, name)，与逻辑删除天然冲突——
--   用户删掉「产品文档」后想再建一个同名知识库，插入时两条记录 name 相同，
--   唯一索引直接报 Duplicate entry，用户会看到"这个名字已被占用"却找不到任何同名知识库。
--   这是软删除 + 唯一约束最经典的坑，任何带软删除的表都会遇到。
--
-- 三种解法与代价（本周选第一种）：
--   ① 把删除标记从 0/1 改成"该行 id"：删除时 deleted = id，各行取值天然不同，
--      唯一索引扩成 (owner_id, name, deleted) 后，未删除的行 deleted 都是 0
--      → 同名仍然被拦（正确），已删除的行 deleted 各不相同 → 允许重建同名（正确）。
--      代价：deleted 列从 TINYINT 变 BIGINT，且不能再当布尔值用（判断"已删除"要看 != 0）。
--   ② 删除时把 name 改写成 name + '#deleted#' + id：
--      唯一索引不用动，但业务字段被污染，历史数据无法还原原名，导出/审计时全是脏名字。
--   ③ 放弃唯一索引，靠 Service 先查后插：
--      并发下两个请求同时通过检查，会插出两条同名记录，只能靠分布式锁兜底，成本更高。
--
-- documents 表为什么在 V3 就建 doc_version：
--   状态机从 INDEXING 进入 READY 时必须携带"这次索引对应文档的第几版"，
--   第 8 周靠它丢弃过期写入（旧版本任务晚于新版本完成时直接扔）。
--   状态机语义与版本号是绑在一起的，第 3 周定状态机、第 8 周才用版本比对，
--   先把列建好可以避免第 8 周回头改状态机。

-- ---------------------------------------------------------------------------
-- 1) knowledge_bases：删除标记改为"行 id"
--    注意 MySQL 的 MODIFY COLUMN 要求重写完整列定义，没写的属性会被重置，
--    所以 NOT NULL / DEFAULT / COMMENT 都必须重新声明一遍。
-- ---------------------------------------------------------------------------
ALTER TABLE knowledge_bases
    MODIFY COLUMN deleted BIGINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0-未删除；非 0 表示已删除，值等于该行 id';

-- ---------------------------------------------------------------------------
-- 2) 唯一索引改成 (owner_id, name, deleted)
--    V1 的 uk_kb_owner_name 只含 (owner_id, name)，必须先删掉，否则唯一性由它决定，
--    新索引形同虚设。
-- ---------------------------------------------------------------------------
ALTER TABLE knowledge_bases DROP INDEX uk_kb_owner_name;

ALTER TABLE knowledge_bases
    ADD UNIQUE KEY uk_kb_owner_name_deleted (owner_id, name, deleted);

-- ---------------------------------------------------------------------------
-- 3) documents：文档元数据 + 状态机
--    status 用 VARCHAR 而不是 TINYINT：可读性优先。查库、看日志、写 SQL 排查时
--    直接看到 'INDEXING' 比看到 4 有用得多；枚举值不超过 8 个，存储差异可以忽略。
--    error_code / error_message：状态为 FAILED 时必须有原因，否则线上只能看日志。
-- ---------------------------------------------------------------------------
CREATE TABLE documents (
                           id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，文档ID',
                           kb_id         BIGINT       NOT NULL COMMENT '所属知识库ID，对应 knowledge_bases.id',
                           name          VARCHAR(255) NOT NULL COMMENT '文档名称，同一知识库内唯一；默认取上传文件名',
                           doc_type      VARCHAR(16)  NOT NULL COMMENT '文档类型（小写扩展名）：pdf/md/txt，决定用哪个解析器',
                           status        VARCHAR(16)  NOT NULL DEFAULT 'UPLOADED' COMMENT '处理状态，只能由服务端状态机推进，不接受客户端指定',
                           doc_version   INT          NOT NULL DEFAULT 1 COMMENT '索引版本号，每次重新索引 +1；第 8 周用于丢弃过期写入',
                           error_code    VARCHAR(64)  NULL COMMENT '失败原因码，仅状态为 FAILED 时非空',
                           error_message VARCHAR(512) NULL COMMENT '失败详情，供内部排障，不对外暴露',
                           deleted       BIGINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0-未删除；非 0 表示已删除，值等于该行 id',
                           created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                           updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
                           PRIMARY KEY (id),
    -- 唯一索引：同一知识库内不允许同名文档；带 deleted 才能支持删除后重新上传同名文件
                           UNIQUE KEY uk_doc_kb_name_deleted (kb_id, name, deleted),
    -- 联合索引：知识库内按状态过滤 + 按创建时间排序（文档列表页的主查询路径）
                           KEY idx_doc_kb_status_created (kb_id, status, created_at),
    -- 单状态索引：第 5 周的任务调度要扫"全库所有 QUEUED 文档"，不经过 kb_id
                           KEY idx_doc_status_created (status, created_at),
    -- 知识库是软删除，不会物理消失，所以这里不需要 ON DELETE CASCADE
                           CONSTRAINT fk_doc_kb FOREIGN KEY (kb_id) REFERENCES knowledge_bases (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档表';
