package com.knowledgehub.knowledge.dto;

import java.time.LocalDateTime;

/**
 * 知识库成员对外视图。
 *
 * 为什么用 userId 作为成员的对外标识，而不是 kb_members.id：
 *   对客户端来说"这个库里的这个人"唯一可解释的标识就是 userId。
 *   暴露成员行主键等于多给一个内部编号，而它在任何接口里都用不上，
 *   却会让"移除成员"这类写操作变成"按一个客户端无法自行推导的 id 操作"。
 *
 * self 为什么由服务端算好：
 *   前端要决定"移除"按钮对哪一行不可点（不能移除自己这件事在服务端也有校验，
 *   这里是让按钮的可用状态与真实规则一致，而不是靠前端再拼一次登录用户 id）。
 *   与 KbView.myRole 同一条思路：能由服务端顺手算出的判断，不要散到前端各页面。
 */
public record KbMemberView(
        Long userId,
        String username,
        String displayName,
        String role,
        boolean self,
        LocalDateTime joinedAt) {

    public static KbMemberView from(KbMemberRow row, Long operatorId) {
        return new KbMemberView(
                row.getUserId(),
                row.getUsername(),
                row.getDisplayName(),
                row.getRole(),
                row.getUserId() != null && row.getUserId().equals(operatorId),
                row.getJoinedAt());
    }
}
