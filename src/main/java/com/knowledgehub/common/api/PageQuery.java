package com.knowledgehub.common.api;

/**
 * 分页 + 排序的公共入参。
 *
 * 为什么把分页参数做成基类而不是每个接口各写一遍：
 *   分页参数一旦散落，就会出现"这个接口 size 上限 100、那个接口没上限"的混乱；
 *   收敛成一个基类后，clamp 规则只有一处，新增列表接口继承它就自动获得一致行为。
 *
 * 为什么 size 超限时静默截断，而不是返回 400：
 *   分页参数是无害参数——截断后用户看到的是一页 100 条而不是他要求的 10000 条，
 *   功能仍然正确，只是少。若改成报错，前端把 size 写成 0 或负数就会整页白屏。
 *   对比之下 sortBy 非法必须报 400（见 SortResolver），因为它会被拼进 SQL 的 ORDER BY。
 *
 * 为什么字段用包装类型 Integer：表单没传时 Spring 不会调 setter，此时需要区分
 *   "没传" 和 "传了 0"。用 int 的话默认值就是 0，无法判断。
 */
public class PageQuery {

    /** 默认第 1 页。页码从 1 开始，不是从 0，与前端分页组件一致。 */
    public static final int DEFAULT_PAGE = 1;

    /** 默认每页 20 条：屏幕一屏能看完，又不至于每翻页都发一次请求。 */
    public static final int DEFAULT_SIZE = 20;

    /**
     * 单页上限 100。
     * 不设上限意味着一行 size=100000 就能让 MySQL 做一次全表排序并把结果全塞进内存，
     * 单个请求即可拖慢整个实例，是典型的"低门槛 DoS"。
     */
    public static final int MAX_SIZE = 100;

    /**
     * 页码上限 10000。
     * 即使每页 20 条，第 10001 页也意味着 OFFSET 200000，深分页下 MySQL 要扫描并丢弃
     * 前 20 万行。真正的解法是改成"按上次最后一条的 id 翻页"（游标分页），
     * 本周先设上限把风险挡住，游标分页放到第 11 周压测后再定。
     */
    public static final int MAX_PAGE = 10000;

    private Integer page = DEFAULT_PAGE;

    private Integer size = DEFAULT_SIZE;

    /** 排序字段，取值为各模块排序枚举的枚举名，例如 created_at、name。 */
    private String sortBy;

    /** 排序方向：asc / desc，不传按 desc（列表默认"新的在前"）。 */
    private String order;

    /**
     * 归一化后的页码：null、0、负数一律回落到默认值，超过上限则截断。
     */
    public int resolvePage() {
        if (page == null || page < 1) {
            return DEFAULT_PAGE;
        }
        return Math.min(page, MAX_PAGE);
    }

    /**
     * 归一化后的每页条数：null、0、负数回落到默认值，超过上限则截断。
     */
    public int resolveSize() {
        if (size == null || size < 1) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }

    public Integer getPage() {
        return page;
    }

    public void setPage(Integer page) {
        this.page = page;
    }

    public Integer getSize() {
        return size;
    }

    public void setSize(Integer size) {
        this.size = size;
    }

    public String getSortBy() {
        return sortBy;
    }

    public void setSortBy(String sortBy) {
        this.sortBy = sortBy;
    }

    public String getOrder() {
        return order;
    }

    public void setOrder(String order) {
        this.order = order;
    }
}
