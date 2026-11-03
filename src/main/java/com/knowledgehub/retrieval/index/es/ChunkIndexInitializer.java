package com.knowledgehub.retrieval.index.es;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.knowledgehub.retrieval.RetrievalException;
import com.knowledgehub.retrieval.config.RetrievalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.io.IOException;
import java.io.StringReader;

/**
 * 启动时确保 chunk 索引存在，且 mapping 包含全部已知字段。
 *
 * 为什么在应用启动时建索引，而不是"第一次写入时让 ES 自动创建"：
 *   ES 有个默认行为 action.auto_create_index=true：往不存在的索引写文档，它会自动建一个。
 *   自建出来的索引没有 IK 分词器、也没有 dense_vector 字段（vector 会被当成普通 float 数组，
 *   或者直接因为 mapping 冲突被拒）。结果是：应用一直"看起来在正常工作"，
 *   直到查询时才发现中文被按单字切、向量检索完全不生效。
 *   显式建好 mapping，把"配置错了"提前到启动阶段暴露。
 *
 * 为什么建失败要让应用启动失败，而不是记个 WARN 继续跑：
 *   索引 mapping 不对时，检索链路整体是坏的（要么召回质量极差，要么向量维度不匹配）。
 *   一个"启动了但检索永远返回垃圾"的服务，比一个"启动失败、明确告诉你 IK 没装"的服务难查得多。
 *
 * 第 8 周新增 put_mapping 分支：
 *   第 7 周这里只有"不存在就建"。第 8 周 mapping 多了 document_version 字段，
 *   如果只建一次，已经在跑的索引永远不会有这个字段——写入时它会被当作未知字段
 *   （ES 默认接受并放到 _source，但不建索引），查询时按它排序/聚合就是空。
 *   所以：索引存在时也要跑一次 putMapping，把缺失的字段补上。
 *   putMapping 只能新增字段、不能改已有字段的类型（改类型要重建索引），
 *   这正好匹配"只加字段"的演进方式。
 *
 * 为什么用 ApplicationRunner 而不是 @PostConstruct：
 *   @PostConstruct 在 Bean 初始化阶段执行，此时整个上下文还没准备好，
 *   一个 IOException 会以 BeanCreationException 的形式抛出来，堆栈里裹着一堆
 *   Spring 内部调用，很难一眼看出"是 ES 没起来"。ApplicationRunner 在上下文就绪后执行，
 *   异常语义清晰得多。
 */
public class ChunkIndexInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ChunkIndexInitializer.class);

    /**
     * 索引定义模板。两个 %s 是分词器名（写入 / 查询），%d 是 dense_vector 维度。
     *
     * 逐项理由：
     *   - number_of_shards=1：单机开发，多分片只增加开销。生产要按数据量另算，但本项目
     *     的定位是单机演示，1 个分片就够了。
     *   - number_of_replicas=0：单节点集群里副本无法分配，集群会一直是 yellow。
     *     设 0 才能看到 green，否则每次健康检查都在报警，真正的故障反而被淹没。
     *   - analyzer=ik_max_word + search_analyzer=ik_smart：索引时用最细粒度切（多切能多召回），
     *     查询时用粗粒度切（少切能少噪声）。这是 IK 官方推荐的组合，反过来会导致
     *     "查询词被切得太碎、命中一堆无关文档"。
     *     两者都来自配置（knowledgehub.retrieval.index.*），原因见 RetrievalProperties.Index。
     *   - content 不存 doc_values/不设 keyword 子字段：它是大文本，这些选项只会增大磁盘占用。
     *   - document_name 额外给一个 keyword 子字段：以后要按文档名精确聚合/排序时不用重建索引。
     *   - dense_vector 的 dims 必须与 EmbeddingProvider.dimension() 一致，且**建成后不可改**。
     *     换模型（维度不同）只能新建索引 + 全量重建，这正是本周 /reindex 要解决的问题。
     *   - similarity=cosine：文本 embedding 的常规选择（见下方说明）。
     *   - index_options.hnsw 的 m=16 / ef_construction=100 是 ES 默认值，
     *     本项目的量级（单个知识库几百到几千 chunk）完全够用，没有调整的必要。
     */
    private static final String INDEX_TEMPLATE = """
            {
              "settings": {
                "number_of_shards": 1,
                "number_of_replicas": 0
              },
              "mappings": {
                "properties": {
                  "chunk_id":         { "type": "long" },
                  "document_id":      { "type": "long" },
                  "kb_id":            { "type": "long" },
                  "document_version": { "type": "integer" },
                  "document_name":    {
                    "type": "text",
                    "analyzer": "%s",
                    "search_analyzer": "%s",
                    "fields": { "keyword": { "type": "keyword", "ignore_above": 256 } }
                  },
                  "chunk_index":      { "type": "integer" },
                  "content":          {
                    "type": "text",
                    "analyzer": "%s",
                    "search_analyzer": "%s"
                  },
                  "page_start":       { "type": "integer" },
                  "page_end":         { "type": "integer" },
                  "content_hash":     { "type": "keyword" },
                  "chunking_version": { "type": "keyword" },
                  "embedding_model":  { "type": "keyword" },
                  "vector": {
                    "type": "dense_vector",
                    "dims": %d,
                    "index": true,
                    "similarity": "cosine",
                    "index_options": { "type": "hnsw", "m": 16, "ef_construction": 100 }
                  }
                }
              }
            }
            """;

    private final ElasticsearchClient client;

    private final RetrievalProperties properties;

    public ChunkIndexInitializer(ElasticsearchClient client, RetrievalProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        String indexName = properties.getIndexName();
        String analyzer = properties.getIndex().getContentAnalyzer();
        String searchAnalyzer = properties.getIndex().getSearchAnalyzer();

        try {
            boolean exists = client.indices().exists(e -> e.index(indexName)).value();
            if (!exists) {
                String mapping = INDEX_TEMPLATE.formatted(
                        analyzer, searchAnalyzer, analyzer, searchAnalyzer,
                        properties.getEmbedding().getDimension());
                client.indices().create(c -> c
                        .index(indexName)
                        .withJson(new StringReader(mapping)));
                log.info("chunk index created: {}, dims={}, analyzer={}/{}",
                        indexName, properties.getEmbedding().getDimension(), analyzer, searchAnalyzer);
                return;
            }

            // 索引已存在：把当前代码认识的字段补齐（put_mapping 只增不改）。
            // 这一步在每次启动都跑，代价是一次 REST 往返，换来的是"新增字段不会漏"。
            client.indices().putMapping(m -> m
                    .index(indexName)
                    .withJson(new StringReader(mappingProperties())));
            log.info("chunk index mapping ensured: {}", indexName);
        } catch (IOException e) {
            throw new RetrievalException(
                    "failed to initialize chunk index '" + indexName
                            + "'. Check that Elasticsearch is reachable and that the configured "
                            + "analyzers (" + analyzer + " / " + searchAnalyzer
                            + ") exist. The IK plugin is NOT bundled with the official image.",
                    e);
        }
    }

    /**
     * 只含 properties 的 mapping 片段，供 putMapping 使用。
     *
     * 为什么不能把 INDEX_TEMPLATE 整份交给 putMapping：
     *   putMapping 的请求体只接受 mappings 段，带上 settings 会被 ES 拒绝
     *   （"request does not support [settings]"）。
     */
    private String mappingProperties() {
        String analyzer = properties.getIndex().getContentAnalyzer();
        String searchAnalyzer = properties.getIndex().getSearchAnalyzer();
        return """
                {
                  "properties": {
                    "chunk_id":         { "type": "long" },
                    "document_id":      { "type": "long" },
                    "kb_id":            { "type": "long" },
                    "document_version": { "type": "integer" },
                    "document_name":    {
                      "type": "text",
                      "analyzer": "%s",
                      "search_analyzer": "%s",
                      "fields": { "keyword": { "type": "keyword", "ignore_above": 256 } }
                    },
                    "chunk_index":      { "type": "integer" },
                    "content":          {
                      "type": "text",
                      "analyzer": "%s",
                      "search_analyzer": "%s"
                    },
                    "page_start":       { "type": "integer" },
                    "page_end":         { "type": "integer" },
                    "content_hash":     { "type": "keyword" },
                    "chunking_version": { "type": "keyword" },
                    "embedding_model":  { "type": "keyword" }
                  }
                }
                """.formatted(analyzer, searchAnalyzer, analyzer, searchAnalyzer);
    }
}
