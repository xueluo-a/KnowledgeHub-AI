-- V5__document_tasks.sql
-- 第 5 周增量：新建 document_tasks 表，落地"文档异步处理"的调度记录。
--
-- 为什么需要一张独立的任务表，而不是只靠一条 MQ 消息：
--   消息一旦投递出去就脱离了我们的控制（在 broker 里、在消费者内存里），
--   而任务的"当前状态 / 重试了几次 / 下次何时重试 / 上次为何失败"这些信息
--   必须在数据库里有权威记录，才能做到三件事：
--     ① 对账：MQ 消息丢了、消费者崩了，扫一遍表就知道哪些任务"该被处理却没被处理"；
--     ② 幂等：重复投递的消息靠"任务是否已到终态"来判断，而不是靠消息本身；
--     ③ 退避：指数退避的下次执行时间必须持久化，消费者重启后不会从头重试。
--   MQ 在这里只做"触发信号"，真相在表里 —— 这是"至少一次投递"语义下唯一可靠的做法。

-- 为什么不给这张表加 deleted（软删除）列：
--   项目约定里"软删除 = 行 id"是为"用户可见、可重建同名"的业务实体设计的
--   （知识库、文档）。任务表是内部调度/审计记录，没有"删除后重建同名"的语义，
--   反而需要完整保留历史（这个文档处理过几次、每次失败原因是什么）。
--   加 deleted 只会让每一条手写 SQL 多一个 AND deleted = 0，且删除文档时还得
--   多一次级联，收益为零。文档删除与任务的竞争，由消费者在领取后检查文档状态
--   来处理（见 DocumentTaskProcessor），而不是靠任务表软删除。

-- ---------------------------------------------------------------------------
-- 字段说明
--   idempotency_key  幂等键（UUID，32 位小写十六进制），唯一索引。
--                    作用一：入队操作的防御性去重 —— 两个并发入队即使绕过
--                    文档状态 CAS，也撞不上同一个幂等键（UUID 碰撞概率可忽略）；
--                    作用二：贯穿"入队 → 消息 → 消费"全链路的可读标识，
--                    任何一条日志都能靠它串起一次完整处理。
--   status           任务自身状态机：PENDING / PROCESSING / RETRY_WAIT /
--                    SUCCEEDED / FAILED（取值由 DocumentTaskStatus 枚举约束）。
--                    它与 documents.status 是两个维度：前者描述"这一次调度任务
--                    走到哪了"，后者描述"文档在业务生命周期里的位置"。
--   attempt_count    已尝试次数。领取时 +1（在 claim 的 UPDATE 里原子递增），
--                    用于判断是否达到 max_attempts 从而转入死信。
--   max_attempts     该任务最多允许尝试几次（含第一次）。默认 3，入队时从
--                    TaskProperties 读默认值写入，保留"按文档类型单独调"的空间。
--   available_at     仅 RETRY_WAIT 时非空：下次允许重试的时间点。
--                    由 RetryPolicy 计算（指数退避），扫描器据此触发重试。
--   last_error       最近一次失败原因，供排障；成功时清空。
-- ---------------------------------------------------------------------------
CREATE TABLE document_tasks (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键，任务ID',
    document_id     BIGINT        NOT NULL COMMENT '关联的文档ID，对应 documents.id',
    idempotency_key VARCHAR(64)   NOT NULL COMMENT '幂等键（UUID 小写十六进制），入队去重与链路追踪',
    status          VARCHAR(16)   NOT NULL DEFAULT 'PENDING' COMMENT '任务状态：PENDING/PROCESSING/RETRY_WAIT/SUCCEEDED/FAILED',
    attempt_count   INT           NOT NULL DEFAULT 0 COMMENT '已尝试次数，领取时原子 +1',
    max_attempts    INT           NOT NULL DEFAULT 3 COMMENT '最大尝试次数（含第一次），超过则进死信',
    available_at    DATETIME(3)   NULL COMMENT '仅 RETRY_WAIT 非空：下次允许重试的时间（UTC）',
    last_error      VARCHAR(512)  NULL COMMENT '最近一次失败原因，供内部排障，不对外暴露',
    created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
    updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
    PRIMARY KEY (id),
    -- 幂等键唯一：入队去重的最后一道数据库闸
    UNIQUE KEY uk_task_idempotency_key (idempotency_key),
    -- 扫描器的主查询路径：按状态 + 可用时间找"到期的 RETRY_WAIT 任务"
    KEY idx_task_status_available (status, available_at),
    -- 按文档查任务历史（审计 / 排查）
    KEY idx_task_document (document_id),
    -- documents 是软删除，永远不会物理删除，不需要 ON DELETE CASCADE
    CONSTRAINT fk_task_document FOREIGN KEY (document_id) REFERENCES documents (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档处理任务表';
