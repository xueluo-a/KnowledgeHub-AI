package com.knowledgehub.common.api;

import java.util.List;

/**
 * 统一分页响应体。
 *
 * 为什么响应里同时返回 page / size / totalPages：
 *   只给 total 也能算，但每个前端页面都要自己算一遍，算法还可能不一致
 *   （比如 total=0 时 totalPages 该是 0 还是 1）。放在服务端算，只有一处定义。
 *
 * 为什么 totalPages 用 ceil 而不是 (total / size)：
 *   total=21、size=20 时整除得 1，前端只渲染 1 页，第 21 条永远翻不到。
 *
 * 为什么这个类不依赖 MyBatis-Plus 的 IPage：
 *   common 包只放"协议"，不感知持久层实现。将来换掉 ORM 时 common 一行都不用改。
 *   代价是每个 Service 要把 IPage 的 total/current/size 手动搬进来——
 *   两个参数，换取 common 层零框架依赖，值。
 */
public class PageResult<T> {

    private final List<T> records;

    private final long total;

    private final long page;

    private final long size;

    private final long totalPages;

    public PageResult(List<T> records, long total, long page, long size) {
        this.records = records == null ? List.of() : records;
        this.total = total;
        this.page = page;
        this.size = size;
        this.totalPages = size <= 0 ? 0 : (total + size - 1) / size;
    }

    /**
     * 用查询条件里的归一化页码/条数生成响应，避免出现"请求 size=500，响应里写 size=500
     * 但实际只返回 100 条"的不一致。
     */
    public static <T> PageResult<T> of(List<T> records, long total, PageQuery query) {
        return new PageResult<>(records, total, query.resolvePage(), query.resolveSize());
    }

    public List<T> getRecords() {
        return records;
    }

    public long getTotal() {
        return total;
    }

    public long getPage() {
        return page;
    }

    public long getSize() {
        return size;
    }

    public long getTotalPages() {
        return totalPages;
    }
}
