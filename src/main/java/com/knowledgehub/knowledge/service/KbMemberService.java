package com.knowledgehub.knowledge.service;

import com.knowledgehub.knowledge.dto.KbMemberAddRequest;
import com.knowledgehub.knowledge.dto.KbMemberUpdateRequest;
import com.knowledgehub.knowledge.dto.KbMemberView;

import java.util.List;

/**
 * 知识库成员管理。
 *
 * 这一层补的是第 2 周就建好的 ACL 模型缺的那半边：
 *   kb_members 表、KbRole 三级角色、KbAccessGuard 的判定、列表查询的 JOIN
 *   从第 2~3 周起就在用，但在此之前**没有任何接口能给别人授权**，
 *   于是每个库永远只有创建者一个成员，"多人协作"只是模型上的可能。
 *   本接口就是那缺失的写入口。
 *
 * 权限矩阵（与 KbAccessGuard 的调用一一对应，改这里必须同步改实现）：
 *   list        —— VIEWER 及以上：成员之间知道彼此是谁，是这个功能的意义所在
 *   add         —— 仅 OWNER
 *   updateRole  —— 仅 OWNER
 *   remove      —— 仅 OWNER
 *
 * 为什么增删改都收归 OWNER，而不是让 EDITOR 也能加人：
 *   加人等于扩大数据的可见范围，是"授权"行为而不是"编辑内容"行为。
 *   Editor 能写文档，但不该能决定谁能读这个库——否则一个 EDITOR 可以把库
 *   分享给任意人，OWNER 设的边界就形同虚设。
 */
public interface KbMemberService {

    /**
     * 列出知识库成员，附带用户的名字，OWNER 排最前。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不存在或调用者不是成员
     */
    List<KbMemberView> list(Long userId, Long kbId);

    /**
     * 添加成员。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不可访问 / 目标用户不存在；
     *         FORBIDDEN(403) 调用者不是 OWNER；
     *         CONFLICT(409) 目标用户已被禁用，或已经是该库成员
     */
    KbMemberView add(Long userId, Long kbId, KbMemberAddRequest request);

    /**
     * 修改成员角色。把角色改成与当前相同视为幂等，直接返回当前状态。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不可访问 / 目标用户不是该库成员；
     *         FORBIDDEN(403) 调用者不是 OWNER；
     *         CONFLICT(409) 该变更是把最后一个 OWNER 降级
     */
    KbMemberView updateRole(Long userId, Long kbId, Long targetUserId, KbMemberUpdateRequest request);

    /**
     * 移除成员。移除自己（主动退出）是允许的，前提是库内还有其他 OWNER。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不可访问 / 目标用户不是该库成员；
     *         FORBIDDEN(403) 调用者不是 OWNER；
     *         CONFLICT(409) 目标是最后一个 OWNER
     */
    void remove(Long userId, Long kbId, Long targetUserId);
}
