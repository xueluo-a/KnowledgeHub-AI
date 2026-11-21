# KnowledgeHub AI

企业知识库 + RAG 智能问答平台。上传文档 → 异步解析切分 → ES 双路索引（BM25 + 向量）→ 混合检索 → 大模型回答，**每个论断都带可回溯的原文引用**。

技术栈：Java 21 · Spring Boot 3.5.16 · MySQL 8 · Elasticsearch 8.17（IK 分词 + dense_vector kNN）· Redis 7 · MinIO · RabbitMQ · Spring AI · MyBatis-Plus + Flyway

![架构图](docs/architecture.svg)

## 一分钟跑起来

前置：JDK 21、Maven 3.9+、Docker（本机有 Docker 时可直接跑集成测试）。

```bash
# 1. 起依赖容器（MySQL 3307 / MinIO 9000+9001 / ES 9200 / Redis 6380）
docker compose -f src/main/resources/docker-compose.yml up -d

# 2. 起 RabbitMQ（compose 里没有这个服务，见下方"已知缺口"）
docker run -d --name knowledgehub-rabbitmq \
  -e RABBITMQ_DEFAULT_USER=knowledgehub \
  -e RABBITMQ_DEFAULT_PASS=knowledgehub \
  -p 5672:5672 -p 15672:15672 rabbitmq:3-management

# 3. 准备环境变量（全部地址/账号/密钥都在这个文件里，yml 不留默认值）
cp .env.example .env
#    然后编辑 .env，至少填 OPENAI_API_KEY；本机起的容器地址是 127.0.0.1

# 4. 启动（Flyway 自动建表到 V9；ES 索引由应用启动时自动创建）
#    必须在项目根目录执行：spring.config.import 用 file:.env，
#    那是相对「进程工作目录」解析的，从别处启动会读不到 .env
./mvnw spring-boot:run
```

`.env` 只用于本机与自建部署，已进 `.gitignore`。放到容器里跑时改用平台的环境变量注入，键名与本文件完全一致（同一套 `${...}` 占位符，两种来源都认）。

启动后：

| 入口 | 地址 | 说明 |
|---|---|---|
| Swagger UI | http://localhost:8080/swagger-ui.html | 全部接口可在线试调 |
| 健康检查 | http://localhost:8080/actuator/health | 匿名可访问 |
| 指标 | http://localhost:8080/actuator/metrics | 需 ADMIN 角色 |
| MinIO 控制台 | http://localhost:9001 | knowledgehub / knowledgehub-minio-secret |

**第一个请求**：`POST /api/v1/auth/register` 注册 → `POST /api/v1/auth/login` 拿 accessToken → 带 `Authorization: Bearer <token>` 调业务接口。把某个用户提为管理员：`UPDATE users SET role = 'ADMIN' WHERE username = '...'`（评测接口与 `/actuator/metrics` 需要）。

**演示主线**：建知识库 → 上传 PDF/MD/TXT（约 10 秒内状态从 UPLOADED 走到 READY）→ `POST /api/v1/retrieval/search` 试检索 → 建会话提问 → 回答里的 `[n]` 点开就是原文片段。精确命令见 [docs/demo-script.md](docs/demo-script.md)。

## 目录结构

```
src/main/java/com/knowledgehub/
├── common/      # ApiResponse/错误码/全局异常/requestId/分页排序白名单/Redis/缓存/幂等/限流
├── auth/        # JWT 认证、注册登录刷新、两层 ACL 的底层用户体系
├── knowledge/   # 知识库 CRUD、软删除、成员角色（OWNER/EDITOR/VIEWER）、Cache-Aside
├── document/    # 文档元数据、状态机、MinIO 存储、上传校验、解析切分、重建、MQ 任务
├── retrieval/   # ES 索引（IK + dense_vector）、BM25/向量/RRF 混合检索、embedding
├── conversation/# 会话与消息、RAG 组装、引用抽取与服务端校验、拒答
└── evaluation/  # 60 题评测集、Recall@K/MRR/引用准确率/泄漏检测，异步执行落库
```

12 周的逐周设计与取舍记录在 `开发文档/`（第 01~12 周，每篇都是九节结构：为什么 / 完整代码 / 逐段解释 / 验收标准 / 面试追问）。

## 配置

配置分两层：

- `src/main/resources/application.yml`：**结构**。参数值、阈值、TTL、超时、并发，每个都带「为什么是这个数」的注释。这一层不含任何环境相关的值。
- `.env`（项目根目录，已 gitignore）：**环境**。地址、端口、账号、密码、密钥、模型名，共 28 个键。模板见 `.env.example`。

yml 里只写 `${KEY}` 占位符、**不写默认值**。这样"忘了配"的表现是启动时报 `Could not resolve placeholder 'DB_HOST'`，而不是悄悄连到开发机的数据库、或者拿 dev 的 JWT 密钥签线上 token。代价是新环境必须复制 `.env.example` 后填值，不能零配置起跑。

加载方式是 `spring.config.import: optional:file:.env[.properties]`，所以 `.env` 走 properties 语法：**不写 `export` 前缀、值不加引号、反斜杠要转义**，并且必须在项目根目录启动。

| 键 | 作用 | 本地默认（见 `.env.example`） |
|---|---|---|
| `DB_HOST` `DB_PORT` `DB_NAME` `DB_USER` `DB_PASSWORD` | MySQL | `127.0.0.1:3307/knowledgehub` |
| `RABBITMQ_HOST` `RABBITMQ_PORT` `RABBITMQ_USER` `RABBITMQ_PASSWORD` | MQ | `127.0.0.1:5672` |
| `REDIS_HOST` `REDIS_PORT` `REDIS_PASSWORD` | Redis | `127.0.0.1:6380`，密码须与 compose 的 `--requirepass` 一致 |
| `MINIO_ENDPOINT` `MINIO_ACCESS_KEY` `MINIO_SECRET_KEY` `MINIO_BUCKET` | 对象存储 | `127.0.0.1:9000` |
| `ES_URI` `ES_USERNAME` `ES_PASSWORD` | Elasticsearch | `127.0.0.1:9200`；关了 xpack 时用户名密码留空 |
| `ES_CONTENT_ANALYZER` `ES_SEARCH_ANALYZER` | 索引分词器 | `ik_max_word` / `ik_smart` |
| `OPENAI_API_KEY` | embedding + chat 两个模型 | **模板里留空，必须自己填**，否则启动即失败（刻意：缺 key 的"能启动"比启动失败更难排查） |
| `CHAT_BASE_URL` `CHAT_MODEL` `EMBEDDING_BASE_URL` | 模型端点与名称 | 模板给的是示例域名，需替换 |
| `JWT_SECRET` | JWT 签名 | 模板给的是 `change-me-...`，**部署必须换**；换值会让所有已签发 token 失效 |
| `EVAL_DATASET` `EVAL_CORPUS` | 评测题集/语料位置 | 用打进 jar 的 classpath 资产 |

yml 里唯一仍带默认值的两个 `${...}` 是 `${knowledgehub.upload.max-file-size:20MB}` 和 `${knowledgehub.upload.max-request-size:25MB}`——它们引用的是**同一文件内的另一个键**，不是环境变量，默认值保留是为了键名写错时不至于静默变成"不限大小"。

## 测试

```bash
./mvnw test
```

单元测试（17 个用例的两个纯逻辑类）无需任何外部依赖即可跑；集成测试基于 Testcontainers，会真实启动 MySQL 8 / Elasticsearch 8.17 / MinIO / Redis 四个容器（冷启动约 40~60 秒），**需要本机可用 Docker**。测试基类：`src/test/java/com/knowledgehub/support/IntegrationTestSupport.java`。

压测资产在 `docs/loadtest/`（k6 脚本 + 报告模板）。注意：压测报告目前**尚未产生任何数据**，模板中的数字等待实测填写。

## 关键设计（面试速查）

| 决策 | 一句话理由 |
|---|---|
| MySQL + ES 双写，不用 PG 单引擎 | 一致性能靠「版本比对 + 全量重建」补偿；MySQL/ES 是国内 JD 关键词权重最高的组合 |
| 权限过滤写进 ES query 的 filter | 召回后再过滤会泄露存在性，且浪费 topK 名额 |
| 引用必须服务端校验属于本次召回集合 | 模型编造的来源比"不知道"更有害；全部越界强制拒答 |
| 缓存「数据」不缓存「决策」 | 角色过期 = 越权，名字过期 = 旧文案，不是一个量级的错误 |
| 失效只在事务提交后 | 事务里删缓存会与「回源旧值→回填」交错，旧值被写回直到 TTL |
| 幂等失败必须释放 key | 一次 5xx 不能把用户锁死整个 TTL |
| 令牌桶用 Lua + Redis TIME | Java 侧五步并发会超发；多实例用应用时钟各补一次 = 速率变 N 倍 |
| 三种保护全部 fail-open，但限流带 degraded 标记 | 辅助组件故障不该制造更大故障；但「限流没工作」不能被读成「系统健康」 |
| 文档状态机只在服务端推进 | 客户端指定状态等于把不变量交给对手维护 |

完整版（含 15 个模拟面试问答）见 [docs/mock-interview.md](docs/mock-interview.md)。

## 已知缺口（诚实清单）

1. **压测未跑**：`docs/loadtest/report-template.md` 全待填，文档中没有任何性能数字。
2. **docker-compose.yml 缺 RabbitMQ 服务**：第 5 周开发时用的是 VM 上单独起的 MQ，compose 里只有 `rabbitmq-data` 卷没有服务定义。
3. **集成测试未在 CI 上跑过**：第 8~11 周的集成测试需要在有 Docker 的机器上验证。
4. **第 2/3 周的 10 个单元测试类未补齐**（代码已交付，测试遗留）。
5. **VM 3307 端口转发故障未修**：`vmnetnat.conf` 的 3307→VM 转发失效，宿主 `localhost:3307` 探测成功是假阳性。
6. V2 范围外（明确不做）：多租户、Agent 工具调用、Prometheus/Grafana、CI、SSE 流式、查询改写。

## 相关文档

- [接口文档](docs/api.md) · [ER 图](docs/er-diagram.svg) · [演示脚本](docs/demo-script.md)
- [简历项目段落](docs/resume.md) · [模拟面试 15 问](docs/mock-interview.md)
- [压测资产](docs/loadtest/) · [周开发文档](开发文档/)
