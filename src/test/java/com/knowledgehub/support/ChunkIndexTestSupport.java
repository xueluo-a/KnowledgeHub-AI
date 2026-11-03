package com.knowledgehub.support;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Refresh;
import com.knowledgehub.retrieval.config.RetrievalProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 检索索引的测试观察工具（第 8 周新增）。
 *
 * 为什么需要它：第 7 周的测试用 InMemoryChunkIndexStore 观察"索引里到底有几条"，
 * 但那份内存实现是第二套检索行为（没有 BM25、没有 IK、向量暴力遍历），
 * 它通过只说明"我自己的实现逻辑自洽"，不说明 ES 行为正确。
 * 第 8 周删掉内存后端之后，观察手段改成直接查真实索引。
 *
 * 为什么查 count 而不是查 _search 的 hits.length：
 *   count 走的是同一套 filter，但不需要取 _source、不需要打分，最快。
 *   测试里频繁调用它做断言，速度是实际考虑。
 */
@Component
public class ChunkIndexTestSupport {

    private final ElasticsearchClient client;

    private final RetrievalProperties properties;

    public ChunkIndexTestSupport(ElasticsearchClient client, RetrievalProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    /**
     * 清空整个索引里的文档。
     *
     * 为什么不删索引再重建：删索引会连 mapping 一起丢掉，
     * 下一个用例的第一次写入就会撞上"索引不存在"（除非重新跑 initializer）。
     * 只清文档，mapping 保持不变，这是最快也最稳的做法。
     */
    public void clearIndex() {
        try {
            client.deleteByQuery(d -> d
                    .index(properties.getIndexName())
                    .query(q -> q.matchAll(m -> m))
                    .refresh(true));
        } catch (IOException e) {
            throw new IllegalStateException("failed to clear chunk index", e);
        }
    }

    /** 索引里的文档总数。 */
    public long countAll() {
        return count(null);
    }

    /** 某文档在索引里的 chunk 条数。 */
    public long countByDocument(long documentId) {
        return count(documentId);
    }

    private long count(Long documentId) {
        try {
            var response = client.count(c -> {
                c.index(properties.getIndexName());
                if (documentId != null) {
                    c.query(q -> q.term(t -> t.field("document_id").value(documentId)));
                }
                return c;
            });
            return response.count();
        } catch (IOException e) {
            throw new IllegalStateException("failed to count chunk docs", e);
        }
    }

    /** 强制刷新，保证紧接着的查询能看到刚才的写入。 */
    public void refresh() {
        try {
            client.indices().refresh(r -> r.index(properties.getIndexName()));
        } catch (IOException e) {
            throw new IllegalStateException("failed to refresh chunk index", e);
        }
    }

    /** 供需要直接操作的用例使用（比如断言 mapping 里的字段类型）。 */
    public ElasticsearchClient client() {
        return client;
    }

    /** 索引名，测试里拼断言消息时用。 */
    public String indexName() {
        return properties.getIndexName();
    }

    /** 显式刷新常量，避免测试里出现魔法字符串。 */
    public static Refresh waitForRefresh() {
        return Refresh.WaitFor;
    }
}
