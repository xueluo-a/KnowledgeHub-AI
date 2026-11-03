package com.knowledgehub.retrieval.index;

import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchQuery;

import java.util.List;

/**
 * 索引存储介质的边界（当前唯一实现：Elasticsearch）。
 *
 * 为什么把"存储介质"和"业务编排"分成两个接口（ChunkIndexStore 与 ChunkIndexService）：
 *   业务编排要回答"读哪些 chunk、向量怎么算、旧数据怎么清"；存储介质只回答
 *   "这些文档怎么落地、这些条件怎么变成一次查询"。
 *   混在一起的话，任何涉及业务规则的改动都只能在"完整链路"上验证。
 *   分开之后，像 EsQueries 这种"查询条件怎么拼"的纯逻辑可以单测，
 *   而"重解析时旧索引清了没有"这类事实仍必须对着真实 ES 验证——
 *   第 8 周删掉了内存替身，测试直接连 Testcontainers 起的 ES。
 *
 * 为什么接口里没有 userId，只有 SearchQuery.kbIds：
 *   权限翻译必须在 Service 层一次完成（见 SearchQuery 的注释）。store 实现只负责
 *   把 kbIds 拼进 filter，它没有能力"忘记鉴权"。
 */
public interface ChunkIndexStore {

    /**
     * 覆盖式写入某文档的全部 chunk。
     *
     * 调用方（ChunkIndexService）保证：写之前已经 deleteByDocumentId。
     * 本方法不再自己删，避免"删两次"这种隐藏副作用——删除是编排层的决定。
     *
     * @param chunks  待写入的 chunk，顺序即原文顺序
     * @param vectors 与 chunks 一一对应的向量，长度必须相等
     */
    void saveAll(List<IndexedChunk> chunks, List<float[]> vectors);

    /**
     * 删除某文档在索引里的全部 chunk。
     *
     * 为什么按 documentId 而不是按 chunkId 逐个删：
     *   重解析会换一批 chunk（chunk_index 相同但 id 不同），按 id 删需要先知道旧 id 列表，
     *   多一次查询且中间状态更复杂。按 documentId 一次性清空是最简单的幂等做法。
     */
    void deleteByDocumentId(long documentId);

    /**
     * 只删除"比指定版本更旧"的 chunk（第 8 周新增）。
     *
     * 为什么不直接用 deleteByDocumentId 清干净再写：
     *   重建索引时可能有两条任务交错执行（旧版本 A 还在算向量，新版本 B 已经开始写）。
     *   如果 B 用"全删再写"，A 随后写入的旧内容就会覆盖 B 的结果；
     *   如果 A 用"全删再写"，它会把 B 刚写好的新版本一起删掉。
     *   按版本条件删除，让"删"这个动作有方向性：只清比自己旧的，不动比自己新的。
     *
     * 覆盖不到的情况（诚实记录）：旧版本 A 的 chunk id 与新版本 B 完全不同，
     * 所以 A 写入时并不会"覆盖" B 已写的行，而是新增一批旧版本行。
     * 这批残留行由 ES 的外部版本号（ExternalGte）拒绝写入；万一被写入，
     * 下一次重建会按版本条件把它们清掉。两道防线各挡一段，见 ElasticsearchChunkIndexStore。
     */
    void deleteByDocumentIdOlderThan(long documentId, int version);

    /**
     * 查询某文档在索引里的最大版本号（第 8 周新增）。
     *
     * 返回 0 表示"索引里没有这个文档的任何 chunk"（从未索引，或已被清理），
     * 此时任何版本都可以写入——所以调用方的判断是 incoming < indexed 才丢弃，
     * 而不是 incoming != indexed。
     *
     * 代价：每次索引多一次 ES 往返（一次 size=0 的聚合查询，走倒排索引，毫秒级）。
     * 换来的是"能省掉一整个过时任务的向量计算"——embedding 是按 token 计费的，
     * 一次 200 个 chunk 的文档白算一遍，比一次聚合查询贵得多。
     */
    int maxIndexedVersion(long documentId);

    /**
     * BM25 全文检索。权限过滤（kbIds）写在查询的 filter 里，不是召回后再过滤。
     */
    List<SearchHit> keywordSearch(SearchQuery query);

    /**
     * kNN 向量检索。同样在 filter 里做权限过滤。
     *
     * @param queryVector 查询向量，长度须与索引维度一致
     */
    List<SearchHit> vectorSearch(SearchQuery query, float[] queryVector);
}
