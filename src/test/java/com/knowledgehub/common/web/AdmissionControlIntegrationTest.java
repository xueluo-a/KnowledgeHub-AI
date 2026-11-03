package com.knowledgehub.common.web;

import com.jayway.jsonpath.JsonPath;
import com.knowledgehub.document.task.support.TestTaskConfig;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 准入控制的端到端测试：真实过滤器链、真实 JWT、真实 Redis。
 *
 * 为什么这两个功能必须端到端测，而不是只测各自的组件：
 *   1) 过滤器顺序错了（比如幂等跑在安全链之前）时，两个组件各自都正常，
 *      但组合起来拿不到 userId，表现是"幂等悄悄不生效"——单测发现不了；
 *   2) 请求体被过滤器读走之后，控制器还能不能正常反序列化，
 *      只有真的走一遍 DispatcherServlet 才知道（这正是 CachedBodyRequestWrapper 的用途）。
 *
 * 为什么要显式打开开关：
 *   测试配置里这两个功能默认关闭（理由见 src/test/resources/application.yml 的注释），
 *   所以本类的第一个断言都是"功能确实生效了"，防止开关没打上却全绿。
 */
@SpringBootTest(properties = {
        "knowledgehub.idempotency.enabled=true",
        "knowledgehub.rate-limit.enabled=true"
})
@AutoConfigureMockMvc
@Transactional
@Import({TestTaskConfig.class, FixedEmbeddingConfig.class})
class AdmissionControlIntegrationTest extends IntegrationTestSupport {

    /** 上传接口在 application.yml 的幂等路径清单里，所以这里可以用真实配置而不是覆盖它。 */
    private static final String DOCUMENTS_PATH = "/api/v1/kbs/%d/documents";

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    void clearRedis() {
        // 限流与幂等状态都在 Redis 里，而 @Transactional 只回滚数据库。
        // 不清的话上一个用例用掉的令牌会带到下一个，出现"跑单个绿、跑全类红"。
        Set<String> keys = redisTemplate.keys("kh:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    @Test
    @DisplayName("同一个 Idempotency-Key 提交两次：第二次 409，库里只有一条记录")
    void duplicateWithSameKeyIsRejected() throws Exception {
        String token = registerAndLogin("idem-alice");
        long kbId = createKb(token, "制度库");
        String body = "{\"name\":\"考勤办法.pdf\",\"docType\":\"pdf\"}";

        createDocument(token, kbId, body, "req-2026-0001")
                .andExpect(status().isCreated());

        createDocument(token, kbId, body, "req-2026-0001")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"))
                // Retry-After 必须给：客户端据此才知道"等多久之后可以换新 key 重试"
                .andExpect(header().exists("Retry-After"));

        assertThat(documentCount(kbId))
                .as("幂等的意义就是副作用只发生一次")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("换一个 key 提交同样内容：允许，两条记录（这是两个不同的逻辑操作）")
    void differentKeyIsAccepted() throws Exception {
        String token = registerAndLogin("idem-bob");
        long kbId = createKb(token, "制度库");
        String body = "{\"name\":\"考勤办法.pdf\",\"docType\":\"pdf\"}";

        createDocument(token, kbId, body, "req-2026-0002").andExpect(status().isCreated());
        createDocument(token, kbId, body, "req-2026-0003").andExpect(status().isCreated());

        assertThat(documentCount(kbId)).isEqualTo(2);
    }

    @Test
    @DisplayName("不带头时按 5 秒窗口去重：双击（同样的 body）第二次 409")
    void autoWindowBlocksDoubleClick() throws Exception {
        String token = registerAndLogin("idem-carol");
        long kbId = createKb(token, "制度库");
        String body = "{\"name\":\"报销规范.pdf\",\"docType\":\"pdf\"}";

        // 不带 Idempotency-Key，服务端自己算 key
        mockMvc.perform(post(DOCUMENTS_PATH.formatted(kbId))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        mockMvc.perform(post(DOCUMENTS_PATH.formatted(kbId))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        assertThat(documentCount(kbId)).isEqualTo(1);
    }

    @Test
    @DisplayName("登录连续失败：第 11 次被限流（容量 10、补充 0.2/秒）")
    void loginIsRateLimited() throws Exception {
        String wrongLogin = """
                {"username":"nobody","password":"WrongPassw0rd!"}
                """;

        int rejectedAt = -1;
        for (int attempt = 1; attempt <= 12; attempt++) {
            MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(wrongLogin))
                    .andReturn();

            int status = result.getResponse().getStatus();
            if (status == 429) {
                rejectedAt = attempt;
                // 429 必须带这两样东西，否则客户端只能"盲猜"何时重试
                assertThat(result.getResponse().getHeader("Retry-After")).isNotNull();
                assertThat(result.getResponse().getHeader("X-RateLimit-Rule")).isEqualTo("auth");
                break;
            }
            // 前 10 次应当是"密码错误"（401），而不是别的错误——
            // 这条断言守的是"限流没有提前误伤正常请求"
            assertThat(status).as("第 %d 次应当是认证失败", attempt).isEqualTo(401);
        }

        // 容量 10 + 补充 0.2/秒：整个循环在毫秒级完成，补充量可忽略，
        // 所以拒绝点必然是第 11 次。写成精确值而不是区间，
        // 是为了让"容量被改小/改大"这类配置漂移也能被测出来。
        assertThat(rejectedAt).as("第 11 次必须被限流").isEqualTo(11);
    }

    @Test
    @DisplayName("放行时也带限流头：客户端可以据此自适应降速")
    void allowedResponseCarriesRateLimitHeaders() throws Exception {
        String token = registerAndLogin("idem-dave");
        long kbId = createKb(token, "制度库");

        mockMvc.perform(post(DOCUMENTS_PATH.formatted(kbId))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"采购制度.pdf\",\"docType\":\"pdf\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-RateLimit-Rule", "heavy"))
                .andExpect(header().exists("X-RateLimit-Limit"))
                .andExpect(header().exists("X-RateLimit-Remaining"));
    }

    private org.springframework.test.web.servlet.ResultActions createDocument(
            String token, long kbId, String body, String idempotencyKey) throws Exception {
        return mockMvc.perform(post(DOCUMENTS_PATH.formatted(kbId))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(IDEMPOTENCY_HEADER, idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private int documentCount(long kbId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM documents WHERE kb_id = ? AND deleted = 0",
                Integer.class, kbId);
        return count == null ? 0 : count;
    }

    private long createKb(String token, String name) throws Exception {
        String body = mockMvc.perform(post("/api/v1/kbs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.id")).longValue();
    }

    private String registerAndLogin(String username) throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@example.com","password":"Passw0rd!","displayName":"%s"}
                                """.formatted(username, username, username)))
                .andExpect(status().isCreated());

        String response = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"Passw0rd!"}
                                """.formatted(username)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        return JsonPath.read(response, "$.data.accessToken");
    }
}
