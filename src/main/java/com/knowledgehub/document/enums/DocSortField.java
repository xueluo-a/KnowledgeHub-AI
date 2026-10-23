package com.knowledgehub.document.enums;

import com.knowledgehub.common.api.SortableColumn;

/**
 * 文档列表允许的排序字段白名单。
 *
 * 列名带 d. 前缀的原因同 KbSortField：文档列表查询里表别名是 d。
 *
 * 为什么提供 status 排序：
 *   运维视角下"把失败的排前面"是高频动作（先看 FAILED 的一批）。
 *   status 是 VARCHAR，排序按字典序（DELETED &lt; DELETING &lt; FAILED &lt; INDEXING …），
 *   语义上不是"业务优先级"，所以它只在需要时用，默认排序仍是 created_at。
 */
public enum DocSortField implements SortableColumn {

    CREATED_AT("d.created_at"),

    UPDATED_AT("d.updated_at"),

    NAME("d.name"),

    STATUS("d.status");

    private final String column;

    DocSortField(String column) {
        this.column = column;
    }

    @Override
    public String column() {
        return column;
    }
}
