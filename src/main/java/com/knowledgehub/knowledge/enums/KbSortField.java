package com.knowledgehub.knowledge.enums;

import com.knowledgehub.common.api.SortableColumn;

/**
 * 知识库列表允许的排序字段白名单。
 *
 * 枚举名就是前端要传的 sortBy 值（大小写不敏感），例如 sortBy=created_at&order=asc。
 *
 * 为什么列名带 kb. 前缀：
 *   列表查询是 knowledge_bases JOIN kb_members，两张表都有 id / created_at，
 *   不带别名时 MySQL 直接报 Column 'created_at' in order clause is ambiguous。
 *
 * 为什么故意不提供按 description 排序：
 *   TEXT/VARCHAR(512) 排序没有索引可用，会退化成 filesort；
 *   而且按简介排序在产品上没有任何意义。白名单的价值不只是防注入，也是挡住这类无效排序。
 */
public enum KbSortField implements SortableColumn {

    CREATED_AT("kb.created_at"),

    UPDATED_AT("kb.updated_at"),

    NAME("kb.name");

    private final String column;

    KbSortField(String column) {
        this.column = column;
    }

    @Override
    public String column() {
        return column;
    }
}
