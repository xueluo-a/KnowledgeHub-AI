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
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocSortField;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.service.DocumentService;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    public DocumentServiceImpl(
            DocumentMapper documentMapper,
            DocumentStateService documentStateService,
            KbAccessGuard kbAccessGuard) {
        this.documentMapper = documentMapper;
        this.documentStateService = documentStateService;
        this.kbAccessGuard = kbAccessGuard;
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
        documentStateService.deleteDocument(docId);
    }

    @Override
    @Transactional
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

        Document updated = documentStateService.transition(docId, DocumentStatus.QUEUED);
        return DocumentView.from(updated);
    }

    @Override
    @Transactional
    public void markAllDeletedByKb(Long kbId) {
        int affected = documentMapper.softDeleteByKbId(
                kbId, DocumentStatus.DELETED.name(), LocalDateTime.now(ZoneOffset.UTC));
        log.info("documents cascade deleted: kbId={}, affected={}", kbId, affected);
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
}
