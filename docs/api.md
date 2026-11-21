# 接口文档（第 12 周定稿）

> 2026-11-05 增补：`GET /api/v1/users` 与 `/api/v1/kbs/{kbId}/members` 四个接口。
> 这两组接口补的是第 2 周就设计好、但一直没有写入口的成员管理面（`kb_members` 在此之前只能靠建库时那一行 OWNER 写入）。

Base URL：`http://localhost:8080`。除标注「匿名」的接口外，都需要 `Authorization: Bearer <accessToken>`。
在线调试入口：Swagger UI（http://localhost:8080/swagger-ui.html，由 springdoc 从代码注解生成，本文件是面向评审的静态快照）。

## 通用约定

### 响应信封

```json
{
  "code": "SUCCESS",
  "message": null,
  "data": { },
  "requestId": "7f3a9c1e..."
}
```

- `code`：String 业务码，成功恒为 `SUCCESS`；失败时是 `ErrorCode` 枚举的 code（13 个，见附录）。
- `message`：仅失败时有值，是给用户看的文案，不保证稳定（不要用它做分支）。
- `requestId`：每个请求由 `RequestIdFilter` 生成，写进响应头 `X-Request-Id`，排障时拿它 grep 日志。

### 分页

列表接口统一收 `page`（默认 1）、`size`（默认 20，有上限）、`sortBy` + `order`（排序字段白名单，传白名单外的值报 `VALIDATION_ERROR`）；统一返回：

```json
{ "records": [ ], "total": 137, "page": 1, "size": 20, "totalPages": 7 }
```

### 错误码速查

| code | HTTP | 含义 |
|---|---|---|
| VALIDATION_ERROR | 400 | 参数校验失败（data 里是 FieldViolation 列表） |
| BAD_REQUEST | 400 | 请求格式不正确 |
| UNAUTHORIZED / TOKEN_EXPIRED / TOKEN_INVALID | 401 | 未认证 / 令牌过期 / 令牌无效 |
| FORBIDDEN | 403 | 已认证但无权限（如非成员访问 KB） |
| RESOURCE_NOT_FOUND | 404 | 不存在或无权（**越权一律 404 不返回 403，防枚举**——除明确角色不足的场景） |
| CONFLICT | 409 | 资源状态冲突（如重名） |
| IDEMPOTENCY_CONFLICT | 409 | 同一幂等键重复提交（见 Idempotency-Key 一节） |
| PAYLOAD_TOO_LARGE | 413 | 文件超过 20MB 上限 |
| UNSUPPORTED_MEDIA_TYPE | 415 | 扩展名与真实内容不符，或类型不在白名单 |
| EVALUATION_DATASET_INVALID | 422 | 评测集资产与语料/代码对不上 |
| RATE_LIMIT_EXCEEDED | 429 | 超过接口限流（响应头带 Retry-After） |
| INTERNAL_ERROR | 500 | 服务端 bug（不返回异常细节） |
| LLM_UNAVAILABLE | 503 | 模型服务不可用（责任方是上游，不是代码缺陷） |

### 幂等与限流

- 写接口支持 `Idempotency-Key: <8-128 位字母数字下划线连字符>` 请求头：24 小时内同一 key 重发返回 `IDEMPOTENCY_CONFLICT`；首次请求以 5xx 结束时自动释放。
- 不带头的写请求按 `userId + method + path + body 摘要` 做 5 秒自动去重（防双击/网络重发）。
- 限流分组见 `application.yml` 的 `knowledgehub.rate-limit`：auth（按 IP）、chat（按用户，6 次/分钟）、retrieval、heavy、default 兜底。响应头：`X-RateLimit-Rule` / `X-RateLimit-Remaining`。

---

## 1. 认证与用户 /api/v1/auth、/api/v1/users

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/auth/register | 匿名 | 注册 |
| POST | /api/v1/auth/login | 匿名（按 IP 限流） | 登录，返回双 token |
| POST | /api/v1/auth/refresh | 匿名 | 用 refreshToken 换新 accessToken |
| POST | /api/v1/auth/logout | 匿名（需带合法 token） | 吊销 refreshToken |
| GET | /api/v1/auth/me | 登录 | 当前用户 |
| GET | /api/v1/users | 登录 | 按关键字搜人（选成员用） |

### POST /register

```json
// 请求
{ "username": "alice", "email": "alice@example.com", "password": "passw0rd123", "displayName": "Alice" }
```
- `username`：`^[A-Za-z0-9_]{3,32}$`；`password`：8–64 位（只约束长度不约束复杂度，理由见 NIST 800-63B）；`displayName` ≤64。

```json
// 响应 data（UserView）
{ "id": 7, "username": "alice", "email": "alice@example.com", "displayName": "Alice", "role": "USER", "createdAt": "2026-11-03T08:00:00.000" }
```
- 时间字段均为 UTC 的 `LocalDateTime`，格式 `yyyy-MM-dd'T'HH:mm:ss.SSS`。

### POST /login

```json
// 请求
{ "username": "alice", "password": "passw0rd123" }
```
```json
// 响应 data（AuthResponse）
{ "accessToken": "eyJ...", "refreshToken": "eyJ...", "tokenType": "Bearer", "expiresIn": 900,
  "user": { "id": 7, "username": "alice", "email": "alice@example.com", "displayName": "Alice", "role": "USER", "createdAt": "..." } }
```
- accessToken 15 分钟（`PT15M`）；refreshToken 7 天，库中只存 hash。密码错误返回 `UNAUTHORIZED`，不区分"用户不存在"与"密码错"。

### POST /refresh

```json
{ "refreshToken": "eyJ..." }
```
→ 同 login 的响应；旧的 refreshToken 立即作废（旋转刷新）。

### POST /logout

请求头带 accessToken，body 传 `{ "refreshToken": "eyJ..." }` → `data: null`。

### GET /users

给"选人"场景用：按关键字匹配 `username` 或 `displayName`，只返回启用用户。

```
GET /api/v1/users?keyword=zhang&limit=10
```

```json
// 响应 data（UserBriefView 数组，直接是数组不是分页对象）
[ { "id": 7, "username": "zhangsan", "displayName": "张三" } ]
```
- 不返回 email / role / status：这是任何登录用户都能调的接口，字段越少泄露面越小。需要完整信息走 `GET /auth/me`。
- 条数硬上限 20（服务端截断，传 999 也只给 20），避免变成"导出全员用户名"的通道。
- `keyword` 可省略，此时返回前若干启用用户——联想下拉第一次展开时用户还没输入，返回空会让人以为系统里没人。

---

## 2. 知识库 /api/v1/kbs

| 方法 | 路径 | 需要的 KB 角色 | 说明 |
|---|---|---|---|
| POST | /api/v1/kbs | 登录 | 创建（创建者自动成为 OWNER） |
| GET | /api/v1/kbs | 登录 | 我可见的列表（成员身份 JOIN） |
| GET | /api/v1/kbs/{kbId} | VIEWER | 详情（含我的角色 myRole） |
| PUT | /api/v1/kbs/{kbId} | EDITOR | 改名称/简介 |
| DELETE | /api/v1/kbs/{kbId} | OWNER | 删除（级联软删文档，异步清 chunk 与向量） |

```json
// POST / 请求（KbCreateRequest）
{ "name": "员工手册", "description": "2026 版" }
```
```json
// GET /{kbId} 响应 data（KbView）
{ "id": 3, "ownerId": 7, "name": "员工手册", "description": "2026 版",
  "myRole": "OWNER", "createdAt": "...", "updatedAt": "..." }
```
- `myRole` 永远现查 ACL 不落缓存（缓存只存基础信息）。
- 删除是软删除（`deleted = 行 id`），同名 KB 删除后可重建。
- 详情接口有 Cache-Aside（TTL 5 分钟，更新/删除时提交后主动失效）。

### 成员 /api/v1/kbs/{kbId}/members

| 方法 | 路径 | 需要的 KB 角色 | 说明 |
|---|---|---|---|
| GET | /api/v1/kbs/{kbId}/members | VIEWER | 成员列表（OWNER → EDITOR → VIEWER 排序） |
| POST | /api/v1/kbs/{kbId}/members | OWNER | 添加成员 |
| PUT | /api/v1/kbs/{kbId}/members/{userId} | OWNER | 修改角色（幂等，同角色直接返回） |
| DELETE | /api/v1/kbs/{kbId}/members/{userId} | OWNER | 移除成员（允许移除自己） |

```json
// POST / 请求（KbMemberAddRequest）
{ "userId": 7, "role": "EDITOR" }
```
```json
// GET / 响应 data（KbMemberView 数组）
[ { "userId": 2, "username": "owner01", "displayName": "库主", "role": "OWNER",
    "self": true,  "joinedAt": "2026-11-05T03:56:54.826" },
  { "userId": 7, "username": "zhangsan", "displayName": "张三", "role": "EDITOR",
    "self": false, "joinedAt": "2026-11-05T08:10:53.211" } ]
```
- 路径参数是 **userId**（不是 kb_members 主键）：客户端唯一能自行推导的成员标识就是 userId。
- `role` 只接受 `VIEWER / EDITOR / OWNER`（大小写敏感），非法值 400 而不是 500。
- `self` 由服务端算好，前端据此决定"移除自己"按钮是否可点。
- **三条业务规则**：
  - 增删改一律要 OWNER（加人属于"授权"而非"编辑内容"，EDITOR 不能做）
  - 任何变更后库内必须仍有 ≥1 个 OWNER，否则 409；因此"最后一个 OWNER 移除自己/把自己降级"会被拒绝，但两个 OWNER 之间互相退出是允许的
  - 已是成员再加 → 409（`uk_kbm_kb_user` 唯一索引兜底）；已禁用用户（status≠1）不能加 → 409
- 移除成员是**物理删除**（`kb_members` 没有 `deleted` 列）：成员关系不是审计对象，且唯一索引不带 `deleted`，只有物理删除才能让"移除后重新加回来"成立。
- 移除立即生效：该用户下一次 `GET /kbs` 就看不到这个库，检索范围（`selectAccessibleKbIds`）同步收窄。

---

## 3. 文档 /api/v1

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/v1/kbs/{kbId}/documents | JSON 元数据创建（登记，不传文件） |
| POST | /api/v1/kbs/{kbId}/documents/upload | 上传文件（multipart/form-data，字段名 `file`） |
| GET | /api/v1/kbs/{kbId}/documents | 文档列表（分页，支持 `status` / `keyword`） |
| GET | /api/v1/documents/{docId} | 详情（含状态机状态） |
| DELETE | /api/v1/documents/{docId} | 删除（先置 DELETING，异步清索引→chunk→原件） |
| GET | /api/v1/documents/{docId}/download-url | 预签名下载 URL（5 分钟有效；接口本身鉴权） |
| POST | /api/v1/documents/{docId}/retry | FAILED 文档重新入队 |
| POST | /api/v1/documents/{docId}/reindex | 单文档重建索引 |
| POST | /api/v1/kbs/{kbId}/reindex | 全库重建 |

```json
// GET /documents/{docId} 响应 data（DocumentView）
{ "id": 11, "kbId": 3, "name": "员工手册.pdf", "docType": "PDF",
  "status": "READY", "errorCode": null, "errorMessage": null,
  "fileSize": 2048102, "createdAt": "...", "updatedAt": "..." }
```
- 状态机：`UPLOADED → QUEUED → PROCESSING → INDEXING → READY`，异常 `FAILED`，删除 `DELETING → DELETED`；状态只由服务端推进。
- 上传四重校验：扩展名白名单（pdf/md/txt）→ 真实内容嗅探 → 大小（单文件 20MB，单库 500 篇）→ 重复（SHA-256 同库去重）。
- 重建响应（ReindexResult）：`{ "accepted": 12, "skipped": 0 }`——accepted 是受理的任务数。

---

## 4. 检索 /api/v1/retrieval

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/v1/retrieval/search | 混合检索（开发/评测用；问答链路内部也走它） |

```json
// 请求（RetrievalQuery）
{ "text": "年假有多少天", "mode": "HYBRID", "topK": 10 }
```
- `mode`：`KEYWORD`（纯 BM25）/ `VECTOR`（纯 kNN）/ `HYBRID`（RRF 融合），大小写不敏感，缺省 HYBRID。
- 检索范围**由登录态推导**（全部有权访问的 KB），不接受 kbIds 参数——结构上杜绝跨库越权。

```json
// 响应 data（SearchResultView）
{
  "mode": "HYBRID", "keywordCandidates": 10, "vectorCandidates": 10, "elapsedMs": 87,
  "hits": [
    { "chunkId": 501, "documentId": 11, "kbId": 3, "documentName": "员工手册.pdf",
      "chunkIndex": 4, "content": "……", "pageStart": 7, "pageEnd": 7, "score": 0.03125 }
  ]
}
```
- `score` 是 RRF 分数 `Σ 1/(60+rank)`；`pageStart/pageEnd` 是原文页码，用于引用定位。

---

## 5. 会话与问答 /api/v1

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/v1/conversations | 建会话（首轮提问后自动命名） |
| GET | /api/v1/conversations | 我的会话列表 |
| GET | /api/v1/conversations/{conversationId} | 会话详情含全部消息与引用 |
| DELETE | /api/v1/conversations/{conversationId} | 删除会话 |
| POST | /api/v1/conversations/{conversationId}/messages | **提问（RAG 主链路）** |

### POST /conversations/{conversationId}/messages

```json
// 请求（ChatRequest）
{ "question": "年假有多少天？", "mode": "HYBRID", "topK": 10 }
```
```json
// 响应 data（ChatReplyView）
{
  "conversationId": 5, "userMessageId": 21, "assistantMessageId": 22,
  "answer": {
    "id": 22, "role": "ASSISTANT",
    "content": "根据《员工手册》第 7 页，年假为 5 天起……[1]",
    "refused": false, "refusalReason": null, "refusalMessage": null,
    "retrievalMode": "HYBRID", "hitCount": 8, "contextCharCount": 5231,
    "model": "gpt-4o-mini", "promptTokens": 1893, "completionTokens": 214, "latencyMs": 6430,
    "createdAt": "...",
    "sources": [
      { "citationNo": 1, "chunkId": 501, "documentId": 11, "kbId": 3,
        "documentName": "员工手册.pdf", "chunkIndex": 4, "pageStart": 7, "pageEnd": 7,
        "quoteText": "员工自入职满一年起，每年享有带薪年假 5 天……" }
    ]
  }
}
```

关键语义：
- **拒答是 200**：召回不足或引用校验失败时 `refused=true` + `refusalReason`（`NO_CONTEXT` / `INVALID_CITATION`），不编造来源。
- **引用必须过服务端校验**：模型返回的 `[n]` 若不在本次召回集合内，该引用被丢弃；全部越界则整轮拒答。
- 上游模型故障是 `LLM_UNAVAILABLE(503)`，与拒答（200）严格分开——责任方不同。
- 限流：chat 规则（每用户容量 5、长期 6 次/分钟），超限 429。

---

## 6. 评测 /api/v1/evaluation（仅 ADMIN）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/v1/evaluation/runs | 发起一次评测（异步执行，202 Accepted 语义） |
| GET | /api/v1/evaluation/runs | 运行列表 |
| GET | /api/v1/evaluation/runs/{runId} | 运行详情含指标 |
| GET | /api/v1/evaluation/runs/{runId}/cases | 逐题结果 |
| GET | /api/v1/evaluation/dataset | 当前题集概要 |

```json
// POST /runs 请求（StartEvaluationRequest，字段均有配置默认值）
{ "kbId": 3, "viewerUserId": 7, "outsiderUserId": 9, "topK": 10, "mainCutoffK": 5, "mode": "HYBRID", "withGeneration": true }
```
- `viewerUserId` 必须是 KB 成员、`outsiderUserId` 必须不是——否则跑出来的越权指标是假的（第 10 周文档有专门说明）。
- 运行开始前校验 `dataset_hash`（题集文件字节摘要）与库中最近一次运行一致，不一致直接 422——**两次运行可比**是评测的前提。

```json
// GET /runs/{runId} 响应 data（EvaluationRunView，节选）
{ "id": 4, "kbId": 3, "mode": "HYBRID", "status": "SUCCEEDED", "topK": 10,
  "caseTotal": 60, "caseScorable": 60, "caseUnresolved": 0,
  "recallAtK": 0.82, "mrr": 0.74,
  "refusalAccuracy": 0.95, "citationPrecision": 0.91, "citationRecall": 0.88,
  "leakCount": 0, "promptLeakCount": 0,
  "cutoffs": [ { "k": 1, "recall": 0.55 }, { "k": 5, "recall": 0.82 } ],
  "startedAt": "...", "finishedAt": "..." }
```
> 上表中的指标数值仅为结构示例，**真实数字以你跑出的运行结果为准**——本仓库尚未执行过评测运行。

---

## 附：curl 冒烟序列

```bash
TOKEN=$(curl -s -X POST localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"passw0rd123"}' | python -c "import sys,json;print(json.load(sys.stdin)['data']['accessToken'])")

curl -s -X POST localhost:8080/api/v1/kbs -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"name":"演示库","description":"demo"}'

curl -s "localhost:8080/api/v1/retrieval/search" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"text":"年假","mode":"HYBRID"}'
```
