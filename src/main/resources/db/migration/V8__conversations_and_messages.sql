-- V8__conversations_and_messages.sql
-- 第 9 周增量：RAG 问答链路的三张表。
--   conversations   会话（一次持续的对话）
--   messages        消息（一问一答各一行）
--   message_sources 引用落库（回答里每个 [n] 指向的真实 chunk）
--
-- 三张表的关系是严格的一条链：conversation 1:N message 1:N message_source。
-- 没有横向关联，因为 RAG 的产物本质上就是"一段对话 + 它对哪些原文片段负责"。

-- ---------------------------------------------------------------------------
-- 1) conversations
--
-- 为什么这张表加软删除、messages / message_sources 不加：
--   项目约定里 deleted 列是为"用户独立可见、删除后可能重建同名"的业务实体设计的
--   （知识库靠 (owner_id, name, deleted) 支持删后重建同名，文档同理）。
--   会话符合这条：用户删掉「报销流程」这个会话后，可能马上再开一个同名的。
--   消息和引用片段则完全不独立——它们的存在意义就是"属于某个会话"，
--   没有"删除后重建同名消息"这种语义，也不能单独删除一条消息（V2 范围外）。
--   给它们加 deleted 的结果是：每条查询都要多一个 AND deleted = 0，
--   而删掉的会话本来就查不到它的消息（所有读取都以会话为入口、会话列表已滤除
--   deleted != 0 的行），这个条件永远不会起作用。
--   所以：会话软删除，消息与引用靠"父会话是否可见"来控制可见性。
--
-- last_message_at 为什么是冗余列（可以由 MAX(messages.created_at) 算出来）：
--   会话列表要按"最近活跃"排序并分页。若从 messages 聚合，SQL 会变成
--   "先按 conversation_id 分组求 max，再 join 回会话表，最后 order by + limit"——
--   分组结果集无法走索引排序，数据量一大就要写临时表。
--   代价是它在"写入消息"时要同步更新，两步不在同一个事务里时会短暂不一致；
--   而它只影响列表排序，不影响任何正确性判断，短暂不一致可以接受。
--   反过来，如果把它当"权威数据"去算"这个会话最后说了什么"，就会踩坑。
--
-- 索引 (user_id, deleted, last_message_at) 的列序理由：
--   会话列表的唯一查询形态是 WHERE user_id = ? AND deleted = 0
--   ORDER BY last_message_at DESC LIMIT ?。前两列等值、第三列排序，
--   MySQL 可以完全按索引顺序扫描并直接取前 N 行，不需要 filesort。
--   如果把 last_message_at 放第二列、deleted 放第三列，排序就用不上索引了。
-- ---------------------------------------------------------------------------
CREATE TABLE conversations (
                                id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，会话ID',
                                user_id         BIGINT       NOT NULL COMMENT '所属用户ID，对应 users.id；会话是私有的，不共享',
                                title           VARCHAR(128) NOT NULL COMMENT '会话标题，首轮提问时由服务端截取问题前若干字符生成，之后不再变更',
                                last_message_at DATETIME(3)  NULL COMMENT '最后一条消息的时间（UTC）；新建但未提问时为 NULL。冗余列，仅供会话列表排序',
                                deleted         BIGINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0-未删除；非 0 表示已删除，值等于该行 id',
                                created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                                updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新时间（UTC）',
                                PRIMARY KEY (id),
    -- 会话列表的主查询路径：某用户的、未删除的、按最近活跃倒序
                                KEY idx_conv_user_last (user_id, deleted, last_message_at),
    -- 用户被物理删除时才需要级联；正常业务里 users 不会被物理删除，
    -- 加外键的目的是防止 user_id 写成一个不存在的用户（写入期就报错，而不是产生孤儿会话）
                                CONSTRAINT fk_conv_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='问答会话表';

-- ---------------------------------------------------------------------------
-- 2) messages
--
-- 为什么按 id 排序而不是 created_at：
--   拉历史消息是 WHERE conversation_id = ? ORDER BY id DESC LIMIT ?。
--   id 是自增主键，天然唯一且单调；created_at 是 DATETIME(3)，
--   同一毫秒内"用户消息"和"助手回答"完全可能落成同一个值——
--   这时 ORDER BY created_at 的结果顺序不确定，分页会出现"某条消息重复出现、
--   另一条消息永远看不到"。这是用时间戳做游标最经典的分页重复/丢行问题，
--   第 3 周的列表接口曾用"补一个唯一列兜底"解决，这里直接改用 id 更彻底。
--
-- content 用 MEDIUMTEXT（16MB）而不是 TEXT（64KB）：
--   TEXT 对中文约 2 万字，正常回答远小于这个量；但"上限"这件事一旦触发就是
--   插入报错（严格模式下 1406 Data too long），用户拿到 500 而不是被截断的回答。
--   MySQL 的 TEXT / MEDIUMTEXT / LONGTEXT 用的是同一种"外部存储 + 行内指针"方式，
--   长度上限不同不带来额外的存储或性能代价，选大的那个只是把"极端情况下的报错"
--   换成"极端情况下的正常存储"。
--
-- refused / refusal_reason 为什么要落库：
--   "系统答不上来"和"系统没有命中任何文档"是两种完全不同的产品状态，
--   前者要给用户看固定话术，后者要在第 10 周评测里算拒答率。
--   如果只在日志里记，评测就得去扒日志；落库之后一条 GROUP BY 就能出统计。
--
-- 没有 deleted 列，理由见 conversations 表注释。
-- ---------------------------------------------------------------------------
CREATE TABLE messages (
                          id                BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键，消息ID；同时是同一会话内的排序依据',
                          conversation_id   BIGINT      NOT NULL COMMENT '所属会话ID，对应 conversations.id',
                          role              VARCHAR(16) NOT NULL COMMENT '角色：USER-用户提问 ASSISTANT-助手回答',
                          content           MEDIUMTEXT  NOT NULL COMMENT '消息正文。USER 是原始问题；ASSISTANT 是模型回答，含 [1][2] 这类引用标记',
                          retrieval_mode    VARCHAR(16) NULL COMMENT '本次检索用的模式：KEYWORD/VECTOR/HYBRID；仅 ASSISTANT 有值',
                          refused           TINYINT     NOT NULL DEFAULT 0 COMMENT '是否拒答：0-正常回答 1-拒答（未调模型或引用不可信）',
                          refusal_reason    VARCHAR(32) NULL COMMENT '拒答原因码：NO_CONTEXT-无召回 NO_CITATION-模型未标注引用 INVALID_CITATION-引用全部越界；仅 refused=1 时非空',
                          hit_count         INT         NULL COMMENT '检索召回的 chunk 条数（去重后）；仅 ASSISTANT 有值',
                          context_char_count INT        NULL COMMENT '实际拼进 prompt 的上下文总字符数；用于观察上下文预算是否被打满',
                          model             VARCHAR(64) NULL COMMENT '生成本条回答的模型标识；换模型后回看历史回答时能分辨来源',
                          prompt_tokens     INT         NULL COMMENT '输入 token 数（由模型返回的用量填充，缺失时为 NULL）',
                          completion_tokens INT         NULL COMMENT '输出 token 数（同上）',
                          latency_ms        INT         NULL COMMENT '从发起检索到拿到回答的耗时（毫秒），不含落库时间',
                          request_id        VARCHAR(64) NULL COMMENT '触发本次问答的 HTTP requestId，用于把一次问答和当时的所有日志串起来',
                          created_at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                          PRIMARY KEY (id),
    -- 历史消息的唯一查询形态：某会话内按 id 倒序取最近 N 条。
    -- (conversation_id, id) 上既能做等值定位，又能让 MySQL 反向扫描取"最大的 N 个 id"。
                          KEY idx_msg_conv_id (conversation_id, id),
                          CONSTRAINT fk_msg_conv FOREIGN KEY (conversation_id) REFERENCES conversations (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话消息表';

-- ---------------------------------------------------------------------------
-- 3) message_sources
--
-- 这张表是"不许编造来源"这条产品规则的物理落地：
--   模型在回答里写 [1][2]，服务端把每个编号翻译成一条真实的 chunk 记录落在这里。
--   客户端渲染"来源"时只读这张表，不解析模型输出——模型输出里除了编号什么都不带，
--   连文档名都不让它写。这样即使模型胡说，它也编不出一个不存在的来源。
--
-- quote_text 存的是 chunk 的真实原文，不是模型复述的片段：
--   模型复述会有"看起来很像但改了两个字"的风险，而引用展示的目的恰恰是
--   "让用户能核对原文"。存模型生成的引文等于把可信度建立在模型没有改写上，
--   这是 RAG 系统里最常见的一处自欺。所以这一列的值来自召回结果，
--   与模型输出完全无关（见 CitationBinder）。
--
-- 为什么 score 也存：
--   第 10 周评测要回答"引用准确率"和"召回质量"两个问题。回答时段的 score
--   是当时那次检索的真实分数，事后无法重算（索引会重建、文档会更新）。
--   存下来才能在评测时区分"引用错了"和"召回本来就错了"。
--
-- UNIQUE KEY (message_id, citation_no) 为什么是唯一索引而不是普通索引：
--   一条回答里的 [1] 只能指向一个 chunk。如果引用装配逻辑出 bug（比如两层循环
--   重复处理同一个编号），唯一索引会让第二次插入直接抛 Duplicate entry，
--   在测试阶段就暴露；普通索引则会静默写入两行 [1]，前端渲染出两个"来源 1"，
--   而这种脏数据没有任何后续逻辑能发现它。让数据库约束兜底业务不变量，
--   是第 1 周就定下的原则（见项目约定"数据库约束与事务共同保证业务正确性"）。
--
-- 没有 (message_id) 单列索引：上面的唯一索引最左前缀已经是 message_id，
-- 查"某条消息的全部引用"走它就够。多建一个只会增加写放大。
-- ---------------------------------------------------------------------------
CREATE TABLE message_sources (
                                 id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
                                 message_id    BIGINT       NOT NULL COMMENT '所属回答消息ID，对应 messages.id',
                                 citation_no   INT          NOT NULL COMMENT '引用编号 n，对应回答正文里的 [n]，从 1 开始',
                                 chunk_id      BIGINT       NOT NULL COMMENT '被引用的文档块ID，对应 document_chunks.id',
                                 document_id   BIGINT       NOT NULL COMMENT '所属文档ID，对应 documents.id（冗余，避免渲染时再 join）',
                                 kb_id         BIGINT       NOT NULL COMMENT '所属知识库ID，对应 knowledge_bases.id（冗余，用于按库统计引用分布）',
                                 document_name VARCHAR(255) NOT NULL COMMENT '文档名称快照。文档改名后历史回答仍显示当时的名字——引用是对"当时读到的原文"的承诺，不该被后来的改名改写',
                                 chunk_index   INT          NOT NULL COMMENT '该 chunk 在文档内的序号，从 0 开始；用于"打开原文定位到大致位置"',
                                 page_start    INT          NULL COMMENT '起始页（仅 PDF，从 1 开始）；非 PDF 为 NULL',
                                 page_end      INT          NULL COMMENT '结束页（含）；非 PDF 为 NULL',
                                 quote_text    TEXT         NOT NULL COMMENT '被引用 chunk 的真实原文快照，来自召回结果而非模型输出',
                                 score         DOUBLE       NULL COMMENT '该 chunk 在本次检索中的分数（量纲随检索模式变化，仅供评测与排障，不对客户端暴露）',
                                 created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
                                 PRIMARY KEY (id),
    -- 一条回答里每个引用编号唯一；同时是"查某条消息的全部引用"的查询路径
                                 UNIQUE KEY uk_ms_msg_citation (message_id, citation_no),
    -- 反查"这个 chunk 被哪些回答引用过"：排查某段内容是否在污染回答、或被反复引用
                                 KEY idx_ms_chunk (chunk_id),
                                 CONSTRAINT fk_ms_msg FOREIGN KEY (message_id) REFERENCES messages (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='回答引用来源表';
