package com.knowledgehub.retrieval.index.es;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.KnnSearch;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import com.knowledgehub.retrieval.search.SearchQuery;

import java.util.ArrayList;
import java.util.List;

/**
 * 把检索条件翻译成 ES 查询 DSL 的纯函数集合。
 *
 * 为什么要把这段逻辑抽成独立的静态工具，而不是写在 ElasticsearchChunkIndexStore 里：
 *   本机没有 Docker，ES 的真实行为无法在自动化测试里验证（项目测试策略已定）。
 *   但"权限过滤有没有真的写进 filter""kNN 的 num_candidates 有没有算对"
 *   这类问题恰恰是**安全与正确性**的核心，不能靠"我看了代码觉得对"。
 *   把这些构造逻辑变成纯函数后，测试可以直接把生成的 Query 序列化成 JSON 做断言
 *   （见 EsQueriesTest），不连 ES 也能守住这条线。
 *
 * 为什么权限过滤放在 filter 而不是 must：
 *   1) filter 不参与打分，省掉每个候选的分数计算；
 *   2) filter 的结果会被 ES 缓存（filter cache），同一个用户连续提问时第二次直接命中缓存；
 *   3) 语义上"有权访问"是布尔条件，不是相关性——放 must 会让它影响排序，这是错的。
 *
 * 更重要的一点：这是"召回前过滤"，不是"召回后过滤"。
 *   如果先按相似度取 topK、再在应用层筛掉无权访问的，那么前 10 条里有 9 条是别人的文档时，
 *   用户就只看到 1 条结果——topK 名额被越权内容吃掉了。
 *   写进 filter 后，ES 只在有权访问的文档集合里选 topK，名额不会被占。
 */
public final class EsQueries {

    /** 关键词字段权重：文档名命中的价值高于正文命中（标题往往就是答案的关键词）。 */
    private static final String CONTENT_FIELD = "content";

    private static final String DOCUMENT_NAME_FIELD = "document_name^2";

    private EsQueries() {
    }

    /**
     * 权限过滤条件：kb_id ∈ 本次请求允许的知识库。
     *
     * 为什么 kbIds 为空时直接抛异常而不是生成"匹配所有"的条件：
     *   空列表意味着"这个用户一个库都访问不了"，正确行为是**返回空结果、根本不查 ES**。
     *   如果这里生成一个 terms 空数组，ES 的行为是"匹配 0 条"（侥幸正确），
     *   但换个写法（比如误用 must_not）就会变成"匹配所有"，是彻底的越权。
     *   让它在源头炸掉，调用方就必须在 Service 层处理空列表这条路径。
     */
    public static Query permissionFilter(SearchQuery query) {
        if (query.kbIds().isEmpty()) {
            throw new IllegalArgumentException(
                    "kbIds must not be empty: an empty filter would either match nothing or everything");
        }
        List<FieldValue> values = new ArrayList<>(query.kbIds().size());
        for (Long kbId : query.kbIds()) {
            values.add(FieldValue.of(kbId));
        }
        return Query.of(q -> q.terms(t -> t.field("kb_id").terms(tv -> tv.value(values))));
    }

    /**
     * BM25 关键词查询：权限过滤走 filter，正文/文档名走 must。
     */
    public static Query keywordQuery(SearchQuery query) {
        return Query.of(q -> q.bool(b -> b
                .filter(permissionFilter(query))
                .must(m -> m.multiMatch(mm -> mm
                        .query(query.text())
                        .fields(CONTENT_FIELD, DOCUMENT_NAME_FIELD)
                        // best_fields：取单个字段的最高分，而不是跨字段累加。
                        // 累加（most_fields）会让"正文命中一半 + 标题命中一半"的文档
                        // 分数虚高，而它其实两个字段都不算强命中。
                        .type(TextQueryType.BestFields)))));
    }

    /**
     * kNN 向量检索（ES 8 的 top-level knn 段，不是 query 里的 knn）。
     *
     * @param numCandidates HNSW 图上先取的候选数。必须 >= k，
     *                      否则 ES 会报 "num_candidates must be >= k"。
     */
    public static KnnSearch knn(SearchQuery query, float[] queryVector, int numCandidates) {
        List<Float> vector = new ArrayList<>(queryVector.length);
        for (float v : queryVector) {
            vector.add(v);
        }
        int k = query.candidateSize();
        int candidates = Math.max(numCandidates, k);

        return KnnSearch.of(b -> b
                .field("vector")
                .queryVector(vector)
                .k(k)
                .numCandidates(candidates)
                .filter(permissionFilter(query)));
    }
}
