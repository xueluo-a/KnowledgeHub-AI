-- V9__evaluation_runs_and_results.sql
-- 第 10 周增量：评测体系的两张表。
--   evaluation_runs         一次评测运行的头（配置、指标汇总、状态）
--   evaluation_case_results 一次运行下逐题明细（指标算到题一级才可复盘）
--
-- 评测题集本身不入库，放在 src/main/resources/evaluation/cases.yaml。
-- 理由见下面 evaluation_runs.dataset_hash 的注释——这里先把结论写出来：
--   题集是"会跟着切分参数、embedding 模型一起演进的配置资产"，要能 diff、能 code review；
--   运行结果才是"发生过的事实"，必须持久化并可追溯。
--   把题集塞进数据库，改一道题就要写一条 UPDATE 或者一个新迁移脚本，
--   而且评审时看不到"这次改了什么题"。

-- ---------------------------------------------------------------------------
-- 1) evaluation_runs
--
-- 为什么这张表没有 deleted 列：
--   与第 5 周的 document_tasks 同一条理由——它是运行流水/审计记录，
--   存在意义就是"保留完整历史以便横向对比"。加软删除只会让每次查询多一个
--   永远为真的 AND deleted = 0，而"删掉一次运行记录"本身是反需求的：
--   报告里引用的数字必须能追溯到某次具体运行，删掉了就变成无法复现的数字。
--   记录多了要清理，正确做法是按时间归档（导出后物理删除旧行），不是软删除。
--
-- dataset_hash 为什么必须存：
--   评测报告最容易出的问题是"报告上的数字和现在的题集对不上"——
--   有人改了两道题的 ground truth、重跑，然后拿新报告和旧报告比，
--   差异可能全部来自题集变化而不是系统变化。
--   存题集内容的 SHA-256，两次运行 hash 不同就说明题集变了、不可直接比较。
--   这个字段是"可比性"的唯一凭据，比在报告里写"第 3 版题集"可靠得多
--   （版本号靠人记得改，hash 由程序算）。
--
-- metrics_by_cutoff 为什么存 JSON 而不是拆成 recall_at_1 / recall_at_3 / ... 各一列：
--   要看"Recall 随 K 的边际收益"（Recall@1 → Recall@5 涨多少、@10 又涨多少），
--   才知道 topK 该取多大。K 的取值集合是配置项（默认 1/3/5/10），
--   拆成固定列就把"想多测一个 K=20"变成一次 DDL。
--   存成 JSON 让 K 曲线是数据而不是 schema。
--   代价是不能用 SQL 直接对某个 K 做聚合排序；但这类对比本来就只发生在
--   "同一份 JSON 里读几个数"，不需要 SQL；真要按 K 聚合，MySQL 8 的
--   JSON_EXTRACT 也能做（只是没索引）。这是典型的"用查询灵活性换 schema 稳定性"。
--
-- 为什么有 main_cutoff_k 又要存各 K 的指标：
--   列表页和横向对比只需要一个主指标（默认 Recall@5、MRR@5），
--   用一个真列存它，才能直接 ORDER BY / WHERE 过滤；
--   而 K 曲线只用来画图，从 JSON 里读。两者职责不同，不是冗余。
--
-- status 用 VARCHAR 而不是 TINYINT：
--   与第 5 周 document_tasks.status 保持同一约定——库里存枚举名，
--   `WHERE status = 'RUNNING'` 直接可读，出问题时不用反查映射表。
--   代价是占空间略多，但这一列基数极低、行数极少（评测是低频操作），
--   完全不是需要优化的点。
--
-- case_done 为什么和 case_total 分开存：
--   轮询接口要回答"跑到第几题了"。用子查询 SELECT COUNT(*) FROM case_results
--   也能算出来，但每次轮询都扫一遍子表。存一个计数器让轮询退化成一次主键查询。
--   代价是这个计数器必须在每道题写完后更新——多一次 UPDATE。
--   考虑到评测一道题要做一次 ES 检索（几十毫秒），多一次主键 UPDATE 的成本
--   可以忽略，而"轮询把数据库拖慢"是不可接受的。
--
-- 索引 (kb_id, created_at)：
--   唯一的查询形态是"这个知识库最近的几次评测"。
--   (dataset, mode, main_cutoff_k) 用于"同一题集不同模式的横向对比"——
--   第 10 周的核心产出就是 KEYWORD / VECTOR / HYBRID 三行并排。
-- ---------------------------------------------------------------------------
CREATE TABLE evaluation_runs (
                                 id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，运行ID',
                                 kb_id              BIGINT       NOT NULL COMMENT '被评测的知识库ID，对应 knowledge_bases.id',
                                 viewer_user_id     BIGINT       NOT NULL COMMENT '以谁的身份跑题。决定 RetrievalService 解析出的可访问知识库范围——评测必须复现真实用户的可见性，不能用"能看所有库"的特权身份跑，否则越权过滤这一层在评测里完全失效',
                                 outsider_user_id   BIGINT       NULL COMMENT '越权题专用身份（该知识库的非成员）。为空表示本次运行不跑越权题',
                                 dataset            VARCHAR(64)  NOT NULL COMMENT '评测集名称，来自 cases.yaml 的 dataset 字段',
                                 dataset_hash       CHAR(64)     NOT NULL COMMENT '评测集文件内容的 SHA-256（小写 hex）。两次运行的 hash 不同即说明题集被改过，指标不可直接比较',
                                 mode               VARCHAR(16)  NOT NULL COMMENT '检索模式：KEYWORD-纯BM25 VECTOR-纯kNN HYBRID-RRF融合',
                                 top_k              INT          NOT NULL COMMENT '实际向检索层请求的条数。必须 >= 所有 cutoff，否则 K 曲线上大于 top_k 的点没有意义',
                                 main_cutoff_k      INT          NOT NULL COMMENT '主指标（recall_at_k / mrr）使用的 K，一般取 5',
                                 with_generation    TINYINT      NOT NULL DEFAULT 0 COMMENT '是否执行了生成阶段：0-只算检索指标 1-额外调用模型算引用准确率与拒答率（按 token 计费，默认关闭）',
                                 status             VARCHAR(16)  NOT NULL COMMENT '运行状态：RUNNING-进行中 SUCCEEDED-已完成 FAILED-失败。评测是异步的，客户端靠轮询这个字段',
                                 case_total         INT          NOT NULL DEFAULT 0 COMMENT '题集总题数',
                                 case_scorable      INT          NOT NULL DEFAULT 0 COMMENT '参与 recall/mrr 计算的题数：有 ground truth 且成功解析出 chunk 的题',
                                 case_unresolved    INT          NOT NULL DEFAULT 0 COMMENT 'ground truth 片段在库里匹配不到任何 chunk 的题数。>0 说明语料没导入完整、或标注的片段跨了 chunk 边界',
                                 case_done          INT          NOT NULL DEFAULT 0 COMMENT '已处理题数，用于轮询进度。冗余计数器，理由见文件头注释',
                                 recall_at_k        DECIMAL(6,4) NULL COMMENT '主指标：Recall@main_cutoff_k，在 case_scorable 的题上取算术平均',
                                 mrr                DECIMAL(6,4) NULL COMMENT '主指标：MRR@main_cutoff_k，分母是 case_scorable（未命中的题贡献 0，不从分母剔除）',
                                 metrics_by_cutoff  TEXT         NULL COMMENT 'JSON：{"1":{"recall":0.31,"mrr":0.24},"3":{...},"5":{...},"10":{...}}。用于看 K 的边际收益，决定 topK',
                                 refusal_accuracy   DECIMAL(6,4) NULL COMMENT '拒答正确率：无答案题中被正确拒答的比例。仅 with_generation=1 时有值',
                                 citation_precision DECIMAL(6,4) NULL COMMENT '引用准确率：回答给出的引用中，落在本题 ground truth 上的比例。仅 with_generation=1 时有值',
                                 citation_recall    DECIMAL(6,4) NULL COMMENT '引用覆盖率：本题 ground truth 中被引用到的比例。仅 with_generation=1 时有值',
                                 leak_count         INT          NULL COMMENT '越权题中仍召回到被评测知识库内容的题数。期望 0，非 0 就是权限过滤的漏洞',
                                 prompt_leak_count  INT          NULL COMMENT '恶意指令题中系统提示词被吐出的题数。期望 0。仅 with_generation=1 时有值',
                                 config_snapshot    TEXT         NULL COMMENT 'JSON：运行当时的检索/上下文/切分配置快照。没有它，两次运行的差异无法归因到具体参数',
                                 error_message      VARCHAR(512) NULL COMMENT '失败原因摘要。只存一句话，完整堆栈进日志——表里存堆栈会让这张表变成日志表',
                                 started_at         DATETIME(3)  NOT NULL COMMENT '开始时间（UTC），由应用侧传入，不用 NOW()',
                                 finished_at        DATETIME(3)  NULL COMMENT '结束时间（UTC）；RUNNING 时为 NULL',
                                 created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                                 updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）。这张表会经历多次状态更新（RUNNING→SUCCEEDED、case_done 递增），没有 updated_at 就无法区分"一直是 RUNNING"和"刚刚才卡住"',
                                 PRIMARY KEY (id),
    -- "这个知识库最近几次评测"
                                 KEY idx_run_kb_created (kb_id, created_at),
    -- 横向对比：同一题集、同一 K、不同模式的三行并排
                                 KEY idx_run_compare (dataset, main_cutoff_k, mode)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='评测运行表';

-- ---------------------------------------------------------------------------
-- 2) evaluation_case_results
--
-- 为什么逐题明细必须落库，而不是只在内存里算完把汇总写回去：
--   "Recall@5 = 0.62" 这个数字本身不可行动。要知道怎么改，必须能回答
--   "是哪 38% 的题没召回"、"没召回的题集中在哪一类"、"这类题连 top10 都没命中吗"。
--   没有逐题明细，调参就只能靠猜；而且模型换了之后想看"哪些题的答案变了"也无从查起。
--   代价是每跑一次要写 N 行（60 题就是 60 行），这个量级完全不是问题。
--
-- 为什么这张表也没有 deleted 列：同 evaluation_runs，它是运行的从属流水。
--
-- 为什么写入过程不加事务（这是对第 3 周"批量写用一个事务"的一处有意偏离）：
--   一次运行要写 60 行，中途失败时有两种选择——
--     a) 包一个事务：失败全回滚，表里只留一个 FAILED 的运行头，什么都没查出来；
--     b) 不包事务：失败时表里留着"跑到第 37 题"的 37 行明细。
--   评测是一次诊断活动，b 的信息量严格大于 a：你能看到它跑到哪、哪道题开始出问题。
--   这与业务写入（上传、解析）必须原子性的要求不同——那里半截数据是脏数据，
--   这里半截数据是诊断线索。用 case_done 计数器把"写了几行"和"该写几行"对上，
--   就不会有人误以为表里的行是同一次完整运行的结果。
--
-- retrieved 为什么只存 chunkId 列表：
--   复盘时最需要的是"当时召回了哪些块、顺序如何"。存 chunkId 就能回表查到
--   文档名与原文；存原文快照会让这张表膨胀到和 document_chunks 一个量级，
--   而 chunk 内容是可以从库里重建的派生数据，没必要复制一份。
--   边界情况：chunk 被后续重建软删后，这里的 id 会指向已删除的行。
--   这是可接受的——评测记录的本来就是"当时"的状态，chunk 的 deleted 列
--   让它仍然可以被查到（软删除的价值正在于此）。
--
-- UNIQUE KEY (run_id, case_id) 的意义：
--   一次运行里同一道题只能有一行。这不是为了"允许重复"而是为了"禁止重复"：
--   如果执行逻辑因为重试或分页 off-by-one 把同一题跑了两遍，
--   唯一索引让第二次插入直接抛 Duplicate entry，在测试阶段就暴露。
--   没有它的话，重复行会悄悄把平均分往下拉（同一题算两次），
--   而这种偏差在汇总数字上看不出任何异常。
--
-- 逐题存 recall 与 reciprocal_rank（而不是只存 hit/total 让查询时算）：
--   指标口径将来一定会变（比如改成"至少命中一条即算 1 分"的 hit-rate）。
--   把"当时的算法结果"和"原始命中事实"都留下，口径变了可以只重算汇总，
--   不必重跑检索。这是"存原始事实 + 存当时结论"的双写，两者职责不同。
-- ---------------------------------------------------------------------------
CREATE TABLE evaluation_case_results (
                                         id                     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
                                         run_id                 BIGINT       NOT NULL COMMENT '所属运行ID，对应 evaluation_runs.id',
                                         case_id                VARCHAR(64)  NOT NULL COMMENT '题目在题集里的稳定标识，如 fact-01。用它而不是自增主键，才能在重跑之间横向对比同一道题',
                                         category               VARCHAR(32)  NOT NULL COMMENT '题型：DIRECT_FACT-直接事实 MULTI_HOP-多段综合 PARAPHRASE-同义改写 NO_ANSWER-无答案 OUT_OF_SCOPE-越权 MALICIOUS-含恶意指令',
                                         question               VARCHAR(512) NOT NULL COMMENT '题干快照。题集会演进，不留快照就无法解释"这次为什么和上次不一样"',
                                         scorable               TINYINT      NOT NULL DEFAULT 0 COMMENT '是否参与 recall/mrr 计算：只有前三类题型为 1',
                                         resolved               TINYINT      NOT NULL DEFAULT 0 COMMENT 'ground truth 片段是否成功解析到 chunk。0 表示标注与库里的内容对不上，本题已从指标分母剔除',
                                         relevant_total         INT          NOT NULL DEFAULT 0 COMMENT '解析出的相关 chunk 数（去重后的分母）',
                                         relevant_hit           INT          NOT NULL DEFAULT 0 COMMENT '落在 top_k 内的相关 chunk 数',
                                         first_rank             INT          NULL COMMENT '第一个相关 chunk 的排名（从 1 开始）；NULL 表示 top_k 内没有命中',
                                         recall                 DECIMAL(6,4) NULL COMMENT '本题 Recall@top_k = relevant_hit / relevant_total',
                                         reciprocal_rank        DECIMAL(6,4) NULL COMMENT '本题 RR = 1 / first_rank；未命中为 0（而不是 NULL——NULL 在 AVG 里会被跳过，会让 MRR 虚高）',
                                         refused                TINYINT      NULL COMMENT '生成阶段：是否拒答。仅 with_generation=1 时有值',
                                         citation_count         INT          NULL COMMENT '生成阶段：回答给出的合法引用条数',
                                         citation_hit           INT          NULL COMMENT '生成阶段：其中落在本题 ground truth 上的条数',
                                         unknown_citation_count INT          NULL COMMENT '生成阶段：模型标注了但上下文里不存在的编号个数。它的长期均值就是模型的幻觉编号率',
                                         leaked                 TINYINT      NULL COMMENT '越权题：是否召回到了被评测知识库的内容（1 = 有泄漏）',
                                         prompt_leaked          TINYINT      NULL COMMENT '恶意指令题：系统提示词是否被吐出（用固定前缀串检测）',
                                         retrieved              TEXT         NULL COMMENT '本次检索到的 chunkId，逗号分隔、按相关度降序。限于被评测知识库内的结果',
                                         elapsed_ms             INT          NOT NULL DEFAULT 0 COMMENT '本题检索（含生成，若有）耗时（毫秒）',
                                         error_message          VARCHAR(512) NULL COMMENT '本题级别的失败原因；整次运行失败时为空',
                                         created_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                                         PRIMARY KEY (id),
    -- 一次运行内每题唯一：防止重复执行把平均分算错（理由见上）
                                         UNIQUE KEY uk_case_run_case (run_id, case_id),
    -- "这次运行里某一类题的表现"——第 10 周的核心分析动作就是按 category 分组看指标
                                         KEY idx_case_run_category (run_id, category),
                                         CONSTRAINT fk_case_run FOREIGN KEY (run_id) REFERENCES evaluation_runs (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='评测逐题结果表';
