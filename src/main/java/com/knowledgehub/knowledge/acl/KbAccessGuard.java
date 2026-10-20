package com.knowledgehub.knowledge.acl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.knowledge.entity.KbMember;
import com.knowledgehub.knowledge.mapper.KbMemberMapper;
import org.springframework.stereotype.Component;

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
     * @throws BusinessException 不是成员 → RESOURCE_NOT_FOUND(404)；角色不足 → FORBIDDEN(403)
     */
    public KbRole requireRole(Long kbId, Long userId, KbRole required) {
        if (kbId == null || userId == null) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR,
                    "kbId and userId must not be null");
        }

        KbMember member = kbMemberMapper.selectOne(
                Wrappers.<KbMember>lambdaQuery()
                        .eq(KbMember::getKbId, kbId)
                        .eq(KbMember::getUserId, userId));

        if (member == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "kb member not found: kbId=" + kbId + ", userId=" + userId);
        }

        KbRole actual = KbRole.fromValue(member.getMemberRole());
        if (!actual.atLeast(required)) {
            throw new BusinessException(
                    ErrorCode.FORBIDDEN,
                    "insufficient kb role: kbId=" + kbId + ", userId=" + userId
                            + ", actual=" + actual + ", required=" + required);
        }
        return actual;
    }
}
