package com.knowledgehub.knowledge.acl;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.knowledge.mapper.KbMemberMapper;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 第二层 ACL 的唯一判定入口。
 *
 * 为什么把判定收到一个类里，而不是在每个 Service 里自己查 kb_members：
 *   越权检查一旦散落，就一定会有人漏写。收成一个方法后，
 *   知识库相关的每个接口开头都是同一行代码，审查时用 grep 就能数完覆盖面。
 *
 * 为什么成员不存在时返回 404 而不是 403：
 *   403 等于告诉调用方"这个知识库确实存在，只是你没权限"，攻击者可以据此枚举
 *   别人有哪些知识库（拿 id 从 1 试到 1000，403 的就是存在的）。
 *   统一回 404 后，无权访问与不存在对调用方完全一样，不泄露资源是否存在。
 *   这一条与 OWASP 的"对象级授权"建议一致，也是面试里区分"做过权限"和"想过权限"的点。
 *
 * 第 3 周的变更（为什么改）：
 *   原来只查 kb_members 一张表。第 3 周引入知识库软删除后，删除操作并不会连带删掉
 *   成员行（软删除不触发外键级联），于是"刚被删掉的库里，原成员的权限判定依然通过"。
 *   判定改成 JOIN knowledge_bases 并要求 deleted = 0：
 *   已删除的库在 Guard 眼里等同于不存在，所有依赖它的下游接口自动安全，
 *   不需要每个 Service 各自记得再查一次"这个库还在吗"。
 *
 *   另一种做法是 Guard 保持不动、在 KnowledgeBaseService 里单独做存活校验。
 *   代价是每个下游模块（document / ingestion / retrieval / conversation）的每个方法
 *   都要重复这一次校验，漏一个就是越权——正是本类想消除的那类问题。
 */
@Component
public class KbAccessGuard {

    private final KbMemberMapper kbMemberMapper;

    public KbAccessGuard(KbMemberMapper kbMemberMapper) {
        this.kbMemberMapper = kbMemberMapper;
    }

    /**
     * 校验某用户对某知识库是否至少具备 required 角色，返回其真实角色。
     *
     * @throws BusinessException 不是成员或知识库已删除 → RESOURCE_NOT_FOUND(404)；
     *                           角色不足 → FORBIDDEN(403)
     */
    public KbRole requireRole(Long kbId, Long userId, KbRole required) {
        if (kbId == null || userId == null) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR,
                    "kbId and userId must not be null");
        }

        String roleValue = kbMemberMapper.selectRoleInAliveKb(kbId, userId);

        if (roleValue == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "kb not found or not accessible: kbId=" + kbId + ", userId=" + userId);
        }

        KbRole actual = KbRole.fromValue(roleValue);
        if (!actual.atLeast(required)) {
            throw new BusinessException(
                    ErrorCode.FORBIDDEN,
                    "insufficient kb role: kbId=" + kbId + ", userId=" + userId
                            + ", actual=" + actual + ", required=" + required);
        }
        return actual;
    }

    /**
     * 列出用户有权访问的全部知识库 id（第 7 周检索用）。
     *
     * 为什么它也在本类里，而不是放到 RetrievalService：
     *   "谁有权访问哪些库"这个问题的答案必须只有一个来源。如果检索模块自己
     *   写一条 SQL 查 kb_members，那么以后权限模型一变（比如加"公开知识库"），
     *   就要改两处，漏一处就是越权。放在 Guard 里，所有模块都问同一个问题。
     *
     * 为什么返回空列表而不是抛异常：
     *   用户一个库都没有是合法状态（新注册用户），不是错误。调用方（检索）
     *   拿到空列表应当直接返回空结果、不发出查询——这条路径必须畅通，
     *   否则新用户第一次提问会收到 404/403，体验上像"系统坏了"。
     *
     * @return 可访问的知识库 id 列表，可能为空，不会为 null
     */
    public List<Long> listAccessibleKbIds(Long userId) {
        if (userId == null) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "userId must not be null");
        }
        List<Long> kbIds = kbMemberMapper.selectAccessibleKbIds(userId);
        // MyBatis 对无结果的多行查询返回空列表而非 null，但把"可能为 null"的假设
        // 挡在这里，比在下游每个调用点写空判断更省。
        return kbIds == null ? List.of() : kbIds;
    }
}
