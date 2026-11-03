package com.knowledgehub.retrieval.index.es;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch._types.aggregations.Aggregate;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.knowledgehub.retrieval.RetrievalException;
import com.knowledgehub.retrieval.config.RetrievalProperties;
import com.knowledgehub.retrieval.index.ChunkIndexStore;
import com.knowledgehub.retrieval.index.IndexedChunk;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Elasticsearch 版的索引存储实现（BM25 + dense_vector 在同一个索引里）。
 *
 * 为什么读写都在同一个索引、而不是"全文索引 + 向量索引"两个：
 *   两个索引就得在应用层做 join（按 chunk_id 对齐），而 join 的前提是两边文档集合完全一致；
 *   一旦一边写入成功一边失败，就会出现"只在全文索引里存在的 chunk"，
 *   检索结果里出现空内容或空向量。单索引下一个 chunk 就是一条 ES 文档，
 *   BM25 字段与 vector 字段天然原子共存，不存在对齐问题。
 *
 * 为什么写入后 refresh=WAIT_FOR：
 *   ES 默认 refresh_interval=1s，写入后 1 秒内检索不到。用户上传完文档立刻提问，
 *   就是典型的"刚传的查不到"。WAIT_FOR 让本次写请求等到下一个 refresh 周期结束，
 *   写完即查得到，代价是该请求最多多等 1 秒（只影响索引链路，不影响用户接口的响应时间）。
 *   替代方案是每次写完主动 POST /_refresh：多一次往返，而且会打断 ES 的批量刷新节奏。
 *
 * 第 8 周新增：写入带外部版本号（ExternalGte）。
 *   为什么用 external 而不是 internal：internal 版本号由 ES 自己维护（每次写入 +1），
 *   它的"新旧"取决于写入顺序，正好是我们要摆脱的东西——旧任务后到，internal 版本反而更高。
 *   external 版本号由我们提供（就是 doc_version），语义是"内容的新旧"，
 *   于是 ES 能独立地拒绝"版本 1 覆盖版本 2"这种写入，即使应用层判断被绕过。
 */
public class ElasticsearchChunkIndexStore implements ChunkIndexStore {

    private static final Logger log = LoggerFactory.getLogger(ElasticsearchChunkIndexStore.class);

    /** 检索时排除的字段：向量体积大且检索侧完全用不到（见 EsChunkDocument.vector 的注释）。 */
    private static final String VECTOR_FIELD = "vector";

    /**
     * ES 在外部版本号不满足时的错误类型。
     *
     * 这不是故障，是"这条写入已经过期"的正常信号（相当于数据库里 UPDATE ... WHERE version > x
     * 命中 0 行）。bulk 里出现它必须跳过，否则一次正常的过期丢弃会被当成写入失败，
     * 触发任务重试，重试又失败，最后进死信——把正常情况下的一次跳过放大成一条告警。
     */
    private static final String VERSION_CONFLICT = "version_conflict_engine_exception";

    private final ElasticsearchClient client;

    private final RetrievalProperties properties;

    public ElasticsearchChunkIndexStore(ElasticsearchClient client, RetrievalProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public void saveAll(List<IndexedChunk> chunks, List<float[]> vectors) {
        if (chunks.size() != vectors.size()) {
            throw new IllegalArgumentException(
                    "chunk/vector size mismatch: chunks=" + chunks.size() + ", vectors=" + vectors.size());
        }
        if (chunks.isEmpty()) {
            return;
        }

        BulkRequest.Builder bulk = new BulkRequest.Builder();
        for (int i = 0; i < chunks.size(); i++) {
            IndexedChunk chunk = chunks.get(i);
            float[] vector = vectors.get(i);
            bulk.operations(op -> op.index(idx -> idx
                    .index(properties.getIndexName())
                    // _id 用 chunkId：同一个 chunk 重复写入是覆盖而不是新增，天然幂等。
                    .id(String.valueOf(chunk.chunkId()))
                    // 外部版本号 + gte：允许"同版本重写"（重试场景），拒绝"低版本覆盖高版本"。
                    // 用 gte 而不是 gt 是因为重试会用同一个 doc_version 再写一遍，
                    // 用 gt 会把重试全部拒掉。
                    .version((long) chunk.documentVersion())
                    .versionType(VersionType.ExternalGte)
                    .document(EsChunkDocument.of(chunk, vector))));
        }
        bulk.refresh(Refresh.WaitFor);

        BulkResponse response;
        try {
            response = client.bulk(bulk.build());
        } catch (IOException e) {
            throw new RetrievalException("failed to bulk index chunks: count=" + chunks.size(), e);
        }

        if (response.errors()) {
            long conflicts = 0;
            String firstError = null;
            for (BulkResponseItem item : response.items()) {
                if (item.error() == null) {
                    continue;
                }
                if (VERSION_CONFLICT.equals(item.error().type())) {
                    conflicts++;
                    continue;
                }
                if (firstError == null) {
                    firstError = item.error().type() + ": " + item.error().reason();
                }
            }

            if (firstError != null) {
                // 只报第一条真正失败的原因：bulk 里 100 条全失败时逐条记录会把日志打爆，
                // 而第一条通常就能说明问题（mapping 冲突、维度不匹配、字段类型错）。
                throw new RetrievalException(
                        "bulk index partially failed: total=" + chunks.size()
                                + ", conflicts=" + conflicts + ", firstError=" + firstError);
            }

            // 走到这里说明"失败"全是版本冲突，即所有条目都已被更新版本占据
            log.info("all bulk items rejected as stale: documentId={}, conflicts={}",
                    chunks.get(0).documentId(), conflicts);
            return;
        }
        log.info("chunks indexed: documentId={}, version={}, count={}",
                chunks.get(0).documentId(), chunks.get(0).documentVersion(), chunks.size());
    }

    @Override
    public void deleteByDocumentId(long documentId) {
        try {
            // refresh(true)：删除后立即生效，避免"文档删了但还能被检索到"的窗口。
            // 删除是低频操作，多等一次刷新的成本可以接受；漏删的后果（越权可见已删内容）
            // 则严重得多。
            client.deleteByQuery(d -> d
                    .index(properties.getIndexName())
                    .query(q -> q.term(t -> t.field("document_id").value(documentId)))
                    .refresh(true));
        } catch (IOException e) {
            throw new RetrievalException("failed to delete index docs: documentId=" + documentId, e);
        }
        log.info("index docs deleted: documentId={}", documentId);
    }

    @Override
    public void deleteByDocumentIdOlderThan(long documentId, int version) {
        try {
            client.deleteByQuery(d -> d
                    .index(properties.getIndexName())
                    .query(q -> q.bool(b -> b
                            .filter(f -> f.term(t -> t.field("document_id").value(documentId)))
                            .filter(f -> f.range(r -> r.number(n -> n
                                    .field("document_version")
                                    .lt((double) version))))))
                    // 这里必须立刻刷新：紧接着就要写入新版本，
                    // 如果删除还在 refresh 窗口里，写入后立刻检索可能同时看到新旧两份，
                    // 表现为"重建索引后同一段内容出现两次"。
                    .refresh(true));
        } catch (IOException e) {
            throw new RetrievalException(
                    "failed to delete stale index docs: documentId=" + documentId
                            + ", version=" + version, e);
        }
        log.info("stale index docs deleted: documentId={}, beforeVersion={}", documentId, version);
    }

    @Override
    public int maxIndexedVersion(long documentId) {
        SearchResponse<Void> response;
        try {
            response = client.search(s -> s
                    .index(properties.getIndexName())
                    // size=0：只要聚合结果，不要命中文档。避免把 chunk 正文和向量白拉一遍。
                    .size(0)
                    .query(q -> q.term(t -> t.field("document_id").value(documentId)))
                    .aggregations("max_version", a -> a.max(m -> m.field("document_version"))),
                    Void.class);
        } catch (IOException e) {
            throw new RetrievalException(
                    "failed to query max indexed version: documentId=" + documentId, e);
        }

        Aggregate aggregate = response.aggregations().get("max_version");
        if (aggregate == null || aggregate.max() == null) {
            return 0;
        }
        double value = aggregate.max().value();
        // 没有匹配文档时 ES 返回 null，客户端转成 NaN。
        // 这里必须显式处理：直接 (int) NaN 会得到 0 之外的值，判断就错了。
        if (Double.isNaN(value)) {
            return 0;
        }
        return (int) value;
    }

    @Override
    public List<SearchHit> keywordSearch(SearchQuery query) {
        SearchResponse<EsChunkDocument> response;
        try {
            response = client.search(s -> s
                    .index(properties.getIndexName())
                    .size(query.candidateSize())
                    .query(EsQueries.keywordQuery(query))
                    .source(src -> src.filter(f -> f.excludes(VECTOR_FIELD))),
                    EsChunkDocument.class);
        } catch (IOException e) {
            throw new RetrievalException("keyword search failed: kbIds=" + query.kbIds(), e);
        }
        return toHits(response);
    }

    @Override
    public List<SearchHit> vectorSearch(SearchQuery query, float[] queryVector) {
        int numCandidates = query.candidateSize() * properties.getSearch().getNumCandidatesMultiplier();

        SearchResponse<EsChunkDocument> response;
        try {
            response = client.search(s -> s
                    .index(properties.getIndexName())
                    .size(query.candidateSize())
                    .knn(EsQueries.knn(query, queryVector, numCandidates))
                    .source(src -> src.filter(f -> f.excludes(VECTOR_FIELD))),
                    EsChunkDocument.class);
        } catch (IOException e) {
            throw new RetrievalException("vector search failed: kbIds=" + query.kbIds(), e);
        }
        return toHits(response);
    }

    /**
     * ES 的 hit 转成业务侧的 SearchHit。
     *
     * 为什么 score 可能为 null 而这里统一成 0：用 sort 或某些聚合场景 ES 不返回 _score。
     * 本周的两种查询都会返回分数，但把 null 处理掉能让上层不必写三目运算。
     */
    private static List<SearchHit> toHits(SearchResponse<EsChunkDocument> response) {
        List<SearchHit> hits = new ArrayList<>(response.hits().hits().size());
        for (Hit<EsChunkDocument> hit : response.hits().hits()) {
            EsChunkDocument doc = hit.source();
            if (doc == null) {
                // 理论上不会发生（我们没关 _source），但一旦发生，用 null 构造 SearchHit
                // 会在下游 NPE，且堆栈指向很远的地方。这里直接跳过并留日志更好查。
                log.warn("es hit without source, skipped: id={}", hit.id());
                continue;
            }
            hits.add(new SearchHit(
                    doc.chunkId(),
                    doc.documentId(),
                    doc.kbId(),
                    doc.documentName(),
                    doc.chunkIndex(),
                    doc.content(),
                    doc.pageStart(),
                    doc.pageEnd(),
                    hit.score() == null ? 0.0 : hit.score()));
        }
        return hits;
    }
}
