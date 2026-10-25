-- V4__document_file_columns.sql
-- 第 4 周增量：给 documents 补齐"文件本体"相关的元数据，并加一条用于重复上传检测的唯一索引。
--
-- 为什么这些列全部允许 NULL：
--   第 3 周的 POST /kbs/{kbId}/documents 只写元数据、不传文件，那批文档没有 object_key。
--   如果把 file_key 设成 NOT NULL，V4 在有存量数据时必须先编造一个假 key（比如空串）才能加列，
--   而空串会在第 5 周的 worker 里变成"去向 MinIO 请求一个不存在的对象"的隐性故障。
--   用 NULL 表达"没有文件"是语义清晰的，查询时也容易筛出来（WHERE file_key IS NULL）。
--   真正的强约束放在写入路径上：第 4 周的上传接口一定会写这四列。

-- ---------------------------------------------------------------------------
-- 1) 文件相关列
--    file_key      对象存储里的 key，是 MinIO 的唯一寻址方式；不存 URL，
--                  因为 URL 含 endpoint 与签名，换环境（本地→测试→生产）就失效。
--    file_size     字节数，单位统一为字节（前端自己换算 KB/MB）。
--    content_type  服务端探测出的真实 MIME，不是浏览器声明的那个 ——
--                  浏览器可以随便填 Content-Type，只有服务端探测的才可信。
--    sha256        文件内容摘要，小写十六进制，64 字符定长。
--                  用 CHAR(64) 而不是 VARCHAR：定长字段比较不需要读长度前缀，
--                  且唯一索引的存储更紧凑。utf8mb4 下 CHAR(64) = 256 字节。
--
-- 为什么不用 MySQL 的 `AFTER doc_type` 指定列位置：
--   测试用 H2 的 MySQL 兼容模式跑同一份脚本，而 H2 2.3.232 不支持 ADD COLUMN 的
--   AFTER / FIRST 子句（实测报 Syntax error，位置正好指向 AFTER 这个词）。
--   列顺序在关系模型里没有任何语义，只影响 `SELECT *` 的观感；
--   为了一个视觉偏好让生产脚本和测试脚本出现分叉，代价远大于收益。
--   新列一律追加到末尾，靠注释和实体字段顺序表达逻辑分组。
--
-- 为什么拆成四条 ALTER 而不是一条多列 ADD COLUMN：
--   MySQL 支持 `ALTER TABLE t ADD COLUMN a INT, ADD COLUMN b INT`，
--   H2 不支持这种逗号分隔的多列 ADD（实测报 Syntax error，位置指向第一个 COMMENT 之后）。
--   逐列添加的代价只是迁移时多几次 DDL（DDL 本来就走元数据锁，次数可忽略），
--   换来的是「测试跑的脚本 = 生产跑的脚本」，这一条比省几行 SQL 重要得多。
-- ---------------------------------------------------------------------------
ALTER TABLE documents
    ADD COLUMN file_key VARCHAR(512) NULL COMMENT '对象存储中的 key（不含 endpoint 与签名）';

ALTER TABLE documents
    ADD COLUMN file_size BIGINT NULL COMMENT '文件字节数';

ALTER TABLE documents
    ADD COLUMN content_type VARCHAR(128) NULL COMMENT '服务端探测的真实 MIME 类型';

ALTER TABLE documents
    ADD COLUMN sha256 CHAR(64) NULL COMMENT '文件内容 SHA-256（小写十六进制），用于重复上传检测';

-- ---------------------------------------------------------------------------
-- 2) 重复上传检测的唯一索引
--
--    语义：同一个知识库内，同一份内容只允许存在一条"未删除"的文档。
--
--    为什么带 deleted：沿用第 3 周定下的软删除方案（deleted = 行 id）。
--      删掉一份文档后再传同一份文件，旧行的 deleted = 旧 id、新行的 deleted = 0，
--      两者在索引上不冲突 —— 否则"删除后重新上传"会被唯一索引直接拒绝，
--      而用户在列表里根本看不到冲突的那一行，这是最难排查的一类报错。
--
--    为什么不是 (sha256) 全局唯一：完全相同的文件传到两个知识库是正常业务
--      （同一份规范同时属于"研发"和"产品"两个库），全局唯一会误杀。
--      而且跨库去重会把 A 库的文档"借"给 B 库，权限模型立刻被打穿。
--
--    为什么 sha256 为 NULL 时不会互相冲突：SQL 标准里 NULL 不等于任何值（包括 NULL），
--      所以唯一索引允许多行同时为 NULL。第 3 周那批没有文件的文档天然共存，
--      既不需要写"WHERE sha256 IS NOT NULL"的部分索引（MySQL 也不支持），
--      也不需要给它们填假摘要。
--
--    为什么只加一条索引：查询条件是 (kb_id, sha256, deleted)，这条唯一索引的
--      最左前缀已经覆盖了 (kb_id) 与 (kb_id, sha256)，再单加 idx_doc_kb_sha256
--      属于重复索引 —— 只会拖慢写入，不会有任何读收益。
-- ---------------------------------------------------------------------------
ALTER TABLE documents
    ADD UNIQUE KEY uk_doc_kb_sha256_deleted (kb_id, sha256, deleted);
