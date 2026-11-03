package com.knowledgehub.document.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.api.SortResolver;
import com.knowledgehub.common.api.SortSpec;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.dto.DocumentCreateRequest;
import com.knowledgehub.document.dto.DocumentQuery;
import com.knowledgehub.document.dto.DocumentView;
import com.knowledgehub.document.dto.DownloadUrlView;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocSortField;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.service.DocumentService;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.storage.DownloadDisposition;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.mq.TaskMessagePublisher;
import com.knowledgehub.document.task.service.DocumentTaskService;
import com.knowledgehub.document.storage.ObjectKeyGenerator;
import com.knowledgehub.document.storage.ObjectStorage;
import com.knowledgehub.document.upload.ContentDigest;
import com.knowledgehub.document.upload.FileTypeSniffer;
import com.knowledgehub.document.upload.UploadProperties;
import com.knowledgehub.document.upload.UploadValidator;
import com.knowledgehub.document.upload.ValidatedUpload;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 文档业务实现。
 *
 * 与知识库实现相比，本类多了两件事：
 *   1) 单文档接口要先把 docId 解析成 kbId，再做知识库级授权（requireAccessible）；
 *   2) 所有状态变更都交给 DocumentStateService，本类不直接写 status。
 *
 * 为什么删除与重试都要走状态机而不是直接 update：
 *   直接 update 意味着"任何状态都能被改成任何状态"，
 *   于是一条 FAILED 的文档可以被"重试"到 READY，索引却没建过。
 *   状态机的价值不在于记录状态，而在于拒绝不合法的迁移。
 */
@Service
public class DocumentServiceImpl implements DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentServiceImpl.class);

    private final DocumentMapper documentMapper;
    private final DocumentStateService documentStateService;
    private final KbAccessGuard kbAccessGuard;
    private final UploadValidator uploadValidator;
    private final UploadProperties uploadProperties;
    private final ObjectStorage objectStorage;
    private final ObjectKeyGenerator objectKeyGenerator;
    private final DocumentTaskService documentTaskService;
    private final TaskMessagePublisher taskMessagePublisher;

    public DocumentServiceImpl(
            DocumentMapper documentMapper,
            DocumentStateService documentStateService,
            KbAccessGuard kbAccessGuard,
            UploadValidator uploadValidator,
            UploadProperties uploadProperties,
            ObjectStorage objectStorage,
            ObjectKeyGenerator objectKeyGenerator,
            DocumentTaskService documentTaskService,
            TaskMessagePublisher taskMessagePublisher) {
        this.documentMapper = documentMapper;
        this.documentStateService = documentStateService;
        this.kbAccessGuard = kbAccessGuard;
        this.uploadValidator = uploadValidator;
        this.uploadProperties = uploadProperties;
        this.objectStorage = objectStorage;
        this.objectKeyGenerator = objectKeyGenerator;
        this.documentTaskService = documentTaskService;
        this.taskMessagePublisher = taskMessagePublisher;
    }

    @Override
    @Transactional
    public DocumentView create(Long userId, Long kbId, DocumentCreateRequest request) {
        // 创建文档是"改内容"，需要 EDITOR；VIEWER 只能看
        kbAccessGuard.requireRole(kbId, userId, KbRole.EDITOR);

        String name = request.name().trim();
        // 扩展名统一小写入库：同一个文件有人传 .PDF 有人传 .pdf，
        // 不归一化就会在"同库同名"判断上漏掉，也会让第 4 周的类型分发多写一层分支。
        String docType = request.docType().trim().toLowerCase(Locale.ROOT);

        if (nameExists(kbId, name)) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "document name already exists in this kb: kbId=" + kbId + ", name=" + name);
        }

        Document document = new Document();
        document.setKbId(kbId);
        document.setName(name);
        document.setDocType(docType);
        // 初始状态由服务端决定，客户端无处传入
        document.setStatus(DocumentStatus.UPLOADED.name());
        document.setDocVersion(1);

        try {
            documentMapper.insert(document);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "document name already exists (concurrent): kbId=" + kbId + ", name=" + name);
        }

        log.info("document created: docId={}, kbId={}, operatorId={}",
                document.getId(), kbId, userId);
        return DocumentView.from(document);
    }

    @Override
    public PageResult<DocumentView> list(Long userId, Long kbId, DocumentQuery query) {
        // 先鉴权再校验参数：权限判断永远排第一。
        // 反过来的话，一个对本库无权的用户能通过错误码差异推断出"这个 kbId 存在"。
        kbAccessGuard.requireRole(kbId, userId, KbRole.VIEWER);

        SortSpec sort = SortResolver.resolve(
                query.getSortBy(), query.getOrder(), DocSortField.class, DocSortField.CREATED_AT);
        DocumentStatus statusFilter = parseStatusOrNull(query.getStatus());

        Page<Document> page = new Page<>(query.resolvePage(), query.resolveSize());
        IPage<Document> result = documentMapper.selectPageInKb(
                page,
                kbId,
                statusFilter == null ? null : statusFilter.name(),
                normalize(query.getKeyword()),
                sort.toSqlClause());

        List<DocumentView> records = result.getRecords().stream()
                .map(DocumentView::from)
                .toList();
        return PageResult.of(records, result.getTotal(), query);
    }

    @Override
    public DocumentView get(Long userId, Long docId) {
        return DocumentView.from(requireAccessible(userId, docId, KbRole.VIEWER));
    }

    @Override
    @Transactional
    public void delete(Long userId, Long docId) {
        requireAccessible(userId, docId, KbRole.EDITOR);

        // 第 8 周起删除是两段式的：
        //   1) 状态先落 DELETING —— 这是对外的承诺"这篇已经在删了"，
        //      文档立刻从列表里消失，用户不会再看到它；
        //   2) 真正的清理（ES 文档、chunk 行、原件）交给 CLEANUP 任务，
        //      因为那三步都是网络 IO，会让删除接口的耗时取决于 ES/MinIO 的响应。
        // 为什么不在同一步里直接删干净：
        //   清理失败时文档已经回不到 READY（DELETING 只能到 DELETED），
        //   如果同步做且失败，用户看到 500 却也没有可恢复的中间态。
        //   做成任务后失败可重试，重试耗尽进死信，运维能从表里看到"哪篇卡在清理"。
        documentStateService.markDeleting(docId);

        TaskMessage message = documentTaskService.enqueueCleanup(docId);
        publishSafely(message, docId);
    }

    @Override
    public DocumentView retry(Long userId, Long docId) {
        Document document = requireAccessible(userId, docId, KbRole.EDITOR);

        // 先做一次语义校验，给出比状态机更具体的错误信息。
        // 状态机也会拒绝 READY → QUEUED，但它只能说"非法迁移"，
        // 这里能明确告诉用户"只有失败的文档才能重试"。
        if (!DocumentStatus.FAILED.name().equals(document.getStatus())) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "only FAILED document can be retried: docId=" + docId
                            + ", currentStatus=" + document.getStatus());
        }

        // 入队（写新任务 + 推进 FAILED→QUEUED）在 documentTaskService 的短事务里完成，
        // 本方法不加事务——它本身没有需要原子化的多条写库，事务边界交给入队方法。
        TaskMessage message = documentTaskService.enqueueRetry(docId);
        publishSafely(message, docId);

        // 入队事务已提交，重新读一次拿到最新状态（此时应为 QUEUED）
        Document updated = documentMapper.selectById(docId);
        return DocumentView.from(updated);
    }

    /**
     * 上传文件并建立文档，随后入队进入异步处理。
     *
     * 为什么这个方法上没有 @Transactional：
     *   文件落盘、读魔数、算摘要、写对象存储都是网络/磁盘 IO，整个过程可能几十秒。
     *   如果加事务，会在整个上传期间占住一个数据库连接（Hikari 池只有 10 个），
     *   并发 10 个上传就能把连接池打空，其他接口全部超时——这是"用事务用错地方"
     *   最常见的形态。真正的写库被收敛到 enqueueNewDocument 的短事务里（见
     *   DocumentTaskServiceImpl），事务边界贴着数据库操作画，不贴着业务流程画。
     *
     * 为什么"先写对象存储、后写数据库"：
     *   DB 行指向一个不存在的对象是**持续性故障**：worker 每次领到它都会失败，
     *   重试永远不成功，只能人工修数据。反过来的失败（对象在、DB 没行）只是
     *   一个孤儿对象，第 8 周对账任务扫一遍就能清掉。两种失败代价差一个数量级。
     *
     * 发布消息为什么失败也不删对象、不抛错：
     *   消息发布发生在落库事务提交之后，此时 document + task 已经稳稳写在库里，
     *   对象也是有效的。发布失败只会导致"任务暂时没被触发"，扫描器的孤儿兜底
     *   （RetryableTaskScanner.requeueOrphans）会在阈值后重新投递。若此时因为发布
     *   失败去删对象，反而制造出"库里有行、对象没了"的持续性故障——方向反了。
     */
    @Override
    public DocumentView upload(Long userId, Long kbId, MultipartFile file) {
        kbAccessGuard.requireRole(kbId, userId, KbRole.EDITOR);

        if (file == null || file.isEmpty()) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "multipart part 'file' must not be empty");
        }

        Path stagedFile = null;
        try {
            // 落盘到临时文件，而不是把 byte[] 拿在内存里：
            // ① 后面要读两次（读头部判类型、流式算摘要），内存数组会让大文件常驻堆；
            // ② MultipartFile.transferTo(File) 在 multipart 已经落盘的情况下是零拷贝的重命名。
            stagedFile = Files.createTempFile("knowledgehub-upload-", ".tmp");
            file.transferTo(stagedFile);

            // 用落盘后的实际大小，不用 file.getSize()：后者来自 multipart 头，
            // 与真正写入的字节数理论上一致，但以磁盘为准永远不会有争议。
            long actualSize = Files.size(stagedFile);
            byte[] head = FileTypeSniffer.readHead(stagedFile, FileTypeSniffer.HEAD_LENGTH);

            // 三重校验（文件名 / 体积 / 类型，含内容魔数）
            ValidatedUpload validated = uploadValidator.validate(
                    file.getOriginalFilename(), actualSize, head);

            // 第四重校验：数量。查库放在类型校验之后，因为前面的校验不需要数据库往返。
            ensureWithinQuota(kbId);

            String sha256 = ContentDigest.sha256Hex(stagedFile);

            // 重复检测必须在写对象存储之前：否则每重复上传一次就多存一份几百 KB 的垃圾
            ensureContentNotDuplicated(kbId, sha256);
            ensureNameAvailable(kbId, validated.filename());

            String objectKey = objectKeyGenerator.generate(kbId, validated.type());
            objectStorage.put(objectKey, stagedFile, actualSize, validated.type().contentType());

            try {
                Document document = new Document();
                document.setKbId(kbId);
                document.setName(validated.filename());
                document.setDocType(validated.type().extension());
                document.setFileKey(objectKey);
                document.setFileSize(actualSize);
                document.setContentType(validated.type().contentType());
                document.setSha256(sha256);
                // status 与 docVersion 由 enqueueNewDocument 内部设置（服务端固定值），
                // 这里不重复赋值，保证"初始状态只有一处定义"。

                // 落库（document）+ 写任务（task）+ 推进状态到 QUEUED，一个短事务；
                // 返回待投递的消息，此时事务已提交。
                TaskMessage message = documentTaskService.enqueueNewDocument(document);

                // 投递消息。失败不删对象、不抛错：任务已落库，扫描器孤儿兜底会重新投递。
                publishSafely(message, document.getId());

                log.info("document uploaded: docId={}, kbId={}, type={}, size={}, "
                                + "sha256={}, operatorId={}",
                        document.getId(), kbId, validated.type(), actualSize,
                        sha256.substring(0, 12), userId);
                return DocumentView.from(document);
            } catch (DuplicateKeyException e) {
                // 走到这里说明上面两个 exists 查询被并发绕过了（或者刚好撞车）。
                // 唯一索引是最后一道闸，这里把数据库的约束错误翻译成业务语义，
                // 同时补偿删除已经写进去的对象——否则它就成了没人引用的孤儿。
                objectStorage.delete(objectKey);
                throw new BusinessException(
                        ErrorCode.CONFLICT,
                        "duplicate document detected by unique index: kbId=" + kbId
                                + ", name=" + validated.filename());
            } catch (RuntimeException e) {
                // 任何其他写库失败同样要回滚对象，避免"存储里有、库里没有"
                objectStorage.delete(objectKey);
                throw e;
            }
        } catch (IOException e) {
            // 临时文件读写失败：磁盘满、临时目录不可写。这是部署环境问题，
            // 对客户端只说"服务器内部错误"，细节进日志。
            log.error("failed to stage uploaded file", e);
            throw new BusinessException(
                    ErrorCode.INTERNAL_ERROR, "failed to stage uploaded file");
        } finally {
            deleteQuietly(stagedFile);
        }
    }

    @Override
    public DownloadUrlView createDownloadUrl(Long userId, Long docId) {
        // 下载是"读"，VIEWER 即可。注意权限校验发生在**签名之前**：
        // 签名一旦给出，有效期内就不再经过我们的鉴权，所以这一步不能省、也不能挪到后面。
        Document document = requireAccessible(userId, docId, KbRole.VIEWER);

        if (document.getFileKey() == null || document.getFileKey().isBlank()) {
            // 第 3 周只写元数据的文档没有文件。用 409 而不是 404：
            // 资源确实存在（用户能看到它），只是没有可下载的内容，语义是"状态冲突"。
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "document has no uploaded file: docId=" + docId);
        }

        String filename = DownloadDisposition.filenameFor(document.getName(), document.getDocType());
        Duration ttl = objectStorage.defaultPresignTtl();
        String url = objectStorage.presignedGetUrl(
                document.getFileKey(), ttl, DownloadDisposition.of(filename));

        // 不打印 url：它就是一张短期通行证，进了日志等于把下载权限写进文件
        log.info("download url issued: docId={}, operatorId={}, ttl={}", docId, userId, ttl);
        return new DownloadUrlView(url, Instant.now().plus(ttl));
    }

    @Override
    @Transactional
    public void markAllDeletedByKb(Long kbId) {
        int affected = documentMapper.softDeleteByKbId(
                kbId, DocumentStatus.DELETED.name(), LocalDateTime.now(ZoneOffset.UTC));
        log.info("documents cascade deleted: kbId={}, affected={}", kbId, affected);
    }

    /**
     * 索引链路专用的元数据读取：不校验权限（理由见接口注释）。
     *
     * 仍然要判空：selectById 带 @TableLogic，文档被并发删除时这里会返回 null。
     * 索引流程拿到 null 必须立刻失败，而不是"跳过索引、把文档标成 READY"——
     * 那会造出一份"状态是就绪但检索不到"的文档，比直接失败更难排查。
     */
    @Override
    public DocumentView getForIndexing(Long docId) {
        Document document = documentMapper.selectById(docId);
        if (document == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "document not found: docId=" + docId);
        }
        return DocumentView.from(document);
    }

    /**
     * 把 docId 解析成文档，并校验当前用户对该文档所属知识库的权限。
     *
     * 为什么"文档不存在"和"文档存在但无权"都返回 404：
     *   两者若返回不同错误码，攻击者拿 docId 从 1 试到 1000 就能数出系统里有多少文档。
     *   Guard 已经把"非成员"处理成 404，这里对"不存在"用同样的错误码，行为才一致。
     */
    private Document requireAccessible(Long userId, Long docId, KbRole required) {
        Document document = documentMapper.selectById(docId);
        if (document == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "document not found: docId=" + docId);
        }
        kbAccessGuard.requireRole(document.getKbId(), userId, required);
        return document;
    }

    private boolean nameExists(Long kbId, String name) {
        Long count = documentMapper.selectCount(
                Wrappers.<Document>lambdaQuery()
                        .eq(Document::getKbId, kbId)
                        .eq(Document::getName, name));
        return count != null && count > 0;
    }

    private void ensureNameAvailable(Long kbId, String name) {
        if (nameExists(kbId, name)) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "document name already exists in this kb: kbId=" + kbId + ", name=" + name);
        }
    }

    /**
     * 数量配额（四重校验的第四重）。
     *
     * 为什么先查 count 再插入，而不靠数据库约束：
     *   "一个知识库最多 500 份文档"无法用唯一索引表达（它不是唯一性），
     *   只能用 count 判断。而 count 与 insert 之间不是原子的，
     *   并发上传时可能落到 501 份。
     *   这个偏差被**有意接受**：配额是产品约束、不是安全边界，
     *   为了它引入分布式锁或 SELECT ... FOR UPDATE 会让每次上传多一次锁等待，
     *   收益（从 501 变成 500）与代价完全不成比例。
     *   真正的安全边界是"有没有权限"，那个由 KbAccessGuard 保证。
     */
    private void ensureWithinQuota(Long kbId) {
        Long count = documentMapper.selectCount(
                Wrappers.<Document>lambdaQuery().eq(Document::getKbId, kbId));
        long current = count == null ? 0L : count;
        int max = uploadProperties.getMaxDocumentsPerKb();
        if (current >= max) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "document quota exceeded: kbId=" + kbId
                            + ", current=" + current + ", max=" + max);
        }
    }

    /**
     * 同库同内容的重复检测。
     *
     * 为什么用 selectOne 而不是 selectCount：
     *   命中重复时要把"已经存在的那一份"的 id 写进日志，方便排查用户为什么传不上去；
     *   有唯一索引 (kb_id, sha256, deleted) 兜底，最多只会命中一行，不会抛 TooManyResults。
     *
     * 为什么查询条件里没有 deleted = 0：
     *   Wrapper 查询由 MyBatis-Plus 自动追加逻辑删除条件（@TableLogic 生效），
     *   手写 XML 才需要自己写。这一个区别在第 3 周已经踩过一次，这里的写法依赖它。
     */
    private void ensureContentNotDuplicated(Long kbId, String sha256) {
        Document existing = documentMapper.selectOne(
                Wrappers.<Document>lambdaQuery()
                        .eq(Document::getKbId, kbId)
                        .eq(Document::getSha256, sha256));
        if (existing != null) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "duplicate content in this kb: kbId=" + kbId
                            + ", existingDocId=" + existing.getId() + ", sha256=" + sha256);
        }
    }

    /**
     * 删临时文件，绝不向外抛异常。
     *
     * 它写在 finally 里，此时可能已经有一个正在向外传播的异常；
     * 如果这里再抛，原始异常会被覆盖，日志里只剩下"临时文件删不掉"，
     * 真正的原因（比如唯一索引冲突）就丢失了。
     */
    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("failed to delete staged file: {}", path, e);
        }
    }

    /**
     * 状态过滤参数解析：空表示不过滤，非法值报 400 而不是静默忽略。
     *
     * 为什么不直接把用户传的字符串塞进 SQL 的 status = ?：
     *   那样虽然不会注入（参数化），但会传进一个数据库里根本不存在的状态值，
     *   结果永远是空列表——用户以为"没有失败文档"，实际是拼错了状态名。
     */
    private static DocumentStatus parseStatusOrNull(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.trim();
        for (DocumentStatus candidate : DocumentStatus.values()) {
            if (candidate.name().equalsIgnoreCase(normalized)) {
                return candidate;
            }
        }
        throw new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                "unsupported status: " + status + ", allowed: "
                        + Arrays.toString(DocumentStatus.values()));
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 投递任务消息，失败只记日志、不抛错、不触发对象补偿删除。
     *
     * 调用点（upload / retry）都处在"落库事务已提交"之后，任务已稳稳写在库里。
     * 发布失败的唯一后果是"任务暂时没人触发"，由 RetryableTaskScanner 的孤儿兜底
     * 在阈值后重新投递。若在这里把异常抛出去，会误入调用方的 catch 块触发
     * objectStorage.delete 补偿，反而把"对象被误删"变成新故障。
     */
    private void publishSafely(TaskMessage message, Long docId) {
        try {
            taskMessagePublisher.publish(message);
        } catch (RuntimeException e) {
            log.warn("task message publish failed, orphan scanner will requeue: "
                            + "taskId={}, docId={}",
                    message.taskId(), docId, e);
        }
    }
}
