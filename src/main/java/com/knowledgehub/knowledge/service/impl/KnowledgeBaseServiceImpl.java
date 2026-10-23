package com.knowledgehub.knowledge.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.api.SortResolver;
import com.knowledgehub.common.api.SortSpec;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.service.DocumentService;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import com.knowledgehub.knowledge.dto.KbCreateRequest;
import com.knowledgehub.knowledge.dto.KbListRow;
import com.knowledgehub.knowledge.dto.KbQuery;
import com.knowledgehub.knowledge.dto.KbUpdateRequest;
import com.knowledgehub.knowledge.dto.KbView;
import com.knowledgehub.knowledge.entity.KbMember;
import com.knowledgehub.knowledge.entity.KnowledgeBase;
import com.knowledgehub.knowledge.enums.KbSortField;
import com.knowledgehub.knowledge.mapper.KbMemberMapper;
import com.knowledgehub.knowledge.mapper.KnowledgeBaseMapper;
import com.knowledgehub.knowledge.service.KnowledgeBaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 知识库业务实现。
 *
 * 本类里三个值得单独说明的决策：
 *
 * 1) 重名为什么"先查后插"还要再捕获唯一索引异常（双重保障）。
 *    只靠先查后插，两个并发请求会同时查到"不存在"，然后都插入成功（如果真的没有索引）。
 *    只靠唯一索引，用户看到的是数据库异常翻译来的通用 409，说不清是哪一步错了。
 *    所以：应用层检查负责给出清晰错误信息，数据库唯一索引负责并发正确性。
 *    这也是为什么 V3 必须先把唯一索引修好——索引是正确性底座，不是可选优化。
 *
 * 2) 排序解析为什么放在任何数据库访问之前。
 *    排序参数非法时应当立刻 400，而不是"先查库、再发现参数不对"。
 *    顺序反过来会浪费一次查询，更重要的是：接口被刷时可以把脏请求挡在数据库之外。
 *
 * 3) 删除为什么先删文档再删库。
 *    两步在同一事务里，理论上顺序无关。但若将来把文档清理改成异步，
 *    先删库会让"库已不可见、文档还在索引里"的窗口被检索链路看到；
 *    先删文档则最坏是"库还在、文档已不可见"，用户看到的是空库，不会读到已删内容。
 */
@Service
public class KnowledgeBaseServiceImpl implements KnowledgeBaseService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseServiceImpl.class);

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbMemberMapper kbMemberMapper;
    private final KbAccessGuard kbAccessGuard;
    private final DocumentService documentService;

    public KnowledgeBaseServiceImpl(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbMemberMapper kbMemberMapper,
            KbAccessGuard kbAccessGuard,
            DocumentService documentService) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbMemberMapper = kbMemberMapper;
        this.kbAccessGuard = kbAccessGuard;
        this.documentService = documentService;
    }

    @Override
    @Transactional
    public KbView create(Long userId, KbCreateRequest request) {
        String name = request.name().trim();
        String description = normalize(request.description());

        if (nameExists(userId, name)) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "knowledge base name already exists: ownerId=" + userId + ", name=" + name);
        }

        KnowledgeBase kb = new KnowledgeBase();
        kb.setOwnerId(userId);
        kb.setName(name);
        kb.setDescription(description);
        try {
            knowledgeBaseMapper.insert(kb);
        } catch (DuplicateKeyException e) {
            // 并发兜底：两个请求同时通过了上面的 nameExists
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "knowledge base name already exists (concurrent): ownerId=" + userId + ", name=" + name);
        }

        // owner 也写一行成员记录：让"谁能访问这个库"永远只需要查 kb_members 一张表，
        // 列表查询的 INNER JOIN 也依赖这一行，漏写会导致创建者自己看不到自己的库。
        KbMember member = new KbMember();
        member.setKbId(kb.getId());
        member.setUserId(userId);
        member.setMemberRole(KbRole.OWNER.name());
        kbMemberMapper.insert(member);

        log.info("kb created: kbId={}, ownerId={}", kb.getId(), userId);
        return KbView.from(kb, KbRole.OWNER.name());
    }

    @Override
    public PageResult<KbView> list(Long userId, KbQuery query) {
        // 先解析排序：非法字段在这里就 400，不会产生任何数据库访问
        SortSpec sort = SortResolver.resolve(
                query.getSortBy(), query.getOrder(), KbSortField.class, KbSortField.CREATED_AT);

        Page<KbListRow> page = new Page<>(query.resolvePage(), query.resolveSize());
        IPage<KbListRow> result = knowledgeBaseMapper.selectVisiblePage(
                page, userId, normalize(query.getKeyword()), sort.toSqlClause());

        List<KbView> records = result.getRecords().stream().map(KbView::from).toList();
        return PageResult.of(records, result.getTotal(), query);
    }

    @Override
    public KbView get(Long userId, Long kbId) {
        KbRole role = kbAccessGuard.requireRole(kbId, userId, KbRole.VIEWER);
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            // Guard 已经保证"存在且未删除"，这里是防御性检查：
            // 万一将来有人绕过 Guard 直接调本方法，也能得到 404 而不是 NPE。
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "kb not found: kbId=" + kbId);
        }
        return KbView.from(kb, role.name());
    }

    @Override
    @Transactional
    public KbView update(Long userId, Long kbId, KbUpdateRequest request) {
        KbRole role = kbAccessGuard.requireRole(kbId, userId, KbRole.EDITOR);

        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "kb not found: kbId=" + kbId);
        }

        String name = request.name().trim();
        kb.setName(name);
        kb.setDescription(normalize(request.description()));
        try {
            knowledgeBaseMapper.updateById(kb);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "knowledge base name already exists: ownerId=" + userId + ", name=" + name);
        }

        log.info("kb updated: kbId={}, operatorId={}", kbId, userId);
        return KbView.from(kb, role.name());
    }

    @Override
    @Transactional
    public void delete(Long userId, Long kbId) {
        // 归属人才能删：EDITOR 能改内容但不能让整个库消失
        kbAccessGuard.requireRole(kbId, userId, KbRole.OWNER);

        // 级联软删除文档（同一事务）。不做这一步的话，kb_members 的行还在，
        // 原成员仍能通过 /api/v1/kbs/{kbId}/documents 访问已删知识库下的文档。
        documentService.markAllDeletedByKb(kbId);

        // deleteById 在 @TableLogic 下实际执行 UPDATE ... SET deleted = id WHERE id = ? AND deleted = 0，
        // 影响行数为 0 说明这行已经被并发删掉了，按"不存在"处理，保证删除接口幂等语义清晰。
        int affected = knowledgeBaseMapper.deleteById(kbId);
        if (affected == 0) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "kb not found: kbId=" + kbId);
        }

        log.info("kb deleted: kbId={}, operatorId={}", kbId, userId);
    }

    private boolean nameExists(Long ownerId, String name) {
        // 只统计未删除的行：@TableLogic 会自动追加 deleted = 0
        Long count = knowledgeBaseMapper.selectCount(
                Wrappers.<KnowledgeBase>lambdaQuery()
                        .eq(KnowledgeBase::getOwnerId, ownerId)
                        .eq(KnowledgeBase::getName, name));
        return count != null && count > 0;
    }

    /**
     * 空白字符串统一转 null：库里"空简介"只有一种表示，
     * 否则前端要同时处理 null、""、"   " 三种情况。
     */
    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
