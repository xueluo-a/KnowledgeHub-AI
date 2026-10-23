package com.knowledgehub.knowledge.dto;

import com.knowledgehub.common.api.PageQuery;

/**
 * 知识库列表查询参数。
 *
 * keyword 为什么只有"名称模糊匹配"一个维度：
 *   第 3 周的诉求是"能找到自己的库"。名称模糊足够，且能走上 idx 前缀索引的边角。
 *   把 description 也加进 LIKE 会让索引完全失效并拖慢 count 查询，
 *   真正的全文检索第 7 周交给 ES，不在这里造一个半成品。
 */
public class KbQuery extends PageQuery {

    private String keyword;

    public String getKeyword() {
        return keyword;
    }

    public void setKeyword(String keyword) {
        this.keyword = keyword;
    }
}
