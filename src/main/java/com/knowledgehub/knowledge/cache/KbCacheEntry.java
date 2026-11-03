package com.knowledgehub.knowledge.cache;

import com.knowledgehub.knowledge.entity.KnowledgeBase;

import java.time.LocalDateTime;

/**
 * 知识库基础信息的缓存快照。
 *
 * 为什么不直接缓存 KnowledgeBase 实体：
 *   实体带着 @TableLogic 的 deleted 字段，而它的值是"该行的 id"（第 3 周的软删除约定）。
 *   把实体塞进缓存等于把一条内部实现细节（删除语义）暴露到缓存层：
 *   缓存里出现 deleted != 0 的行时，没人说得清"这是脏数据"还是"这是一条正常的历史记录"。
 *   快照只保留对外真正需要的字段，缓存里不存在"已删除"这个东西——
 *   已删除就等于不在缓存里。
 *
 * 为什么不缓存 myRole：
 *   KbView 里有 myRole，它是按 (kbId, userId) 二维的。把它放进这个按 kbId 索引的
 *   缓存，要么缓存退化成二维（命中率断崖式下降，每个用户一份），
 *   要么给每个访问者返回别人的角色（越权）。
 *   角色每次请求都走 KbAccessGuard 查一次库：那是一行主键 + 外键的 JOIN，
 *   代价已经很低，而它一旦缓存就是"成员被移除后仍能访问"的窗口——
 *   内容旧了只是显示旧名字，权限旧了就是安全事件。这个取舍在文档第 2 节展开。
 */
public record KbCacheEntry(
        Long id,
        Long ownerId,
        String name,
        String description,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static KbCacheEntry from(KnowledgeBase kb) {
        return new KbCacheEntry(
                kb.getId(),
                kb.getOwnerId(),
                kb.getName(),
                kb.getDescription(),
                kb.getCreatedAt(),
                kb.getUpdatedAt());
    }
}
