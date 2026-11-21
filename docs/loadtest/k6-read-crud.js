// k6 读场景压测：知识库列表 + 单条详情。
//
// 这两个接口是"缓存到底有没有用"的直接观测点：
//   GET /api/v1/kbs/{id}  走 Cache-Aside（第 11 周新增），命中时只有一次 Redis GET；
//   GET /api/v1/kbs       走 JOIN + 分页，不缓存，作为对照组。
// 两组的 P95 差异才是"缓存带来多少收益"的证据，单看详情接口的快慢没有意义
// （它本来就只是两条单行查询）。
//
// 运行前必须做的一件事：把 knowledgehub.rate-limit.enabled 设为 false。
// 限流开着时，超过容量的请求会拿到 429，测出来的是"限流阈值"而不是"系统容量"。
//
// 用法（Windows PowerShell 或 Git Bash 都一样）：
//   k6 run -e BASE_URL=http://192.168.60.130:8080 docs/loadtest/k6-read-crud.js
//
// 需要覆盖的变量：
//   BASE_URL  应用地址，默认 http://localhost:8080
//   USERNAME  压测账号，默认 loadtest（需提前注册）
//   PASSWORD  压测账号密码，默认 Passw0rd!
//   KB_ID     指定要读的知识库 id；不给则自动取该账号第一个知识库，没有就建一个

import http from 'k6/http';
import { check, fail } from 'k6';
import { Trend, Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const USERNAME = __ENV.USERNAME || 'loadtest';
const PASSWORD = __ENV.PASSWORD || 'Passw0rd!';

// 自定义指标：把"详情（有缓存）"与"列表（无缓存）"分开统计。
// 只用内建的 http_req_duration 会把两者混在一起，得到的平均值说明不了任何问题。
const detailDuration = new Trend('kb_detail_duration', true);
const listDuration = new Trend('kb_list_duration', true);
const businessFailure = new Rate('business_failure');

export const options = {
    scenarios: {
        read: {
            executor: 'ramping-vus',
            startVUs: 1,
            stages: [
                { duration: '30s', target: 20 },  // 爬坡
                { duration: '60s', target: 20 },  // 稳态：这一段的数据才是报告要用的
                { duration: '10s', target: 0 },   // 收尾，避免把 in-flight 请求算成失败
            ],
            gracefulRampDown: '10s',
        },
    },
    thresholds: {
        // 阈值不是"目标"，是"验收线"：超了 k6 退出码非 0，可以直接接进 CI
        http_req_failed: ['rate<0.01'],
        business_failure: ['rate<0.01'],
        kb_detail_duration: ['p(95)<100'],
        kb_list_duration: ['p(95)<300'],
    },
};

export function setup() {
    const token = login();
    const kbId = __ENV.KB_ID || pickOrCreateKb(token);
    return { token, kbId };
}

export default function (data) {
    const headers = { Authorization: `Bearer ${data.token}` };

    // 详情（有缓存）。每 4 次请求里 3 次打详情、1 次打列表，
    // 比例接近真实用户（点开某个知识库的次数远多于回到列表）。
    const detail = http.get(`${BASE_URL}/api/v1/kbs/${data.kbId}`, { headers, tags: { name: 'kb-detail' } });
    detailDuration.add(detail.timings.duration);
    const detailOk = check(detail, {
        'detail status 200': (r) => r.status === 200,
        'detail code SUCCESS': (r) => r.json('code') === 'SUCCESS',
    });
    businessFailure.add(!detailOk);

    if (__ITER % 4 === 3) {
        const list = http.get(`${BASE_URL}/api/v1/kbs?page=1&size=20`, { headers, tags: { name: 'kb-list' } });
        listDuration.add(list.timings.duration);
        const listOk = check(list, {
            'list status 200': (r) => r.status === 200,
            'list code SUCCESS': (r) => r.json('code') === 'SUCCESS',
        });
        businessFailure.add(!listOk);
    }
}

function login() {
    const response = http.post(
        `${BASE_URL}/api/v1/auth/login`,
        JSON.stringify({ username: USERNAME, password: PASSWORD }),
        { headers: { 'Content-Type': 'application/json' }, tags: { name: 'login' } });

    if (response.status !== 200) {
        // 登录失败时直接终止整个压测：继续跑只会得到一堆 401，
        // 而报告里看起来像"系统在高峰时全部失败"，结论会完全错。
        fail(`login failed: status=${response.status} body=${response.body}`);
    }
    return response.json('data.accessToken');
}

function pickOrCreateKb(token) {
    const headers = { Authorization: `Bearer ${token}` };
    const list = http.get(`${BASE_URL}/api/v1/kbs?page=1&size=1`, { headers });
    const total = list.json('data.total');
    if (total && total > 0) {
        return list.json('data.records.0.id');
    }
    const created = http.post(
        `${BASE_URL}/api/v1/kbs`,
        JSON.stringify({ name: `loadtest-${Date.now()}`, description: '压测用知识库' }),
        { headers: { ...headers, 'Content-Type': 'application/json' } });
    if (created.status !== 201) {
        fail(`failed to create kb: status=${created.status} body=${created.body}`);
    }
    return created.json('data.id');
}
