package com.knowledgehub.knowledge.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.api.SortResolver;
import com.knowledgehub.common.api.SortSpec;
import com.knowledgehub.common.cache.CacheLookup;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.service.DocumentService;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import com.knowledgehub.knowledge.cache.KbCacheEntry;
import com.knowledgehub.knowledge.cache.KnowledgeBaseCache;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
 *
 * 4) 缓存失效为什么必须挂在事务提交之后（第 11 周）。
 *    如果在方法体里直接 evict，删缓存发生在事务提交之前，存在这个时序：
 *      T1 本线程 UPDATE 了行（未提交），随即 evict
 *      T2 另一个线程读缓存未命中，回源 SELECT——它看不到未提交的新值，读到旧值
 *      T3 该线程把旧值写回缓存
 *      T4 本线程提交
 *    结果是缓存里长期留着旧值，直到 TTL 到期。这就是经典的"删缓存早于提交"。
 *    注册到 afterCommit 后，删除一定发生在新值对其它事务可见之后。
 *    代价：提交后删缓存仍可能被并发读回填旧值（概率极低，需要"读旧值 → 提交 →
 *    写缓存"三者恰好交错）。这一步靠 TTL 兜底，不再引入延迟双删——
 *    延迟双删需要引入延时任务，而它的收益只在极高并发写同一行时才体现。
 */
@Service
public class KnowledgeBaseServiceImpl implements KnowledgeBaseService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseServiceImpl.class);

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KbMemberMapper kbMemberMapper;
    private final KbAccessGuard kbAccessGuard;
    private final DocumentService documentService;
    private final KnowledgeBaseCache knowledgeBaseCache;

    public KnowledgeBaseServiceImpl(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbMemberMapper kbMemberMapper,
            KbAccessGuard kbAccessGuard,
            DocumentService documentService,
            KnowledgeBaseCache knowledgeBaseCache) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbMemberMapper = kbMemberMapper;
        this.kbAccessGuard = kbAccessGuard;
        this.documentService = documentService;
        this.knowledgeBaseCache = knowledgeBaseCache;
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
        // 权限永远现查：缓存只存"知识库这一行是什么"，不存"你能不能看"。
        // 顺序也是刻意的——先校验再读缓存，已删除的库在 Guard 里就 404 了，
        // 缓存里即使还残留着删除前的快照，也走不到返回那一步。
        KbRole role = kbAccessGuard.requireRole(kbId, userId, KbRole.VIEWER);

        CacheLookup<KbCacheEntry> cached = knowledgeBaseCache.get(kbId);
        if (cached.hit()) {
            if (cached.value() == null) {
                // 命中空值标记：说明前不久有人查过这个 id 且库里没有（或已被删）。
                // 直接 404，不再回源——这正是空值缓存的存在意义。
                throw new BusinessException(
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "kb not found (negative cached): kbId=" + kbId);
            }
            log.debug("kb cache hit: kbId={}", kbId);
            return KbView.from(cached.value(), role.name());
        }

        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            // Guard 已经保证"存在且未删除"，走到这里说明是并发删除后的时间窗。
            // 写入空值标记，让这个窗口内的后续请求不必再打数据库。
            knowledgeBaseCache.putMissing(kbId);
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "kb not found: kbId=" + kbId);
        }

        knowledgeBaseCache.put(KbCacheEntry.from(kb));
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

        evictAfterCommit(kbId);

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

        evictAfterCommit(kbId);

        log.info("kb deleted: kbId={}, operatorId={}", kbId, userId);
    }

    /**
     * 把缓存删除推迟到事务提交之后（理由见类注释第 4 条）。
     *
     * 为什么还要判断 isSynchronizationActive：
     *   本方法在标了 @Transactional 的方法里被调用，正常情况下一定有活动事务。
     *   但如果将来有人把 update/delete 从事务里拆出来（或改成编程式事务忘了启），
     *   直接调 registerSynchronization 会抛 IllegalStateException。
     *   这里降级为"立刻删"，语义变成"最佳努力"，而不会把一次正常更新变成 500。
     */
    private void evictAfterCommit(Long kbId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    knowledgeBaseCache.evict(kbId);
                }
            });
        } else {
            knowledgeBaseCache.evict(kbId);
        }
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
