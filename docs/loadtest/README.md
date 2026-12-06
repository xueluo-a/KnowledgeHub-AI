# 性能压测指南（k6）

本目录提供用于评估系统缓存收益、令牌桶限流效果及 RAG 问答链路延迟分布的 k6 脚本。核心观测目标如下：

1. **缓存收益对比**：详情接口开启 / 关闭 Cache-Aside 后的 P95 延迟差异；
2. **限流防护验证**：令牌桶限流在突发与稳态流量下的 `429 RATE_LIMIT_EXCEEDED` 触发行为；
3. **读写链路容量差异**：读接口（毫秒级）与 RAG 问答链路（秒级，含 Embedding + ES + LLM）的耗时与错误率分布。

---

## 1. 为什么选用 k6

| 工具 | 优点 | 取舍说明 |
|---|---|---|
| **k6** | JS 脚本可版本控制与 Code Review、原生输出 P95/P99 分位数、阈值不达标返回非 0 退出码 | **采用**：轻量且适合有状态多步链路（登录 → 建会话 → 提问） |
| JMeter | 提供 GUI 界面 | XML 计划难以 Diff，GUI 本身额外占用客户端内存 |
| wrk / ab | 轻量高并发 | 仅适合简单无状态单 URL 压测，无法表达有状态会话链路 |

### 安装 k6（Windows）

```powershell
winget install k6 --source winget
# 或：choco install k6
# 或从 https://github.com/grafana/k6/releases 下载预编译二进制
```

验证安装：`k6 version`

---

## 2. 前置准备

1. **创建专用压测账号**（由于限流按用户维度分桶，建议与日常测试账号隔离）：

   ```bash
   curl -X POST http://localhost:8080/api/v1/auth/register \
     -H "Content-Type: application/json" \
     -d '{"username":"loadtest","email":"loadtest@example.com","password":"Passw0rd!","displayName":"压测账号"}'
   ```

2. **导入测试文档并等待状态变为 `READY`**：问答压测需要可检索的有效分片，否则请求将全部进入正常拒答（`refused=true`），无法覆盖真实模型调用延迟。
3. **压测端与服务端隔离建议**：若硬件条件允许，建议将 k6 与被测服务运行在不同主机或受控容器中，避免客户端 CPU 抢占影响测试读数。
4. **每轮切换开关后重启应用**：`/actuator/metrics` 中的 `http.server.requests` 为进程启动以来的累计统计值，重启可保证各轮数据相互独立。

---

## 3. 四轮压测方案

通过调整 `src/main/resources/application.yml` 中的开关区分对照实验：

| 轮次 | `knowledgehub.cache.kb.enabled` | `knowledgehub.rate-limit.enabled` | 验证目的 |
|---|---|---|---|
| R1 基线 | `false` | `false` | 无缓存对照组 |
| R2 开缓存 | `true` | `false` | 与 R1 对比测算 Cache-Aside 收益 |
| R3 开限流 | `true` | `true` | 验证限流阈值与 `429` 返回行为 |
| R4 问答 | `true` | `false` | 验证 RAG 问答链路延迟分布与上游异常隔离 |

```bash
# R1 / R2：读写对比
k6 run -e BASE_URL=http://localhost:8080 docs/loadtest/k6-read-crud.js

# R3：限流触发验证（预期出现 429）
k6 run -e BASE_URL=http://localhost:8080 docs/loadtest/k6-read-crud.js

# R4：RAG 问答链路（需提前配置有效 OPENAI_API_KEY）
k6 run -e BASE_URL=http://localhost:8080 -e CONVERSATION_ID=12 docs/loadtest/k6-chat.js
```

---

## 4. 对比客户端耗时与服务端耗时

k6 统计的 `http_req_duration` 为端到端耗时（含网络与调度）。服务端应用自身耗时可通过 Spring Boot Actuator 获取（已启用 P50 / P95 / P99 分位数与直方图）：

```bash
TOKEN=<管理员账号的 accessToken>
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8080/actuator/metrics/http.server.requests?tag=uri:/api/v1/kbs/{kbId}&tag=method:GET"
```

> 注意：`/actuator/metrics` 端点要求具备 `ADMIN` 角色权限，普通账号访问会返回 `403`。

对比 `http_req_duration` 与服务端 `http.server.requests` 分位数差值：
- 差值 `< 5ms`：开销主要集中在应用及下游存储内部；
- 差值 `> 50ms`：应优先排查客户端与服务端之间的网络、代理或连接池排队开销。

---

## 5. 压测结果记录原则

- **绑定环境基线**：同时记录 CPU 核数、内存、JDK 版本、中间件部署方式及各轮数据规模；
- **区分分位数与均值**：同时关注 `P50`、`P95`、`P99` 与错误率，避免用均值掩盖长尾毛刺；
- **实事求是记录**：仅填写实际观测到的输出指标，未执行的轮次明确标注为未测。
