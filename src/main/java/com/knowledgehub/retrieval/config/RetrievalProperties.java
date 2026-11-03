package com.knowledgehub.retrieval.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * 检索链路的全部可调参数（knowledgehub.retrieval.*）。
 *
 * 为什么把这些参数集中成一个类，而不是散在各处 @Value：
 *   检索有三个互相牵制的参数——向量维度、kNN 候选数、topK。维度错了写入直接被 ES 拒绝，
 *   候选数小于 topK 会静默少召回，topK 大于 size 会静默截断。三者必须放在一起看，
 *   改一个的时候眼睛能扫到另外两个。散在 @Value 里，改维度的人根本不会注意到候选数。
 *
 * 第 8 周删掉了 backend / embedding.provider 两个开关：
 *   它们的存在只为"没有 ES、没有 API Key 也能跑"。一个开关两套实现的结果是——
 *   生产出问题时先要确认"现在到底跑的是哪一套"，而内存后端的分词、排序、
 *   向量检索行为与 ES 完全不同，"测试通过"不能推出"线上正确"。
 *   删掉之后装配只有一条路径：Elasticsearch + OpenAI 兼容端点。
 *   代价是启动必须能连上 ES 且配了 apiKey，这一点由启动期的显式报错承担
 *   （见 RetrievalConfig 与 ChunkIndexInitializer）。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.retrieval")
public class RetrievalProperties {

    /** ES 索引名。单索引：BM25 字段与 dense_vector 字段在同一个文档里。 */
    @NotBlank
    private String indexName = "knowledgehub-chunks";

    private final Index index = new Index();

    private final Embedding embedding = new Embedding();

    private final Search search = new Search();

    private final Elasticsearch elasticsearch = new Elasticsearch();

    public String getIndexName() {
        return indexName;
    }

    public void setIndexName(String indexName) {
        this.indexName = indexName;
    }

    public Index getIndex() {
        return index;
    }

    public Embedding getEmbedding() {
        return embedding;
    }

    public Search getSearch() {
        return search;
    }

    public Elasticsearch getElasticsearch() {
        return elasticsearch;
    }

    /**
     * 索引 mapping 里的分词器名称。
     *
     * 为什么做成配置而不是写死 ik_max_word：
     *   IK 是 ES 插件，不是内置分词器。装没装插件、插件版本对不对，
     *   只能在"建索引"这一刻发现。把它配置化之后：
     *     - 生产 / docker-compose 环境填 ik_max_word + ik_smart（默认值）；
     *     - 用来跑集成测试的官方 ES 镜像（不带插件）填 standard。
     *   这不是"为了测试放松要求"——测试本来就不该验证 IK 的分词质量
     *   （那是第 10 周评测在真实环境做的事），测试要验证的是"索引能不能建、
     *   文档能不能写、filter 有没有生效"，这些与用哪个分词器无关。
     *   反过来，如果写死 ik_*，集成测试就必须依赖一个自建镜像（装好 IK 的 Dockerfile），
     *   而那会让"clone 下来跑一次测试"变成一件需要先 build 镜像的事。
     *
     * 踩错的后果很具体：填了一个没装的分词器，建索引会失败并报
     * "analyzer [ik_max_word] not found"，应用启动中止（这是刻意的，见 ChunkIndexInitializer）。
     */
    public static class Index {

        /** 写入时的分词器：细粒度切，多切能多召回。 */
        private String contentAnalyzer = "ik_max_word";

        /** 查询时的分词器：粗粒度切，少切能少噪声。 */
        private String searchAnalyzer = "ik_smart";

        public String getContentAnalyzer() {
            return contentAnalyzer;
        }

        public void setContentAnalyzer(String contentAnalyzer) {
            this.contentAnalyzer = contentAnalyzer;
        }

        public String getSearchAnalyzer() {
            return searchAnalyzer;
        }

        public void setSearchAnalyzer(String searchAnalyzer) {
            this.searchAnalyzer = searchAnalyzer;
        }
    }

    /**
     * 向量化参数。
     */
    public static class Embedding {

        /** OpenAI 兼容端点。DeepSeek、通义、vLLM 等只要能接受 /v1/embeddings 都可以填这里。 */
        private String baseUrl = "https://api.openai.com";

        /**
         * API Key。没有默认值，必须由环境变量 OPENAI_API_KEY 提供。
         *
         * 第 8 周起这是硬性要求：本地哈希向量的实现已删除。
         * 理由：那种向量只保证"相同文本得到相同向量"，没有任何语义能力，
         * 语义检索、RRF 融合、第 10 周的评测全都建立在"向量有意义"这个前提上。
         * 留一个"看起来能跑但其实毫无语义"的默认值，比启动失败更危险——
         * 它会让人以为链路已经通了。
         */
        private String apiKey = "";

        /** 模型名。换模型必须重建索引（向量空间不兼容，且维度可能不同）。 */
        private String model = "text-embedding-3-small";

        /**
         * 向量维度，必须与模型真实输出一致。
         *
         * text-embedding-3-small = 1536、text-embedding-3-large = 3072、
         * bge-m3 = 1024。写错不会报错在配置层，而是 ES 写入时抛
         * "dimension mismatch"，所以这里必须和 model 一起改。
         */
        @Min(1)
        private int dimension = 1536;

        /**
         * 单次 embedding 请求携带的文本条数。
         *
         * 为什么要批量：一个 20 页 PDF 切出来约 100-300 个 chunk，逐条调 API 就是
         * 100-300 次 HTTP 往返，按单次 200ms 算要 20-60 秒；批量 32 条一次，
         * 往返次数降到个位数。32 是 OpenAI 官方建议的安全值——再大就可能撞
         * 单请求 token 上限（模型按总 token 而非条数计费与限流）。
         */
        @Min(1)
        private int batchSize = 32;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getDimension() {
            return dimension;
        }

        public void setDimension(int dimension) {
            this.dimension = dimension;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    /**
     * 检索参数。
     */
    public static class Search {

        /** 不传 topK 时的默认值。10 是 RAG 组上下文的常用规模：再多会把无关内容塞进 prompt。 */
        @Min(1)
        private int defaultTopK = 10;

        /** topK 上限。防止调用方传 10000 把 ES 打成全表扫。 */
        @Min(1)
        private int maxTopK = 50;

        /**
         * RRF 常数 k，取论文原值 60。
         *
         * 作用：把"第 1 名"和"第 2 名"的得分差压平。k 越大，名次差异越不重要；
         * k=0 时退化成 1/rank，第 1 名（1.0）与第 2 名（0.5）差一倍，
         * 单一引擎的排名噪声会被放大。60 是原论文在 TREC 上试出来的经验值，
         * 也是 Elastic 官方 RRF 实现的默认值，跟着用比自己调更有依据。
         */
        @Min(1)
        private int rrfK = 60;

        /**
         * kNN 候选倍数：num_candidates = topK * 该值。
         *
         * HNSW 是近似检索——先在图上找 num_candidates 个候选，再从中选 topK。
         * 候选越多召回越准、延迟越高。10 倍是 ES 官方文档的推荐起点；
         * 要观察它对延迟的影响，需要第 11 周压测，本周不调。
         */
        @Min(1)
        private int numCandidatesMultiplier = 10;

        public int getDefaultTopK() {
            return defaultTopK;
        }

        public void setDefaultTopK(int defaultTopK) {
            this.defaultTopK = defaultTopK;
        }

        public int getMaxTopK() {
            return maxTopK;
        }

        public void setMaxTopK(int maxTopK) {
            this.maxTopK = maxTopK;
        }

        public int getRrfK() {
            return rrfK;
        }

        public void setRrfK(int rrfK) {
            this.rrfK = rrfK;
        }

        public int getNumCandidatesMultiplier() {
            return numCandidatesMultiplier;
        }

        public void setNumCandidatesMultiplier(int numCandidatesMultiplier) {
            this.numCandidatesMultiplier = numCandidatesMultiplier;
        }
    }

    /**
     * Elasticsearch 连接参数。
     */
    public static class Elasticsearch {

        /** 节点地址。单节点开发；生产要给多个。 */
        private List<String> uris = List.of("http://192.168.60.130:9200");

        /** 用户名。ES 8 默认开启安全认证；本项目 docker-compose 关了 xpack.security，故默认为空。 */
        private String username = "";

        private String password = "";

        /**
         * 建立 TCP 连接的超时。
         *
         * 3 秒：连接超时只该覆盖"网络能不能通"，不该等太久。ES 宕机时
         * 这个值直接决定了用户要转多久圈——设成 30 秒（很多默认配置的选择）
         * 会让一次故障表现为"接口全部卡死"，而不是"快速失败"。
         */
        private Duration connectTimeout = Duration.ofSeconds(3);

        /**
         * 读响应的超时。
         *
         * 10 秒：kNN 检索在带 filter 时可能明显慢于纯 BM25（HNSW 图上边遍历边判断
         * 过滤条件），但正常情况下仍在百毫秒级。10 秒足够覆盖慢查询，
         * 又不至于让一个卡住的请求长期占着线程。
         */
        private Duration socketTimeout = Duration.ofSeconds(10);

        /** 从连接池取连接的超时。池满时快速失败，不无限排队。 */
        private Duration connectionRequestTimeout = Duration.ofSeconds(3);

        public List<String> getUris() {
            return uris;
        }

        public void setUris(List<String> uris) {
            this.uris = uris;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getSocketTimeout() {
            return socketTimeout;
        }

        public void setSocketTimeout(Duration socketTimeout) {
            this.socketTimeout = socketTimeout;
        }

        public Duration getConnectionRequestTimeout() {
            return connectionRequestTimeout;
        }

        public void setConnectionRequestTimeout(Duration connectionRequestTimeout) {
            this.connectionRequestTimeout = connectionRequestTimeout;
        }
    }
}
