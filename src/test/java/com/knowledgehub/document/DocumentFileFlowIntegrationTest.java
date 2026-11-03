package com.knowledgehub.document;

import com.jayway.jsonpath.JsonPath;
import com.knowledgehub.document.support.StorageTestSupport;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 上传 / 下载的端到端测试：真实过滤器链、真实 JWT、真实 Flyway 建出来的表、真实 MinIO。
 *
 * 第 8 周把存储从内存替身换成了 Testcontainers 起的 MinIO：
 *   原来那份 InMemoryObjectStorage 的 presignedGetUrl 返回假 URL、
 *   delete 不幂等、也不校验 key 规则——它验证不了"签名 URL 里到底带了什么参数"
 *   这件第 4 周的核心承诺。现在断言直接读真实对象与真实签名 URL。
 *
 * 为什么用 @Transactional：
 *   每个方法结束自动回滚，测试之间互不影响。但对象存储不参与事务，
 *   所以在 @BeforeEach 里手动清空（见 clearStorage）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(FixedEmbeddingConfig.class)
class DocumentFileFlowIntegrationTest extends IntegrationTestSupport {

    /** 一个结构上合法的极小 PDF：只要前 5 个字节是 %PDF- 就能过魔数校验。 */
    private static final byte[] MINIMAL_PDF =
            "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n"
                    .getBytes(StandardCharsets.US_ASCII);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StorageTestSupport objectStorage;

    @BeforeEach
    void clearStorage() {
        objectStorage.clear();
    }

    @Test
    void uploadPdfShouldCreateDocumentAndStoreObject() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        String body = upload(token, kbId, "需求说明.pdf", "application/pdf", MINIMAL_PDF)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.name").value("需求说明.pdf"))
                .andExpect(jsonPath("$.data.docType").value("pdf"))
                // 第 5 周起上传即入队，状态由服务端推进到 QUEUED（不再是 UPLOADED）
                .andExpect(jsonPath("$.data.status").value("QUEUED"))
                .andExpect(jsonPath("$.data.fileSize").value(MINIMAL_PDF.length))
                .andReturn().getResponse().getContentAsString();

        long docId = ((Number) JsonPath.read(body, "$.data.id")).longValue();

        // 库里必须真的写入了文件元数据 —— 这是本周 V4 迁移的核心验收点
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT file_key, file_size, content_type, sha256, status FROM documents WHERE id = ?",
                docId);
        String fileKey = (String) row.get("file_key");
        assertNotNull(fileKey);
        assertTrue(fileKey.startsWith("kb/" + kbId + "/"), "key 必须落在知识库前缀下: " + fileKey);
        assertTrue(fileKey.endsWith(".pdf"));
        assertEquals(MINIMAL_PDF.length, ((Number) row.get("file_size")).longValue());
        assertEquals("application/pdf", row.get("content_type"));
        assertEquals(64, ((String) row.get("sha256")).length());
        assertEquals("QUEUED", row.get("status"));

        // 对象存储里必须有完全一致的字节
        assertEquals(1, objectStorage.count());
        assertArrayEquals(MINIMAL_PDF, objectStorage.bytes(fileKey));
        assertEquals("application/pdf", objectStorage.contentType(fileKey));
    }

    @Test
    void downloadUrlShouldReturnPresignedLinkWithDisposition() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");
        long docId = uploadAndGetId(token, kbId, "需求说明.pdf", "application/pdf", MINIMAL_PDF);

        String body = mockMvc.perform(get("/api/v1/documents/" + docId + "/download-url")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.url").isNotEmpty())
                .andExpect(jsonPath("$.data.expiresAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        String url = JsonPath.read(body, "$.data.url");
        // 真实预签名 URL：指向 MinIO 容器，路径里带桶名与对象 key
        assertTrue(url.startsWith("http"), url);
        assertTrue(url.contains("/" + BUCKET + "/kb/" + kbId + "/"), url);

        // 下载文件名必须是用户看到的名字，而不是随机 key。
        // 断言来源是"用户真正拿到的那个 URL 里的参数"，而不是某个内存字段——
        // 后者在真实实现里根本不存在（签名时算完就丢了）。
        String disposition = objectStorage.dispositionOf(url);
        assertTrue(disposition.startsWith("attachment;"),
                "知识库文件一律下载而不是内联渲染: " + disposition);
        // 中文名按 RFC 5987 做 UTF-8 百分号编码：
        // 需=E9 9C 80、求=E6 B1 82、说=E8 AF B4、明=E6 98 8E
        assertTrue(disposition.contains(
                        "filename*=UTF-8''%E9%9C%80%E6%B1%82%E8%AF%B4%E6%98%8E.pdf"),
                "中文文件名必须正确编码: " + disposition);
        // 同时保留 ASCII 降级，老客户端至少能下载
        assertTrue(disposition.contains("filename=\"____.pdf\""), disposition);
    }

    @Test
    void duplicateContentInSameKbShouldReturnConflict() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");
        uploadAndGetId(token, kbId, "first.pdf", "application/pdf", MINIMAL_PDF);

        // 内容完全相同、名字不同：第二份必须被拒
        upload(token, kbId, "second.pdf", "application/pdf", MINIMAL_PDF)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        // 存储里只能有一份
        assertEquals(1, objectStorage.count());
    }

    @Test
    void sameContentInDifferentKbShouldBeAllowed() throws Exception {
        String token = registerAndLogin("alice");
        long kbId1 = createKb(token, "研发库");
        long kbId2 = createKb(token, "产品库");

        uploadAndGetId(token, kbId1, "spec.pdf", "application/pdf", MINIMAL_PDF);
        // 同一份文件进两个知识库是正常业务：唯一索引带 kb_id，不是全局唯一
        uploadAndGetId(token, kbId2, "spec.pdf", "application/pdf", MINIMAL_PDF);

        assertEquals(2, objectStorage.count());
    }

    @Test
    void duplicateNameShouldReturnConflict() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");
        uploadAndGetId(token, kbId, "需求.pdf", "application/pdf", MINIMAL_PDF);

        // 内容不同但同名：撞的是 (kb_id, name, deleted) 这条唯一索引
        byte[] otherPdf = ("%PDF-1.7\nother\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
        upload(token, kbId, "需求.pdf", "application/pdf", otherPdf)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    @Test
    void unsupportedExtensionShouldReturnUnsupportedMediaType() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        upload(token, kbId, "report.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00})
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        assertEquals(0, objectStorage.count());
    }

    @Test
    void pdfWithWrongMagicShouldReturnUnsupportedMediaType() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        // exe 改名为 pdf：只查扩展名的实现会放它进来，第 6 周解析时才炸
        upload(token, kbId, "invoice.pdf", "application/pdf",
                "MZ\u0000\u0000not really a pdf".getBytes(StandardCharsets.ISO_8859_1))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void oversizeFileShouldReturnPayloadTooLarge() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        // 测试配置把上限压到 2MB，这里造 3MB 纯文本
        byte[] big = new byte[3 * 1024 * 1024];
        java.util.Arrays.fill(big, (byte) 'a');

        upload(token, kbId, "big.txt", "text/plain", big)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        assertEquals(0, objectStorage.count());
    }

    @Test
    void metadataOnlyDocumentShouldReturnConflictOnDownload() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        // 走第 3 周的 JSON 接口：只有元数据，没有文件
        String body = mockMvc.perform(post("/api/v1/kbs/" + kbId + "/documents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"只有元数据\",\"docType\":\"pdf\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long docId = ((Number) JsonPath.read(body, "$.data.id")).longValue();

        mockMvc.perform(get("/api/v1/documents/" + docId + "/download-url")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    @Test
    void otherUserCannotDownloadDocument() throws Exception {
        String aliceToken = registerAndLogin("alice");
        long kbId = createKb(aliceToken, "alice的库");
        long docId = uploadAndGetId(aliceToken, kbId, "secret.pdf", "application/pdf", MINIMAL_PDF);

        String bobToken = registerAndLogin("bob");

        // 越权一律 404：403 会泄露"这个文档确实存在"
        mockMvc.perform(get("/api/v1/documents/" + docId + "/download-url")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void deletedDocumentShouldNotBeDownloadable() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");
        long docId = uploadAndGetId(token, kbId, "temp.pdf", "application/pdf", MINIMAL_PDF);

        mockMvc.perform(delete("/api/v1/documents/" + docId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        // 软删除后 selectById 查不到（@TableLogic），所以是 404 而不是 200
        mockMvc.perform(get("/api/v1/documents/" + docId + "/download-url")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void missingFilePartShouldReturnBadRequest() throws Exception {
        String token = registerAndLogin("alice");
        long kbId = createKb(token, "产品文档");

        // 表单字段名不叫 file：属于调用方拼错请求，应该是 400 而不是 500
        mockMvc.perform(multipart("/api/v1/kbs/" + kbId + "/documents/upload")
                        .file(new MockMultipartFile("wrongName", "a.pdf", "application/pdf", MINIMAL_PDF))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    // ------------------------------------------------------------------
    // 测试辅助
    // ------------------------------------------------------------------

    private org.springframework.test.web.servlet.ResultActions upload(
            String token, long kbId, String filename, String contentType, byte[] content) throws Exception {
        return mockMvc.perform(multipart("/api/v1/kbs/" + kbId + "/documents/upload")
                .file(new MockMultipartFile("file", filename, contentType, content))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private long uploadAndGetId(
            String token, long kbId, String filename, String contentType, byte[] content) throws Exception {
        String body = upload(token, kbId, filename, contentType, content)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.id")).longValue();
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

    /**
     * 注册 + 登录拿 JWT。
     *
     * 不用 @WithMockUser：Controller 注入的是自定义 record UserPrincipal，
     * 与 UserDetails 类型不匹配会注入 null。只有真的走一遍登录，
     * 才验证了"过滤器链把 claims 还原成 principal"这条链路。
     */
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
