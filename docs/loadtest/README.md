# 压测：怎么跑、怎么读、报告要写什么

第 11 周的压测目标是回答三个问题，而不是"跑出一个好看的 QPS"：

1. **缓存带来了多少收益**——详情接口开/关缓存的 P95 差多少？
2. **限流在什么并发下开始生效**——阈值配得合理吗，会不会误伤正常用户？
3. **两类接口的容量差几个数量级**——读接口与问答接口的 P95、错误率分别是多少？

对应四轮，缺任何一轮结论都不成立。

---

## 1. 为什么用 k6

| 工具 | 优点 | 代价 | 本项目是否采用 |
|---|---|---|---|
| **k6** | 脚本即文档（一个 `.js` 文件进仓库）、原生输出 P95/P99、阈值不达标退出码非 0（可直接接 CI） | 需要装一个二进制 | **采用** |
| JMeter | 有 GUI，非程序员也能改 | 测试计划是 XML，diff 出来无法 review；GUI 本身占内存，会污染压测机 | 否 |
| wrk | 单机吞吐最高 | 只支持简单 GET/POST 固定 body，无法做"登录→建会话→提问"这种有状态的链路 | 否 |
| ab | 系统自带 | 单线程、同一 URL、不支持鉴权头组合，结论不可信 | 否 |

k6 不是"生产组件"，是验证工具，不违反技术栈锁定；它不会进 `pom.xml`，也不会进部署镜像。

### 安装（Windows）

```powershell
winget install k6 --source winget
# 或者：choco install k6
# 或者直接下载 zip：https://github.com/grafana/k6/releases
```

验证：`k6 version`

---

## 2. 前置准备（每次都要做，否则数据不可比）

1. **注册压测账号**（限流按用户分桶，不要用你自己的账号，会互相挤占额度）：

   ```bash
   curl -X POST http://192.168.60.130:8080/api/v1/auth/register \
     -H "Content-Type: application/json" \
     -d '{"username":"loadtest","email":"loadtest@example.com","password":"Passw0rd!","displayName":"压测账号"}'
   ```

2. **导入语料并等文档 READY**：问答压测必须有可召回的内容，否则每个请求都是"拒答"——
   P95 会非常漂亮，但那是因为根本没调模型。

3. **记录机器配置**（报告必填，否则数字没有意义）：CPU 型号与核数、内存、JDK 版本、
   MySQL/Redis/ES 的部署位置（同一台还是分开）、是否与 k6 同机。

4. **压测机不要与应用同机**：k6 自己也吃 CPU，同机会同时压低应用和压测端的数字。
   本项目的默认拓扑是"应用在 VM、k6 在宿主"，恰好是分开的。

5. **每轮之间重启应用**（或至少记录时间点）：`/actuator/metrics` 的 http.server.requests
   是自启动以来的累计值，不重启就会把上一轮的请求混进来。

---

## 3. 四轮跑法

改 `src/main/resources/application.yml` 里的开关，然后重启应用：

| 轮次 | `knowledgehub.cache.kb.enabled` | `knowledgehub.rate-limit.enabled` | 目的 |
|---|---|---|---|
| R1 基线 | false | false | 缓存收益的对照组 |
| R2 开缓存 | true | false | 与 R1 相减得缓存收益 |
| R3 开限流 | true | true | 验证 429 是否按预期出现、是否误伤 |
| R4 问答 | true | false | 问答接口的容量与延迟分布 |

```bash
# R1 / R2
k6 run -e BASE_URL=http://192.168.60.130:8080 docs/loadtest/k6-read-crud.js

# R3：同样的脚本再跑一次，观察 429 是否出现（本轮失败率高是预期的）
k6 run -e BASE_URL=http://192.168.60.130:8080 docs/loadtest/k6-read-crud.js

# R4：先把 chat 模型 key 配好，否则每个请求都会是 503
k6 run -e BASE_URL=http://192.168.60.130:8080 -e CONVERSATION_ID=12 docs/loadtest/k6-chat.js
```

---

## 4. 怎么拿"服务端耗时"

k6 报的 `http_req_duration` 是**端到端**：包含网络往返、可能的代理、以及 k6 自身的调度。
要拿到**服务端**耗时，读 Actuator（第 11 周已开启 percentiles，见 application.yml 的 `management.metrics`）：

```bash
TOKEN=<管理员账号的 access token>
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://192.168.60.130:8080/actuator/metrics/http.server.requests?tag=uri:/api/v1/kbs/{kbId}&tag=method:GET"
```

返回的 `measurements` 里有 `0.5` / `0.95` / `0.99` 三个分位数。

两者相减 = 网络与代理开销。判断标准：

- 差值 **< 5ms**（同内网）：说明瓶颈在应用内部，优化方向明确；
- 差值 **> 50ms**：先查网络/代理，此时优化代码是白费的。

> `/actuator/metrics` 从第 11 周起要求 `ROLE_ADMIN`。用普通账号会拿到 403。

---

## 5. 报告要写什么

见 `docs/loadtest/report-template.md`。硬性要求：

- 每个数字都要能对上"哪一轮、哪台机器、多少数据量"；
- **不允许出现估算值**。没跑就是没跑，写"未测"，不要写"大约 200ms"；
- P50/P95/P99 三个都要给。只给平均值是最没有信息量的做法：
  平均值 50ms 可能是"全部 50ms"，也可能是"95% 是 10ms、5% 是 800ms"，
  而后者意味着每 20 个用户就有 1 个在等将近 1 秒。
