package com.knowledgehub.retrieval.index.es;

import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchQuery;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.stream.JsonGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ES 查询 DSL 构造的单元测试：把生成的 DSL 序列化成 JSON，断言结构。
 *
 * 为什么必须这样测（而不是"代码看着对就行"）：
 *   本机没有 Docker，无法起真实 ES 做集成测试。但"权限过滤到底写进了 filter 还是被写漏了"
 *   是安全性问题——漏了就是全量越权，而且系统不会报任何错，只会"搜出别人的文档"。
 *   把 DSL 序列化出来断言，等于在无 ES 的环境里守住了这条线。
 *
 * 测的是结构而不是字符串：序列化结果里的字段顺序不稳定，用 JsonObject 按路径取，
 * 断言才不会因为"ES 客户端换了字段顺序"而误报。
 */
class EsQueriesTest {

    private static final SearchQuery HYBRID_QUERY = new SearchQuery(
            7L,
            List.of(1L, 2L),
            "混合检索怎么实现",
            SearchMode.HYBRID,
            10);

    @Test
    @DisplayName("关键词查询：权限过滤在 filter 里（召回前过滤），正文/标题在 must 里")
    void keywordQueryPutsPermissionIntoFilter() {
        JsonObject root = toJsonObject(EsQueries.keywordQuery(HYBRID_QUERY));
        JsonObject bool = root.getJsonObject("bool");

        assertThat(bool).isNotNull();

        // 权限条件必须在 filter 数组里，不能是 must
        JsonArray filter = bool.getJsonArray("filter");
        assertThat(filter).hasSize(1);
        assertThat(filter.getJsonObject(0)).containsKey("terms");
        assertThat(filter.getJsonObject(0).getJsonObject("terms")).containsKey("kb_id");
        assertThat(kbIdsOf(filter.getJsonObject(0))).containsExactly(1, 2);

        // 相关性命中在 must 里
        JsonArray must = bool.getJsonArray("must");
        assertThat(must).hasSize(1);
        JsonObject multiMatch = must.getJsonObject(0).getJsonObject("multi_match");
        assertThat(multiMatch.getString("query")).isEqualTo("混合检索怎么实现");
        assertThat(multiMatch.getJsonArray("fields"))
                .extracting(v -> v.toString().replace("\"", ""))
                .containsExactly("content", "document_name^2");
        assertThat(multiMatch.getString("type")).isEqualTo("best_fields");
    }

    @Test
    @DisplayName("kNN 查询：k 取 candidateSize（HYBRID 是 topK 的两倍），filter 同样是权限条件")
    void knnQueryUsesCandidateSizeAndFilter() {
        float[] vector = new float[]{0.1f, 0.2f, 0.3f};

        JsonObject root = toJsonObject(EsQueries.knn(HYBRID_QUERY, vector, 200));

        assertThat(root.getString("field")).isEqualTo("vector");
        assertThat(root.getJsonArray("query_vector")).hasSize(3);
        // HYBRID 模式 candidateSize = topK * 2 = 20
        assertThat(root.getInt("k")).isEqualTo(20);
        assertThat(root.getInt("num_candidates")).isEqualTo(200);

        // ES 8 的 knn.filter 接受"单个 query 或 query 数组"两种写法，
        // 客户端统一序列化成数组，所以这里按数组取
        JsonArray filter = root.getJsonArray("filter");
        assertThat(filter).hasSize(1);
        JsonObject filterCondition = filter.getJsonObject(0);
        assertThat(filterCondition).containsKey("terms");
        assertThat(kbIdsOf(filterCondition)).containsExactly(1, 2);
    }

    @Test
    @DisplayName("num_candidates 小于 k 时被抬到 k，避免 ES 报 num_candidates must be >= k")
    void numCandidatesNeverBelowK() {
        JsonObject root = toJsonObject(EsQueries.knn(HYBRID_QUERY, new float[]{1f}, 1));

        assertThat(root.getInt("k")).isEqualTo(20);
        assertThat(root.getInt("num_candidates")).isEqualTo(20);
    }

    @Test
    @DisplayName("kbIds 为空时直接失败：不允许生成一个语义模糊的过滤条件")
    void emptyKbIdsFailsFast() {
        SearchQuery noKb = new SearchQuery(
                7L, List.of(), "query", SearchMode.KEYWORD, 10);

        assertThatThrownBy(() -> EsQueries.keywordQuery(noKb))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kbIds must not be empty");
    }

    @Test
    @DisplayName("单路 KEYWORD：candidateSize 等于 topK，不加倍")
    void keywordOnlyModeUsesTopK() {
        SearchQuery keywordOnly = new SearchQuery(
                7L, List.of(3L), "query", SearchMode.KEYWORD, 10);

        JsonObject root = toJsonObject(EsQueries.knn(keywordOnly, new float[]{1f}, 100));
        assertThat(root.getInt("k")).isEqualTo(10);
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private static List<Integer> kbIdsOf(JsonObject termsWrapper) {
        JsonArray values = termsWrapper.getJsonObject("terms").getJsonArray("kb_id");
        return values.stream().map(v -> Integer.parseInt(v.toString())).toList();
    }

    private static JsonObject toJsonObject(Object value) {
        JacksonJsonpMapper mapper = new JacksonJsonpMapper();
        StringWriter writer = new StringWriter();
        try (JsonGenerator generator = mapper.jsonProvider().createGenerator(writer)) {
            mapper.serialize(value, generator);
        }
        try (JsonReader reader = Json.createReader(new StringReader(writer.toString()))) {
            return reader.readObject();
        }
    }
}
