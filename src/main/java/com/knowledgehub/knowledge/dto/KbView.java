package com.knowledgehub.knowledge.dto;

import java.time.LocalDateTime;

/**
 * 知识库对外视图。
 *
 * 为什么不返回 KnowledgeBase 实体：
 *   实体的 deleted 是内部实现细节（它的值是行 id，暴露出去等于告诉前端主键），
 *   而且表结构演进时直接返回实体等于自动多暴露字段。
 *
 * myRole 为什么由服务端算好返回：
 *   前端要按角色隐藏按钮（VIEWER 不该看到"删除"）。如果前端自己判断，
 *   就要再调一次"我是谁"的接口再和自己比，逻辑点会散在多处；
 *   服务端在查询里已经 JOIN 了 kb_members，顺手带回来零成本。
 */
public record KbView(
        Long id,
        Long ownerId,
        String name,
        String description,
        String myRole,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static KbView from(KbListRow row) {
        return new KbView(
                row.getId(),
                row.getOwnerId(),
                row.getName(),
                row.getDescription(),
                row.getMyRole(),
                row.getCreatedAt(),
                row.getUpdatedAt());
    }

    /**
     * 单条查询走这条路：实体 + 调用方已知的角色（KbAccessGuard 的返回值）。
     */
    public static KbView from(com.knowledgehub.knowledge.entity.KnowledgeBase kb, String myRole) {
        return new KbView(
                kb.getId(),
                kb.getOwnerId(),
                kb.getName(),
                kb.getDescription(),
                myRole,
                kb.getCreatedAt(),
                kb.getUpdatedAt());
    }

    /**
     * 缓存命中走这条路（第 11 周）：缓存快照 + 本次请求现查到的角色。
     *
     * 为什么是两个独立的入参而不是把角色塞进缓存条目：
     *   角色是按 (kbId, userId) 二维确定的，缓存条目是按 kbId 索引的一维对象。
     *   把角色并进缓存只有两种结果——缓存退化成二维（每人一份，命中率崩塌），
     *   或者把别人的角色发给当前用户（越权）。
     *   所以角色永远由 KbAccessGuard 现查，缓存只负责"知识库这一行是什么"。
     */
    public static KbView from(com.knowledgehub.knowledge.cache.KbCacheEntry entry, String myRole) {
        return new KbView(
                entry.id(),
                entry.ownerId(),
                entry.name(),
                entry.description(),
                myRole,
                entry.createdAt(),
                entry.updatedAt());
    }
}
