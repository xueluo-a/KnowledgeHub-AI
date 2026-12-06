# KnowledgeHub AI

[![Java](https://img.shields.io/badge/Java-21-blue.svg)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.16-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Elasticsearch](https://img.shields.io/badge/Elasticsearch-8.17.8-yellow.svg)](https://www.elastic.co/)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-1.0.0-purple.svg)](https://spring.io/projects/spring-ai)
[![License: MIT](https://img.shields.io/badge/License-MIT-lightgrey.svg)](LICENSE)

面向多知识库协作与企业文档检索场景的 **RAG 知识管理后端系统**（基于 Java 21 + Spring Boot 3）。  
涵盖 **认证鉴权与知识库级 ACL**、**MinIO + RabbitMQ 可靠异步文档摄入**、**Elasticsearch IK + kNN 混合检索（RRF 融合）**、**带引用校验防幻觉的多轮 RAG 问答**、**离线 RAG 评测引擎** 以及 **Redis Cache-Aside / 幂等 / Lua 令牌桶限流**。

---

## 核心特性

- **双 Token 认证与细粒度知识库权限（ACL）**
  - 无状态 JWT Access Token（15 分钟）+ 数据库哈希存储、旋转作废的 Refresh Token（7 天）。
  - 知识库成员分级授权（`OWNER` / `EDITOR` / `VIEWER`），对越权访问统一返回 `404 RESOURCE_NOT_FOUND` 防止资源 ID 枚举，并在删除/降级最后一个 `OWNER` 时通过 `SELECT ... FOR UPDATE` 并发保护。
- **可靠的异步文档处理流水线**
  - **四重上传校验**：扩展名白名单（`pdf` / `md` / `txt`）→ 文件魔数与编码内容嗅探 → 单文件大小（20MB）与单库篇数（500 篇）限额 → 同库 SHA-256 重复拦截。
  - **存储与调度分离**：文件直传 MinIO，接口仅落库与发布消息；RabbitMQ 配置 `publisher-confirm`、手动 ACK、`prefetch=1`、指数退避重试、死信队列及数据库兜底重扫器，配合 `UPDATE ... WHERE status = ...` 状态机 CAS 抢占。
  - **页码感知解析与分块**：基于 Apache PDFBox 按页抽取文本并保留页码映射，结合段边界合并与长度硬切（`TextChunker`），保留 `content_hash` 与 `chunking_version`。
- **混合检索与索引版本一致性**
  - Elasticsearch 单索引同时承载 `ik_max_word`/`ik_smart` BM25 文本与 `dense_vector`（HNSW）向量字段，并在查询阶段通过 `filter` 注入用户可访问知识库范围（`selectAccessibleKbIds`），从结构上杜绝检索越权。
  - 支持 `KEYWORD` / `VECTOR` / `HYBRID`（RRF 倒数排名融合，常数 `k=60`），并通过 `doc_version` 控制异步写入顺序及单文档/整库索引重建。
- **严谨的 RAG 问答与引用闭环**
  - 基于条数（默认 8 条）与字符数（默认 6000 字符）双预算组装上下文，结合多轮历史对话（默认保留 3 轮）构建提示词。
  - 服务端抽取模型返回的 `[n]` 引用编号并校验是否完全落在本轮召回结果集内：无召回或引用全部越界时以业务成功态拒答（`HTTP 200` + `refused=true` + `NO_CONTEXT` / `INVALID_CITATION`），与上游模型不可用（`503 LLM_UNAVAILABLE`）严格区分。
- **内置 RAG 离线评测体系**
  - 基于带 `dataset_hash` 校验的题集与语料，异步评估检索指标（`Recall@K`、`MRR`、K 曲线）与生成/权限安全指标（`refusalAccuracy`、`citationPrecision`、`citationRecall`、`leakCount`、`promptLeakCount`）。
- **高可用与接口防护**
  - 知识库基础元数据采用 Redis Cache-Aside（事务提交后失效 + 空值防穿透，权限判定不落缓存）。
  - 写接口支持双模式幂等：`Idempotency-Key` 请求头（24h 长窗口，5xx 自动释放）+ 请求体摘要自动防重（5s 窗口）。
  - 基于 Redis Lua 脚本原子执行令牌桶限流（按 `auth` / `chat` / `retrieval` / `heavy` / `default` 分桶，Redis 异常时 fail-open 降级）。

---

## 系统架构与数据模型

### 总体架构

![KnowledgeHub AI 系统架构](docs/architecture.svg)

### 数据库 ER 图（Flyway V1–V9 共 12 张核心表）

![KnowledgeHub AI ER 图](docs/er-diagram.svg)

---

## 技术栈

| 类别 | 组件与版本 | 用途说明 |
|---|---|---|
| 核心框架 | Java 21 · Spring Boot 3.5.16 · Spring Security | Web 服务、参数校验、Filter 防护链、认证授权 |
| AI 接入 | Spring AI 1.0.0 (`spring-ai-openai`) | OpenAI 兼容 ChatModel / EmbeddingModel 接入与受控重试 |
| 持久层与迁移 | MySQL 8.0 · MyBatis-Plus 3.5.17 · Flyway | 业务主存储、SQL 控制、V1–V9 增量结构迁移 |
| 检索与向量 | Elasticsearch 8.17.8 · `elasticsearch-java` · `analysis-ik` | 中文分词 BM25 全文检索 + HNSW 向量 kNN 与 RRF 融合 |
| 异步与存储 | RabbitMQ 3.13 · MinIO | 文档解析/清理任务可靠投递、死信重试与原件对象存储 |
| 缓存与防护 | Redis 7 · Lettuce · Lua (`token_bucket.lua`) | Cache-Aside、并发幂等锁、原子令牌桶限流 |
| 文档与接口 | Apache PDFBox 3.0.8 · Springdoc OpenAPI 2.8.9 · JJWT 0.12.7 | PDF 抽取、Swagger UI 在线文档、JWT 双令牌签发校验 |
| 测试与压测 | JUnit 5 · Mockito · Testcontainers · k6 | 单元测试、真实容器集成测试与读写/问答压测脚本 |

---

## 模块结构

```text
.
├── docker-compose.yml                  # 本地一键中间件编排（MySQL / MinIO / RabbitMQ / ES+IK / Redis）
├── .env.example                        # 环境变量配置模板
├── docs/
│   ├── api.md                          # REST API 接口参考文档
│   ├── architecture.svg                # 系统架构图
│   ├── er-diagram.svg                  # 数据库 ER 图
│   └── loadtest/                       # k6 压测脚本与执行指南
└── src/
    ├── main/java/com/knowledgehub/
    │   ├── auth/                       # 注册登录、双 Token 刷新、用户目录搜索
    │   ├── common/                     # 统一响应信封、异常处理、幂等过滤器、Lua 令牌桶限流
    │   ├── knowledge/                  # 知识库 CRUD、成员管理、ACL、Redis Cache-Aside
    │   ├── document/                   # 文档上传校验、MinIO 存储、RabbitMQ 异步任务、PDF 切分解析
    │   ├── retrieval/                  # Embedding 批处理、ES 单索引写入/重建、RRF 混合检索
    │   ├── conversation/               # 多轮会话、上下文裁剪、RAG 问答、引用校验
    │   └── evaluation/                 # 数据集加载、Recall/MRR/引用/越权评测流水线
    └── main/resources/
        ├── application.yml             # 统一配置与占位符映射
        ├── db/migration/               # Flyway V1~V9 SQL 脚本
        ├── evaluation/                 # 内置示例评测数据集与语料
        ├── mapper/                     # MyBatis XML 映射文件
        └── redis/token_bucket.lua      # 原子令牌桶限流 Lua 脚本
```

---

## 快速开始

### 1. 环境准备

- **JDK 21**
- **Maven 3.9+**（或使用仓库自带 `./mvnw` / `mvnw.cmd`）
- **Docker & Docker Compose**
- 一个兼容 OpenAI 协议的模型 API Key（用于 Chat 与 Embedding，如 OpenAI、阿里云百炼、SiliconFlow 或本地 Ollama）

### 2. 配置环境变量

在仓库根目录复制模板文件并填写模型端点与密钥：

```bash
cp .env.example .env
```

编辑 `.env` 中的模型配置（注意：`CHAT_BASE_URL` 与 `EMBEDDING_BASE_URL` **不要**携带末尾 `/v1`，且 `EMBEDDING_DIMENSION` 需与所用向量模型输出维度严格一致）：

```properties
CHAT_BASE_URL=https://api.openai.com
EMBEDDING_BASE_URL=https://api.openai.com
OPENAI_API_KEY=your-api-key-here
CHAT_MODEL=gpt-4o-mini
EMBEDDING_MODEL=text-embedding-3-small
EMBEDDING_DIMENSION=1536
```

### 3. 启动中间件基础设施

```bash
docker compose up -d
```

初次启动会自动完成以下初始化（注意 ES IK 插件初始化容器需访问 `release.infinilabs.com` 下载与 8.17.8 匹配的插件词典）：
- **MySQL 8.0**：映射宿主机端口 `3307`，库名 `knowledgehub`
- **MinIO**：S3 API 端口 `9000`、控制台 `9001`，自动初始化桶 `knowledgehub-docs`
- **RabbitMQ**：AMQP 端口 `5672`、管理控制台 `15672`
- **Elasticsearch 8.17.8 + analysis-ik**：HTTP 端口 `9200`（本地开发单节点免密模式）
- **Redis 7**：映射宿主机端口 `6380`，启用密码鉴权与 `allkeys-lru` 淘汰策略

可通过 `docker compose ps` 确认所有容器健康就绪。

### 4. 启动应用

在仓库根目录运行（应用将自动执行 Flyway `V1`–`V9` 建表脚本）：

```bash
# Linux / macOS
./mvnw spring-boot:run

# Windows PowerShell
mvnw.cmd spring-boot:run
```

启动成功后访问：
- **Swagger UI**：`http://localhost:8080/swagger-ui.html`
- **健康检查**：`http://localhost:8080/actuator/health`
- **接口文档**：[docs/api.md](docs/api.md)

---

## 核心工程设计与权衡

| 设计决策 | 实现方案 | 工程取舍与理由 |
|---|---|---|
| 检索与存储选型 | MySQL 存关系状态 + ES 单索引承载 BM25 & kNN | 贴合主流 Java 检索架构；BM25 与 `dense_vector` 同文档写入，避免双索引不一致，靠 `doc_version` 与重建任务保障最终一致 |
| 权限隔离位置 | ES 查询层注入 `filter(kbIds)` | 召回后再过滤不仅浪费 `topK` 配额，还会泄露存在性；下推至查询层结构性隔离跨库数据 |
| AI 模型集成 | 仅引入 `spring-ai-openai` 显式装配 Bean | 避开自动配置默认 10 次/180s 指数退避重试，显式控制 Embedding/Chat 各自超时与失败边界 |
| 引用防幻觉 | 服务端编号映射 + 子集校验 | 不信任 LLM 自发输出的引用号；全量越界触发业务级 `200 refused`，与 `503 LLM_UNAVAILABLE` 明确解耦 |
| 缓存与并发保护 | 仅缓存基础信息 + `afterCommit` 失效 + 双模式幂等 + Lua 令牌桶 | 成员角色实时查库防止权变更窗口越权；Lua 在 Redis 内原子取令牌并用服务端 `TIME` 避免多实例时钟漂移 |

---

## 测试与压测

### 自动化测试

项目测试分为两类：
- **纯单元测试**（不依赖 Docker）：涵盖 API 信封、异常处理、切分解析、RRF 融合、引用校验、评测指标计算、幂等键与限流规则匹配等核心纯逻辑与 Web 层测试。
  ```bash
  ./mvnw test -DexcludedGroups=integration
  ```
- **容器集成测试**（标注 `@Tag("integration")`，基于 Testcontainers）：拉起真实 MySQL 8、Elasticsearch 8.17、MinIO 与 Redis 7 容器，覆盖上传下载、任务流水线、混合检索、缓存与限流准入控制等端到端链路（运行前需确保本机 Docker 可用）。
  ```bash
  ./mvnw test
  ```

### k6 性能压测

压测脚本（缓存收益对比、限流验证、RAG 问答链路延迟观测）及详细执行步骤见 [docs/loadtest/README.md](docs/loadtest/README.md)。

---

## 开源许可

本项目基于 [MIT License](LICENSE) 开源。
