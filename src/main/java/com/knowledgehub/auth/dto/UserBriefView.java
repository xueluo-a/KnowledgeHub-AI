package com.knowledgehub.auth.dto;

import com.knowledgehub.auth.entity.User;

/**
 * 用户精简视图，只用于"选人"这类场景（当前唯一使用者：给知识库加成员）。
 *
 * 为什么不直接复用 {@link UserView}：
 *   UserView 带 email。搜索接口会被任何登录用户反复调用，返回字段越多泄露面越大——
 *   "同一组织里知道同事是谁"是合理的，"批量拿到全员邮箱"就不是了。
 *   这里只留三项：id 用来定位（加成员时提交的就是它），username 用来精确辨认，
 *   displayName 用来在界面上显示成人名。
 *
 * 为什么不返回 status：
 *   搜索接口只返回可用用户（status=1 已在 SQL 里过滤），返回一个恒为 1 的字段
 *   只会让前端误以为需要处理"已禁用"这种情况。
 */
public record UserBriefView(
        Long id,
        String username,
        String displayName) {

    public static UserBriefView from(User user) {
        return new UserBriefView(
                user.getId(),
                user.getUsername(),
                user.getDisplayName());
    }
}
