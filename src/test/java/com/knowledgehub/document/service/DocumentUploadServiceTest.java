package com.knowledgehub.document.service;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.dto.DocumentView;
import com.knowledgehub.document.dto.DownloadUrlView;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.service.impl.DocumentServiceImpl;
import com.knowledgehub.document.storage.ObjectKeyGenerator;
import com.knowledgehub.document.storage.ObjectStorage;
import com.knowledgehub.document.storage.StorageException;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.mq.TaskMessagePublisher;
import com.knowledgehub.document.task.service.DocumentTaskService;
import com.knowledgehub.document.upload.UploadProperties;
import com.knowledgehub.document.upload.UploadValidator;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 上传编排的单元测试。
 *
 * 为什么这些用例不写成 @SpringBootTest：
 *   它们要验证的是"分支与补偿"，与数据库、Servlet 容器都无关。
 *   更关键的是 **"存储写成功但入库失败要补偿删除"这条路径在真实环境里几乎造不出来**
 *   （需要精确控制两个外部系统同时失败），只有替身才能稳定覆盖。
 *
 * 第 8 周的改动：原来的 InMemoryObjectStorage 已删除（它是一份与生产无关的存储实现，
 * 放在测试源码里也一样是"第二套行为"——它的 delete 不支持幂等、
 * presignedGetUrl 返回假 URL，与 MinioObjectStorage 的契约并不一致）。
 * 现在直接 mock ObjectStorage 接口，用 doAnswer 在 put 的瞬间把字节读进内存：
 *
 *   为什么必须在 put 的调用栈里读文件：
 *     DocumentService.upload 把文件落到临时文件后立刻 put，随后马上删临时文件。
 *     如果在断言阶段再去读 path，文件已经不存在了。
 *   为什么不把这段逻辑写成一个新的 Fake 类：
 *     那又回到了"多一套实现要维护"。doAnswer 只在这个测试文件里有意义，
 *     写在这它不会诱使任何人拿到别处复用。
 */
@ExtendWith(MockitoExtension.class)
class DocumentUploadServiceTest {

    private static final long USER_ID = 1L;

    private static final long KB_ID = 42L;

    /** "abc" 的 SHA-256，NIST 标准向量，用来做精确断言。 */
    private static final String ABC_SHA256 =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Mock
    private DocumentMapper documentMapper;

    @Mock
    private DocumentStateService documentStateService;

    @Mock
    private KbAccessGuard kbAccessGuard;

    @Mock
    private DocumentTaskService documentTaskService;

    @Mock
    private TaskMessagePublisher taskMessagePublisher;

    @Mock
    private ObjectStorage objectStorage;

    /** put 写入的对象内容（key → bytes）。用 doAnswer 在调用的那一瞬间抓取。 */
    private final Map<String, byte[]> storedObjects = new HashMap<>();

    private final List<String> deletedKeys = new ArrayList<>();

    private DocumentServiceImpl documentService;

    @BeforeEach
    void setUp() throws Exception {
        UploadProperties properties = new UploadProperties();
        properties.setMaxFileSize(DataSize.ofKilobytes(4));
        properties.setMaxDocumentsPerKb(2);

        // lenient：不是每个用例都会走到这些方法（比如"空文件被拒"根本不会 put），
        // Mockito 的严格模式会把未使用的桩当成错误。这里显式声明"允许不使用"。
        lenient().doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            Path staged = invocation.getArgument(1);
            try {
                storedObjects.put(key, Files.readAllBytes(staged));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return null;
        }).when(objectStorage).put(anyString(), any(Path.class), anyLong(), anyString());

        lenient().doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            deletedKeys.add(key);
            storedObjects.remove(key);
            return null;
        }).when(objectStorage).delete(anyString());

        lenient().when(objectStorage.presignedGetUrl(anyString(), any(Duration.class), anyString()))
                .thenAnswer(invocation -> "https://minio.test/bucket/" + invocation.getArgument(0)
                        + "?signature=stub");
        lenient().when(objectStorage.defaultPresignTtl()).thenReturn(Duration.ofMinutes(5));

        documentService = new DocumentServiceImpl(
                documentMapper,
                documentStateService,
                kbAccessGuard,
                new UploadValidator(properties),
                properties,
                objectStorage,
                new ObjectKeyGenerator(),
                documentTaskService,
                taskMessagePublisher);
    }

    @Test
    void uploadShouldStoreObjectAndEnqueueTask() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        when(documentMapper.selectCount(any())).thenReturn(0L);
        when(documentMapper.selectOne(any())).thenReturn(null);
        // 入队成功：回填文档 id，并把状态推进到 QUEUED（模拟 enqueueNewDocument 的真实行为）
        when(documentTaskService.enqueueNewDocument(any(Document.class))).thenAnswer(invocation -> {
            Document toInsert = invocation.getArgument(0);
            toInsert.setId(99L);
            toInsert.setDocVersion(1);
            toInsert.setStatus("QUEUED");
            return new TaskMessage(1L, 99L, "key-1");
        });

        MockMultipartFile file = new MockMultipartFile(
                "file", "说明.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8));

        DocumentView view = documentService.upload(USER_ID, KB_ID, file);

        assertEquals(99L, view.id().longValue());
        assertEquals("说明.txt", view.name());
        assertEquals("txt", view.docType());
        assertEquals(3L, view.fileSize().longValue());
        // 第 5 周上传即入队，返回的状态是 QUEUED 而不是 UPLOADED
        assertEquals("QUEUED", view.status());

        ArgumentCaptor<Document> captor = ArgumentCaptor.forClass(Document.class);
        verify(documentTaskService).enqueueNewDocument(captor.capture());
        Document passed = captor.getValue();

        assertEquals(ABC_SHA256, passed.getSha256());
        assertEquals("text/plain", passed.getContentType());
        assertEquals(1, passed.getDocVersion());
        assertNotNull(passed.getFileKey());
        assertTrue(passed.getFileKey().startsWith("kb/42/"),
                "key 必须落在知识库前缀下: " + passed.getFileKey());

        // 发布器收到一条与入队结果一致的消息
        verify(taskMessagePublisher).publish(any(TaskMessage.class));

        assertTrue(storedObjects.containsKey(passed.getFileKey()), "对象必须已写入存储");
        assertEquals(3, storedObjects.get(passed.getFileKey()).length);
    }

    @Test
    void uploadShouldRejectDuplicateContentBeforeWritingObject() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        when(documentMapper.selectCount(any())).thenReturn(0L);
        Document existing = new Document();
        existing.setId(7L);
        when(documentMapper.selectOne(any())).thenReturn(existing);

        MockMultipartFile file = new MockMultipartFile(
                "file", "另一个名字.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8));

        BusinessException e = assertThrows(BusinessException.class,
                () -> documentService.upload(USER_ID, KB_ID, file));

        assertEquals(ErrorCode.CONFLICT, e.getErrorCode());
        // 关键断言：查重在写对象存储之前，所以存储里一个字节都不该有
        assertEquals(0, storedObjects.size(), "重复内容不应写入对象存储");
        verify(documentTaskService, never()).enqueueNewDocument(any(Document.class));
    }

    @Test
    void uploadShouldRejectDuplicateName() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        // 第一次 selectCount 是配额（0），第二次是同名判断（1）
        when(documentMapper.selectCount(any())).thenReturn(0L, 1L);
        when(documentMapper.selectOne(any())).thenReturn(null);

        MockMultipartFile file = new MockMultipartFile(
                "file", "同名.txt", "text/plain", "xyz".getBytes(StandardCharsets.UTF_8));

        assertEquals(ErrorCode.CONFLICT,
                assertThrows(BusinessException.class,
                        () -> documentService.upload(USER_ID, KB_ID, file)).getErrorCode());
        assertEquals(0, storedObjects.size());
        verify(documentTaskService, never()).enqueueNewDocument(any(Document.class));
    }

    @Test
    void uploadShouldRejectWhenQuotaExceeded() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        when(documentMapper.selectCount(any())).thenReturn(2L);

        MockMultipartFile file = new MockMultipartFile(
                "file", "a.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8));

        assertEquals(ErrorCode.CONFLICT,
                assertThrows(BusinessException.class,
                        () -> documentService.upload(USER_ID, KB_ID, file)).getErrorCode());
        // 配额在算摘要之前，省掉一次无意义的全文读取
        verify(documentMapper, never()).selectOne(any());
    }

    @Test
    void uploadShouldCompensateObjectWhenEnqueueHitsUniqueIndex() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        when(documentMapper.selectCount(any())).thenReturn(0L);
        when(documentMapper.selectOne(any())).thenReturn(null);
        // 模拟并发：两个请求都通过了查重，最后一个在唯一索引上失败（入队事务回滚）
        when(documentTaskService.enqueueNewDocument(any(Document.class)))
                .thenThrow(new DuplicateKeyException("uk_doc_kb_name_deleted"));

        MockMultipartFile file = new MockMultipartFile(
                "file", "race.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8));

        assertEquals(ErrorCode.CONFLICT,
                assertThrows(BusinessException.class,
                        () -> documentService.upload(USER_ID, KB_ID, file)).getErrorCode());

        // 这条是本测试的核心：入库失败必须把已经写进去的对象删掉，否则就是永久孤儿
        assertEquals(0, storedObjects.size(), "入库失败必须补偿删除对象");
        assertEquals(1, deletedKeys.size());
    }

    @Test
    void uploadShouldNotEnqueueWhenStorageFails() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        when(documentMapper.selectCount(any())).thenReturn(0L);
        when(documentMapper.selectOne(any())).thenReturn(null);
        doThrow(new StorageException("minio down"))
                .when(objectStorage).put(anyString(), any(Path.class), anyLong(), anyString());

        MockMultipartFile file = new MockMultipartFile(
                "file", "a.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8));

        // StorageException 不是 BusinessException：存储故障走兜底处理器回 500，
        // 而不是伪装成 4xx 让客户端以为是自己传错了
        assertThrows(StorageException.class,
                () -> documentService.upload(USER_ID, KB_ID, file));
        verify(documentTaskService, never()).enqueueNewDocument(any(Document.class));
    }

    @Test
    void uploadShouldNotDeleteObjectWhenPublishFails() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);
        when(documentMapper.selectCount(any())).thenReturn(0L);
        when(documentMapper.selectOne(any())).thenReturn(null);
        when(documentTaskService.enqueueNewDocument(any(Document.class))).thenAnswer(invocation -> {
            Document d = invocation.getArgument(0);
            d.setId(99L);
            d.setStatus("QUEUED");
            return new TaskMessage(1L, 99L, "key-1");
        });
        // 发布失败：任务已落库，扫描器会兜底，这里绝不能触发对象补偿删除
        doThrow(new RuntimeException("broker down"))
                .when(taskMessagePublisher).publish(any(TaskMessage.class));

        MockMultipartFile file = new MockMultipartFile(
                "file", "a.txt", "text/plain", "abc".getBytes(StandardCharsets.UTF_8));

        // 发布失败被 publishSafely 吞掉，上传仍应成功返回，且对象不被误删
        DocumentView view = documentService.upload(USER_ID, KB_ID, file);
        assertEquals(99L, view.id().longValue());
        assertEquals(1, storedObjects.size(), "发布失败不应删除对象");
        assertTrue(deletedKeys.isEmpty(), "发布失败不应触发补偿删除");
    }

    @Test
    void uploadShouldRejectEmptyFile() {
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.EDITOR)).thenReturn(KbRole.OWNER);

        MockMultipartFile empty = new MockMultipartFile("file", "a.txt", "text/plain", new byte[0]);

        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class,
                        () -> documentService.upload(USER_ID, KB_ID, empty)).getErrorCode());
        verify(documentTaskService, never()).enqueueNewDocument(any(Document.class));
    }

    @Test
    void downloadUrlShouldPresignWithDispositionContainingFilename() {
        Document document = new Document();
        document.setId(5L);
        document.setKbId(KB_ID);
        document.setName("需求说明");
        document.setDocType("pdf");
        document.setFileKey("kb/42/abc.pdf");
        when(documentMapper.selectById(5L)).thenReturn(document);
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.VIEWER)).thenReturn(KbRole.VIEWER);

        DownloadUrlView view = documentService.createDownloadUrl(USER_ID, 5L);

        assertTrue(view.url().contains("kb/42/abc.pdf"), view.url());
        assertNotNull(view.expiresAt());
        // 链接必须 5 分钟后过期：预签名 URL 是"拿到即可下载"的能力凭证
        assertTrue(view.expiresAt().isAfter(Instant.now().plusSeconds(200)));
        assertTrue(view.expiresAt().isBefore(Instant.now().plusSeconds(400)));

        // 用 ArgumentCaptor 取到真正传给存储层的 contentDisposition，
        // 断言 RFC 5987 的双写（filename + filename*）
        ArgumentCaptor<String> disposition = ArgumentCaptor.forClass(String.class);
        verify(objectStorage).presignedGetUrl(
                org.mockito.ArgumentMatchers.eq("kb/42/abc.pdf"),
                any(Duration.class),
                disposition.capture());
        // 名字里没有扩展名时要用 docType 补齐，否则浏览器不知道该用什么打开
        assertTrue(disposition.getValue().contains("filename=\"____.pdf\""), disposition.getValue());
        assertTrue(disposition.getValue().contains("filename*=UTF-8''"), disposition.getValue());
    }

    @Test
    void downloadUrlShouldRejectDocumentWithoutFile() {
        Document document = new Document();
        document.setId(6L);
        document.setKbId(KB_ID);
        document.setName("只有元数据");
        document.setDocType("pdf");
        // fileKey 为 null：第 3 周用 JSON 接口建的文档就长这样
        when(documentMapper.selectById(6L)).thenReturn(document);
        when(kbAccessGuard.requireRole(KB_ID, USER_ID, KbRole.VIEWER)).thenReturn(KbRole.VIEWER);

        assertEquals(ErrorCode.CONFLICT,
                assertThrows(BusinessException.class,
                        () -> documentService.createDownloadUrl(USER_ID, 6L)).getErrorCode());
    }

    @Test
    void downloadUrlShouldReturnNotFoundWhenDocumentMissing() {
        when(documentMapper.selectById(404L)).thenReturn(null);

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND,
                assertThrows(BusinessException.class,
                        () -> documentService.createDownloadUrl(USER_ID, 404L)).getErrorCode());
        // 文档都不存在时不该再查权限，避免多一次无意义的数据库往返
        verify(kbAccessGuard, never()).requireRole(anyLong(), anyLong(), any());
    }
}
