package com.knowledgehub.document.task;

import com.jayway.jsonpath.JsonPath;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.processor.DocumentTaskProcessor;
import com.knowledgehub.document.task.processor.MessageDisposition;
import com.knowledgehub.document.task.support.InMemoryTaskMessagePublisher;
import com.knowledgehub.document.task.support.TestTaskConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第 5 周端到端：上传 → 入队（document + task 同事务、状态推进 QUEUED、发布消息）
 * → 消费（processor 领取 → 推进 PROCESSING → 任务 SUCCEEDED）。
 *
 * RabbitMQ 被内存发布器替换（"发布失败"这类分支只有可控替身能稳定制造），
 * 消费这步由测试直接调 DocumentTaskProcessor 模拟；数据库与 MinIO 都是真实容器。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import({TestTaskConfig.class, FixedEmbeddingConfig.class})
class DocumentTaskFlowIntegrationTest extends IntegrationTestSupport {

    private static final byte[] MINIMAL_PDF =
            "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n"
                    .getBytes(StandardCharsets.US_ASCII);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InMemoryTaskMessagePublisher publisher;

    @Autowired
    private DocumentTaskProcessor processor;

    @Test
    void uploadEnqueuesTaskAndPublishesMessage() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        String body = mockMvc.perform(multipart("/api/v1/kbs/" + kbId + "/documents/upload")
                        .file(new MockMultipartFile("file", "需求.pdf", "application/pdf", MINIMAL_PDF))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                // 第 5 周上传后不再是 UPLOADED：入队动作已把文档推进到 QUEUED
                .andExpect(jsonPath("$.data.status").value("QUEUED"))
                .andReturn().getResponse().getContentAsString();

        long docId = ((Number) JsonPath.read(body, "$.data.id")).longValue();

        // 任务已写入：PENDING、document_id 正确
        long taskId = jdbcTemplate.queryForObject(
                "SELECT id FROM document_tasks WHERE document_id = ?", Long.class, docId);
        assertEquals("PENDING", taskStatus(taskId));

        // 发布器收到一条消息，且与任务对应
        assertEquals(1, publisher.size());
        TaskMessage message = publisher.published().get(0);
        assertEquals(taskId, message.taskId());
        assertEquals(docId, message.documentId());

        // 模拟消费：领取 → 推进 PROCESSING → 占位处理器成功 → 任务 SUCCEEDED
        MessageDisposition result = processor.process(message);
        assertSame(MessageDisposition.ACK, result);
        assertEquals("SUCCEEDED", taskStatus(taskId));
        assertEquals("PROCESSING", documentStatus(docId));
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private String taskStatus(long taskId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM document_tasks WHERE id = ?", String.class, taskId);
    }

    private String documentStatus(long docId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM documents WHERE id = ?", String.class, docId);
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
