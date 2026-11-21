package com.knowledgehub.knowledge.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.knowledgehub.auth.entity.User;
import com.knowledgehub.auth.mapper.UserMapper;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import com.knowledgehub.knowledge.dto.KbMemberAddRequest;
import com.knowledgehub.knowledge.dto.KbMemberUpdateRequest;
import com.knowledgehub.knowledge.dto.KbMemberView;
import com.knowledgehub.knowledge.entity.KbMember;
import com.knowledgehub.knowledge.mapper.KbMemberMapper;
import com.knowledgehub.knowledge.service.KbMemberService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 成员管理实现。
 *
 * 三个写操作都做同一件事：先用 KbAccessGuard 确认调用者是 OWNER，
 * 再读目标成员行，再判断"这次变更会不会让库失去全部 OWNER"，最后才写。
 * 顺序不能调换——先改再校验意味着失败时要靠事务回滚来撤销，
 * 而回滚是异常路径，正常路径上多做一步检查更便宜。
 */
@Service
public class KbMemberServiceImpl implements KbMemberService {

    private static final Logger log = LoggerFactory.getLogger(KbMemberServiceImpl.class);

    /** users.status：1-正常 0-禁用。与 V2 建表脚本和 User 实体注释一致。 */
    private static final int STATUS_ACTIVE = 1;

    private final KbMemberMapper kbMemberMapper;

    /**
     * 直接注入 auth 模块的 UserMapper 而不是再包一层 service：
     *   这里只需要"按 id 取一行用户"，而 UserMapper 本身已经是接口，
     *   再封一个只转发 selectById 的 service 属于为了分层而分层。
     *   跨模块注入 Mapper 在本项目已有先例（document 模块注入 KnowledgeBaseMapper）。
     */
    private final UserMapper userMapper;

    private final KbAccessGuard kbAccessGuard;

    public KbMemberServiceImpl(
            KbMemberMapper kbMemberMapper,
            UserMapper userMapper,
            KbAccessGuard kbAccessGuard) {
        this.kbMemberMapper = kbMemberMapper;
        this.userMapper = userMapper;
        this.kbAccessGuard = kbAccessGuard;
    }

    @Override
    public List<KbMemberView> list(Long userId, Long kbId) {
        // VIEWER 即可：能看到成员名单是"加入了这个库"的自然结果，
        // 但看不到也无所谓——真正的边界在写操作上。
        kbAccessGuard.requireRole(kbId, userId, KbRole.VIEWER);

        return kbMemberMapper.selectMembersWithUser(kbId).stream()
                .map(row -> KbMemberView.from(row, userId))
                .toList();
    }

    @Override
    @Transactional
    public KbMemberView add(Long userId, Long kbId, KbMemberAddRequest request) {
        kbAccessGuard.requireRole(kbId, userId, KbRole.OWNER);

        User target = userMapper.selectById(request.userId());
        if (target == null) {
            // 与 KbAccessGuard 同一条原则：不存在与无权对调用方表现一致。
            // 这里目标用户不存在本身不涉及越权（用户 id 不是知识库资源），
            // 但"查无此人"和"这个人你不能加"用同一个 404 可以少一次信息泄露面。
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "user not found: userId=" + request.userId());
        }
        if (target.getStatus() == null || target.getStatus() != STATUS_ACTIVE) {
            throw new BusinessException(
                    ErrorCode.CONFLICT, "user is disabled: userId=" + request.userId());
        }

        KbRole role = KbRole.fromValue(request.role());
        KbMember member = new KbMember();
        member.setKbId(kbId);
        member.setUserId(target.getId());
        member.setMemberRole(role.name());

        try {
            kbMemberMapper.insert(member);
        } catch (DuplicateKeyException e) {
            // uk_kbm_kb_user 是 (kb_id, user_id) 上的唯一索引。
            // 先查后插在这里没有意义：并发下两个请求都能查到"还不是成员"，
            // 唯一索引才是真正挡住重复的那一层，查一次只是为了给正常路径更早的错误。
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "user is already a member: kbId=" + kbId + ", userId=" + target.getId());
        }

        log.info("kb member added: kbId={}, targetUserId={}, role={}, operatorId={}",
                kbId, target.getId(), role, userId);

        // 返回前回查一次，而不是用 member.getCreatedAt() 直接拼：
        // 那个值是 MetaObjectHandler 在插入前用 LocalDateTime.now() 填的（纳秒精度），
        // 与库里 DATETIME(3) 存下来的值在毫秒之后不同。
        // 两个接口对同一个字段给出不同精度的时间，前端一旦拿它做比较或去重就会出错；
        // 成员数量很小，多这一次 JOIN 换来"返回的永远是库里的状态"，值得。
        return loadView(kbId, target.getId(), userId);
    }

    @Override
    @Transactional
    public KbMemberView updateRole(
            Long userId, Long kbId, Long targetUserId, KbMemberUpdateRequest request) {

        kbAccessGuard.requireRole(kbId, userId, KbRole.OWNER);

        KbMember member = requireMember(kbId, targetUserId);
        KbRole oldRole = KbRole.fromValue(member.getMemberRole());
        KbRole newRole = KbRole.fromValue(request.role());

        if (oldRole == newRole) {
            // 幂等：前端重复提交同一个角色（比如网络重试）不该变成一条 409 告警。
            // 注意这里**不做**"最后一个 OWNER"检查——什么都没变，不可能让库失去 OWNER。
            return loadView(kbId, targetUserId, userId);
        }

        if (oldRole == KbRole.OWNER) {
            // 只有"把 OWNER 降级"才可能让库失去管理权；升级或平级调整都不需要检查。
            ensureAnotherOwnerExists(kbId, targetUserId);
        }

        member.setMemberRole(newRole.name());
        kbMemberMapper.updateById(member);

        log.info("kb member role changed: kbId={}, targetUserId={}, {} -> {}, operatorId={}",
                kbId, targetUserId, oldRole, newRole, userId);

        return loadView(kbId, targetUserId, userId);
    }

    @Override
    @Transactional
    public void remove(Long userId, Long kbId, Long targetUserId) {
        kbAccessGuard.requireRole(kbId, userId, KbRole.OWNER);

        KbMember member = requireMember(kbId, targetUserId);
        KbRole role = KbRole.fromValue(member.getMemberRole());

        // 移除自己（主动退出）是允许的：只要库里还有其他 OWNER，
        // 这个动作不会让任何人失去管理能力，禁止它反而堵死了一个合理场景。
        // 真正的约束不是"不能移除自己"，而是"不能移除到 0 个 OWNER"。
        if (role == KbRole.OWNER) {
            ensureAnotherOwnerExists(kbId, targetUserId);
        }

        // kb_members 没有 deleted 列，这里是物理删除。
        // 这是刻意的：成员关系不是审计对象，而唯一索引 uk_kbm_kb_user 不带 deleted，
        // 只有物理删除才能让"移除后重新加回来"成立（软删会一直占着那个索引位）。
        kbMemberMapper.deleteById(member.getId());

        log.info("kb member removed: kbId={}, targetUserId={}, role={}, operatorId={}",
                kbId, targetUserId, role, userId);
    }

    /**
     * 取目标成员行，不存在则 404。
     *
     * 注意这里的 404 与前一步 Guard 的 404 含义不同：
     *   Guard 的 404 是"这个库你看不到"，这里的 404 是"这个库你看得到，但那个人不是成员"。
     *   对外都是 404 不影响客户端处理（都该提示"成员不存在"），
     *   只是日志里的 message 能区分，排查时不会把两种情况混为一谈。
     */
    private KbMember requireMember(Long kbId, Long targetUserId) {
        KbMember member = kbMemberMapper.selectOne(Wrappers.<KbMember>lambdaQuery()
                .eq(KbMember::getKbId, kbId)
                .eq(KbMember::getUserId, targetUserId));

        if (member == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "kb member not found: kbId=" + kbId + ", userId=" + targetUserId);
        }
        return member;
    }

    /**
     * 确认除 excludedUserId 之外，该库还有其他 OWNER。
     *
     * 为什么必须走 FOR UPDATE 的查询：
     *   "数一数还有几个"与"删掉这一行"之间存在时间窗。两个 OWNER 同时点退出时，
     *   双方都会读到对方还在，于是都删成功，库里变成 0 个 OWNER——
     *   这个库从此没人能改设置、没人能删，只能进数据库手工补一行。
     *   加锁后两次调用会被串行化，第二个一定能看到第一个的结果。
     */
    private void ensureAnotherOwnerExists(Long kbId, Long excludedUserId) {
        List<KbMember> owners = kbMemberMapper.selectOwnersForUpdate(kbId);

        boolean hasAnotherOwner = owners.stream()
                .anyMatch(owner -> !owner.getUserId().equals(excludedUserId));

        if (!hasAnotherOwner) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "cannot remove or downgrade the last owner: kbId=" + kbId
                            + ", userId=" + excludedUserId);
        }
    }

    /**
     * 重新查一遍完整的成员视图。
     *
     * 为什么不直接用手上的 KbMember 拼：它只有 userId 和 role，
     * 而界面要显示用户名与显示名。成员列表本来一次就能查回来，
     * 再单独为"按 userId 取一行"加一条 SQL 不值得。
     */
    private KbMemberView loadView(Long kbId, Long targetUserId, Long operatorId) {
        return kbMemberMapper.selectMembersWithUser(kbId).stream()
                .filter(row -> targetUserId.equals(row.getUserId()))
                .findFirst()
                .map(row -> KbMemberView.from(row, operatorId))
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "kb member not found after update: kbId=" + kbId
                                + ", userId=" + targetUserId));
    }
}
