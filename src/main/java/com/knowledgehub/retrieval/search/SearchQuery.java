package com.knowledgehub.retrieval.search;

import java.util.List;

/**
 * 一次检索请求（已通过权限解析之后的形态）。
 *
 * 关键设计：kbIds 是"当前用户有权访问的知识库列表"，由 RetrievalService 在调用
 * 索引层之前算好并传进来。索引层（ChunkIndexStore）拿到的请求里已经不含 userId——
 * 它没有能力、也没有理由再去拼权限条件。
 *
 * 为什么这样切：权限过滤必须写在查询层（ES filter），但如果让每个 store 实现
 * 自己决定"怎么把 userId 翻译成过滤条件"，那么新增一种存储实现（比如第 11 周加缓存层）
 * 就有机会漏掉这一步——而漏掉就是全量越权。把"翻译"收敛到 Service 一次完成，
 * store 只负责"把给定的 kbIds 拼进 filter"，越权在结构上就不可能发生。
 *
 * @param userId 发起者，仅用于日志与审计（不参与过滤构造）
 * @param kbIds  可访问的知识库 id 列表，不允许为空：空列表意味着无权访问任何库，
 *               此时不该发出任何查询（Service 会直接返回空结果）
 * @param text   查询文本
 * @param mode   检索模式
 * @param topK   期望返回条数（已归一化到 [1, maxTopK]）
 */
public record SearchQuery(
        Long userId,
        List<Long> kbIds,
        String text,
        SearchMode mode,
        int topK) {

    public SearchQuery {
        if (kbIds == null) {
            throw new IllegalArgumentException("kbIds must not be null");
        }
        // 防御性拷贝：record 的列表字段默认是不可变的引用，但调用方传进来的可能是
        // 一个还会被修改的 ArrayList。拷贝一次，杜绝"查询发出后过滤条件被改了"。
        kbIds = List.copyOf(kbIds);
    }

    /**
     * HYBRID 模式下每一路的候选条数。
     *
     * 为什么取 topK 的两倍而不是 topK：两路结果往往高度重叠，
     * 如果各只取 topK 条，融合后很可能不足 topK 条（去重后剩余更少）。
     * 取两倍能保证"融合后至少能凑够 topK"，同时不会把候选集放大到影响延迟。
     */
    public int candidateSize() {
        return mode == SearchMode.HYBRID ? topK * 2 : topK;
    }
}
