// k6 问答场景压测：POST /api/v1/conversations/{id}/messages。
//
// 这条链路与读接口完全不同，压测参数也必须不同：
//   一次请求 = 1 次向量化（Embedding 调用）+ 1 次 ES 检索 + 1 次模型调用（多数时候是秒级），
//   单请求耗时的量级是"百毫秒~几十秒"，而读接口是"毫秒"。
//   用读接口的并发数来压它，结果只会是"大量请求排队、P99 突破百秒"，
//   而那不代表系统有问题，只代表一次问答本来就这么慢。
//
// 所以本脚本：
//   1) 并发只有 3~5，靠"每秒发起数"而不是"并发数"来加压（constant-arrival-rate）；
//   2) 阈值按秒级设定（P95 < 8s），并单独统计"拒答率"——
//      拒答是正常业务输出（召回不足），不能算失败，但它会掩盖"模型根本没被调用"这件事；
//   3) 默认关闭：需要你先在 application.yml 里把 chat 模型 key 配好，
//      否则每个请求都会拿到 503。
//
// 用法：
//   k6 run -e BASE_URL=http://192.168.60.130:8080 -e CONVERSATION_ID=12 docs/loadtest/k6-chat.js
//
// 需要覆盖的变量：
//   BASE_URL         应用地址
//   USERNAME/PASSWORD 压测账号（需提前注册）
//   KB_ID            问答使用的知识库（不给则自动取第一个）
//   CONVERSATION_ID  已有会话 id；不给则 setup 里新建一个

import http from 'k6/http';
import { check, fail } from 'k6';
import { Trend, Rate, Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const USERNAME = __ENV.USERNAME || 'loadtest';
const PASSWORD = __ENV.PASSWORD || 'Passw0rd!';

const chatDuration = new Trend('chat_duration', true);
const refusalRate = new Rate('chat_refusal');
const upstreamFailure = new Counter('chat_upstream_failure');

export const options = {
    scenarios: {
        chat: {
            // constant-arrival-rate 而不是 ramping-vus：问答是"每个用户思考很久才问一句"的场景，
            // 用 VU 数表达压力会失真（3 个 VU 串联等待 = 每秒 0.3 个请求）。
            // 直接声明"每秒发起 N 个请求"，更贴近真实流量，也更容易横向对比。
            executor: 'constant-arrival-rate',
            rate: 2,
            timeUnit: '1s',
            duration: '90s',
            preAllocatedVUs: 5,
            maxVUs: 10,
        },
    },
    thresholds: {
        // 问答的上游模型是外部依赖，P95 设 8 秒是"正常但慢"的边界；
        // 超过它通常说明模型网关在排队，而不是我们的代码有问题
        chat_duration: ['p(95)<8000'],
        // 5xx 才算失败；拒答（200 + refused=true）是正常业务
        http_req_failed: ['rate<0.02'],
    },
};

export function setup() {
    const token = login();
    const headers = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };
    const conversationId = __ENV.CONVERSATION_ID || createConversation(headers);
    return { token, conversationId };
}

export default function (data) {
    const headers = {
        Authorization: `Bearer ${data.token}`,
        'Content-Type': 'application/json',
    };

    const response = http.post(
        `${BASE_URL}/api/v1/conversations/${data.conversationId}/messages`,
        JSON.stringify({ question: '员工每年有几天带薪年假？', mode: 'HYBRID' }),
        { headers, tags: { name: 'chat' }, timeout: '30s' });

    if (response.status === 200) {
        chatDuration.add(response.timings.duration);
        check(response, { 'chat code SUCCESS': (r) => r.json('code') === 'SUCCESS' });
        // 拒答单独统计：它会让"模型调用次数"归零，从而把 P95 压得很好看，
        // 报告里必须能看见这个比例，否则"很快"其实是"根本没调模型"
        const refused = response.json('data.refused');
        refusalRate.add(refused === true);
    } else if (response.status === 503) {
        // 模型不可用：单独计数，避免它被 http_req_failed 稀释后看不出根因
        upstreamFailure.add(1);
    }
}

function login() {
    const response = http.post(
        `${BASE_URL}/api/v1/auth/login`,
        JSON.stringify({ username: USERNAME, password: PASSWORD }),
        { headers: { 'Content-Type': 'application/json' }, tags: { name: 'login' } });
    if (response.status !== 200) {
        fail(`login failed: status=${response.status} body=${response.body}`);
    }
    return response.json('data.accessToken');
}

function createConversation(headers) {
    const response = http.post(
        `${BASE_URL}/api/v1/conversations`,
        JSON.stringify({ title: 'loadtest' }),
        { headers });
    if (response.status !== 201) {
        fail(`failed to create conversation: status=${response.status} body=${response.body}`);
    }
    return response.json('data.id');
}
