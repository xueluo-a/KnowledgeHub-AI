-- V6__document_chunks.sql
-- 第 6 周增量：新建 document_chunks 表，存文档切分后的文本块（chunk）。
--
-- 为什么 chunk 是独立的表而不是塞进 documents 里：
--   一份文档切成几十到几百个 chunk，每个 chunk 都要能被单独检索、单独引用
--   （第 9 周问答的 message_sources 引用 chunkId）。塞进 documents 里要么用
--   JSON 列（无法按 chunk 建索引、无法高效更新单个 chunk），要么把文档拆成
--   多行（丢失"文档"这个聚合单位）。独立表是唯一能让"按文档查全部 chunk"
--   和"按 chunk 定位文档"两个方向都高效的结构。
--
-- 为什么加 deleted（软删除）而第 5 周的 task 表不加：
--   chunk 是文档的派生数据，文档删除时要级联软删、重解析时要"先删后插"，
--   两者都与 documents 的软删除语义绑定（deleted = 行 id）。这跟 task 表
--   "内部审计、要保留完整历史"是两回事：chunk 随时能从原始文档全量重建，
--   不需要留历史。所以这里回归第 3 周的软删除约定。
--
-- 为什么 kb_id 要冗余一份：
--   第 7 周建 ES 索引、第 8 周删库对账都需要"按知识库扫 chunk"。如果只存
--   document_id，每次都要 JOIN documents 才能拿到 kb_id；冗余这一列把
--   "按库过滤 chunk"从一次 JOIN 变成一次等值索引查询。
--
-- 为什么 page_start / page_end 允许 NULL：
--   只有 PDF 有页码；MD/TXT 是纯文本，没有页的概念。NULL 表达"无页码"，
--   查询时 WHERE page_start IS NOT NULL 就能筛出"有页信息的 chunk"。
--   它们只用于"引用时告诉用户在第几页"，不参与任何检索逻辑。
--
-- 为什么 content_hash 用 CHAR(64)：
--   与 documents.sha256 同一套理由（见 V4）：定长十六进制，比较无需读长度前缀，
--   唯一/普通索引存储更紧凑。它用于第 8 周判断"重解析后 chunk 是否变化，
--   没变的不用重新写入 ES"。
--
-- 为什么 chunking_version 是字符串而不是数字：
--   版本号是给人看的语义标记（"v1 段落切分"），数字无法表达"切分算法换了"。
--   第 8 周做策略变更时，把新策略的版本号写入，旧的 chunk 就能被识别为"过期"。
-- ---------------------------------------------------------------------------
CREATE TABLE document_chunks (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，chunkID',
    document_id      BIGINT       NOT NULL COMMENT '所属文档ID，对应 documents.id',
    kb_id            BIGINT       NOT NULL COMMENT '所属知识库ID（冗余自 documents.kb_id，加速按库过滤）',
    chunk_index      INT          NOT NULL COMMENT 'chunk 在文档内的顺序（从 0 开始），用于保持原文顺序',
    content          TEXT         NOT NULL COMMENT '切分后的文本内容（检索与引用展示的原文）',
    content_hash     CHAR(64)     NOT NULL COMMENT 'content 的 SHA-256（小写十六进制），判断切分结果是否变化',
    chunking_version VARCHAR(32)  NOT NULL COMMENT '切分策略版本号，策略变更后全量重建（第 8 周）',
    page_start       INT          NULL COMMENT '起始页码（从 1 开始，仅 PDF；MD/TXT 为 NULL）',
    page_end         INT          NULL COMMENT '结束页码（含），单页 chunk 时与 page_start 相同',
    deleted          BIGINT       NOT NULL DEFAULT 0 COMMENT '软删除标记：0=存活，删除时=行 id',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
    PRIMARY KEY (id),
    -- 同一文档内 chunk 顺序唯一（带 deleted 沿用第 3 周软删除方案）：
    -- 重解析"先软删后插"时，新 chunk 的 (document_id, chunk_index, 0) 与已软删的旧行不冲突。
    -- 这条唯一索引的最左前缀 (document_id) 同时覆盖了"按文档查全部 chunk"，
    -- 所以不再单独建 idx_chunk_document（否则是重复索引，只拖慢写入）。
    UNIQUE KEY uk_chunk_doc_index (document_id, chunk_index, deleted),
    -- 按知识库扫 chunk（第 7 周建索引、第 8 周对账、删库级联）
    KEY idx_chunk_kb (kb_id, deleted),
    -- documents / knowledge_bases 都是软删除（行永远物理存在），外键永远有效，不需要 ON DELETE CASCADE
    CONSTRAINT fk_chunk_document FOREIGN KEY (document_id) REFERENCES documents (id),
    CONSTRAINT fk_chunk_kb FOREIGN KEY (kb_id) REFERENCES knowledge_bases (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档切分后的文本块（chunk）';
