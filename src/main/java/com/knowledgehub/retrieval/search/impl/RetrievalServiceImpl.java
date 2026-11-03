package com.knowledgehub.retrieval.search.impl;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.retrieval.config.RetrievalProperties;
import com.knowledgehub.retrieval.dto.RetrievalQuery;
import com.knowledgehub.retrieval.embedding.EmbeddingProvider;
import com.knowledgehub.retrieval.index.ChunkIndexStore;
import com.knowledgehub.retrieval.search.RetrievalService;
import com.knowledgehub.retrieval.search.RrfFusion;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchQuery;
import com.knowledgehub.retrieval.search.SearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 检索编排：解析权限 → 按模式分发 → （HYBRID 时）RRF 融合。
 *
 * 三种模式的执行路径：
 *   KEYWORD：一路 BM25，直接返回。
 *   VECTOR ：先算查询向量，再走 kNN。
 *   HYBRID ：两路都跑，RRF 融合。
 *
 * 为什么 HYBRID 是顺序调用两路，而不是并行：
 *   "并行"在这里能省的是 max(t1, t2) 而不是 t1 + t2，而两路查询的延迟都在几十毫秒量级，
 *   并行带来的收益远小于它引入的复杂度（线程池、异常聚合、上下文传递）。
 *   真要优化延迟，正确的位置是第 11 周给检索加缓存，而不是把两路查询塞进两个线程。
 *   这个取舍要在面试里主动说清楚，否则会被当成"没想到可以并行"。
 */
@Service
public class RetrievalServiceImpl implements RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalServiceImpl.class);

    private final KbAccessGuard kbAccessGuard;

    private final ChunkIndexStore chunkIndexStore;

    private final EmbeddingProvider embeddingProvider;

    private final RetrievalProperties properties;

    public RetrievalServiceImpl(
            KbAccessGuard kbAccessGuard,
            ChunkIndexStore chunkIndexStore,
            EmbeddingProvider embeddingProvider,
            RetrievalProperties properties) {
        this.kbAccessGuard = kbAccessGuard;
        this.chunkIndexStore = chunkIndexStore;
        this.embeddingProvider = embeddingProvider;
        this.properties = properties;
    }

    @Override
    public SearchResult search(Long userId, RetrievalQuery request) {
        long start = System.currentTimeMillis();

        SearchMode mode = SearchMode.parse(request.mode());
        int topK = normalizeTopK(request.topK());

        // 权限解析：userId → 可访问的 kbId 列表。
        // 这一步在发出任何查询之前完成，是"权限过滤写在查询层"的前提。
        List<Long> kbIds = kbAccessGuard.listAccessibleKbIds(userId);
        if (kbIds.isEmpty()) {
            // 一个库都访问不了：直接返回空，连 ES 都不碰。
            // 如果放行给索引层，它会用一个空 terms 条件去查——那是最危险的写法，
            // 一旦条件构造有误就变成"匹配所有文档"。
            log.debug("no accessible kb, skip retrieval: userId={}", userId);
            return SearchResult.empty(mode);
        }

        String text = request.text().trim();
        SearchQuery query = new SearchQuery(userId, kbIds, text, mode, topK);

        return switch (mode) {
            case KEYWORD -> keywordOnly(query, start);
            case VECTOR -> vectorOnly(query, start);
            case HYBRID -> hybrid(query, start);
        };
    }

    private SearchResult keywordOnly(SearchQuery query, long start) {
        List<SearchHit> hits = chunkIndexStore.keywordSearch(query);
        log.debug("keyword search done: userId={}, kbCount={}, hits={}",
                query.userId(), query.kbIds().size(), hits.size());
        return new SearchResult(
                SearchMode.KEYWORD,
                RrfFusion.single(hits, query.topK()),
                hits.size(),
                0,
                System.currentTimeMillis() - start);
    }

    private SearchResult vectorOnly(SearchQuery query, long start) {
        float[] queryVector = embeddingProvider.embed(query.text());
        List<SearchHit> hits = chunkIndexStore.vectorSearch(query, queryVector);
        log.debug("vector search done: userId={}, kbCount={}, hits={}, model={}",
                query.userId(), query.kbIds().size(), hits.size(), embeddingProvider.modelId());
        return new SearchResult(
                SearchMode.VECTOR,
                RrfFusion.single(hits, query.topK()),
                0,
                hits.size(),
                System.currentTimeMillis() - start);
    }

    private SearchResult hybrid(SearchQuery query, long start) {
        List<SearchHit> keywordHits = chunkIndexStore.keywordSearch(query);

        float[] queryVector = embeddingProvider.embed(query.text());
        List<SearchHit> vectorHits = chunkIndexStore.vectorSearch(query, queryVector);

        List<SearchHit> fused = RrfFusion.fuse(
                keywordHits, vectorHits, properties.getSearch().getRrfK(), query.topK());

        log.debug("hybrid search done: userId={}, kbCount={}, keywordHits={}, vectorHits={}, fused={}",
                query.userId(), query.kbIds().size(),
                keywordHits.size(), vectorHits.size(), fused.size());

        return new SearchResult(
                SearchMode.HYBRID,
                fused,
                keywordHits.size(),
                vectorHits.size(),
                System.currentTimeMillis() - start);
    }

    /**
     * topK 归一化：null 取默认值，越界截断。
     *
     * 为什么不直接拒绝越界值（比如 topK=10000 就 400）：
     *   调用方（尤其是第 9 周的 RAG 链路）可能按"模型上下文能塞多少"动态算 topK，
     *   上限变化是正常的。直接 400 会逼着每个调用方都去读配置里的上限值。
     *   静默截断的代价是"我以为取了 100 条，其实只有 50 条"——所以要在
     *   第 7 节的验收清单里明确写出这个行为，并且日志里带实际生效值。
     */
    private int normalizeTopK(Integer requested) {
        int maxTopK = properties.getSearch().getMaxTopK();
        if (requested == null) {
            return Math.min(properties.getSearch().getDefaultTopK(), maxTopK);
        }
        if (requested < 1) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "topK must be >= 1: " + requested);
        }
        if (requested > maxTopK) {
            log.debug("topK truncated: requested={}, max={}", requested, maxTopK);
            return maxTopK;
        }
        return requested;
    }
}
