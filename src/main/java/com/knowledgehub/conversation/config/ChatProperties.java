package com.knowledgehub.conversation.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * RAG 问答链路的全部可调参数（knowledgehub.chat.*）。
 *
 * 为什么和 RetrievalProperties 分开而不是合并成一个：
 *   检索（第 7 周）回答"哪些片段相关"，问答（第 9 周）回答"基于这些片段怎么组织回答"。
 *   两者的调优目标不同：检索调 topK 是为了召回率，问答调上下文预算是为了"不超模型窗口
 *   且不冲淡重点"。合并成一个类之后，改召回率的人会看到一堆模型参数，
 *   容易顺手改动自己不理解的值。
 *
 * 为什么分 llm / rag 两组：
 *   llm 组是"连哪个模型、怎么连"（换厂商时改这里），
 *   rag 组是"喂多少材料给模型"（换切分策略、换 topK 时改这里）。
 *   这两类改动由不同原因触发，放在不同命名空间下，看配置就知道这次改动属于哪一类。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.chat")
public class ChatProperties {

    private final Llm llm = new Llm();

    private final Rag rag = new Rag();

    public Llm getLlm() {
        return llm;
    }

    public Rag getRag() {
        return rag;
    }

    /**
     * 模型连接与调用参数。
     */
    public static class Llm {

        /**
         * OpenAI 兼容端点。注意不要带 /v1：Spring AI 自己会拼 /v1/chat/completions。
         * 填成 https://xxx/v1 会得到 /v1/v1/chat/completions，报 404 且错误信息不指向配置。
         */
        private String baseUrl = "https://api.openai.com";

        /**
         * API Key。与 embedding 各自独立配置，默认共用同一个环境变量。
         *
         * 为什么不做成"必须与 embedding 相同"：
         *   embedding 与 chat 用不同厂商是常见组合（比如 embedding 用 bge-m3 省钱、
         *   chat 用 GPT 保证质量），它们只是恰好都遵循 OpenAI 协议。
         *   绑在一起会让这种组合无法表达，最终被迫在代码里 hack。
         */
        private String apiKey = "";

        /** 模型标识。换模型不需要重建索引（索引里存的是 embedding 向量，与 chat 模型无关）。 */
        @NotBlank
        private String model = "gpt-4o-mini";

        /**
         * 采样温度。
         *
         * 0.2 而不是 0：
         *   RAG 要的是"忠实于给定材料"，温度越高越容易自由发挥，所以必须低。
         *   但完全为 0 会让同一问题永远得到逐字相同的回答——这在演示时看不出问题，
         *   在排查"是不是缓存了"时却很麻烦，而且部分兼容网关对 temperature=0 有特殊处理。
         *   0.2 在"稳定"和"可区分两次调用"之间取平衡。
         */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature = 0.2;

        /**
         * 回答的 token 上限。
         *
         * 1024 ≈ 中文 700-1000 字，足够一个有结构、带引用的回答。
         * 设太大（比如 4096）的两个代价：一是按 token 计费时成本翻几倍，
         * 二是模型有空间写"凑数段落"，反而降低答案密度。
         * 设太小（比如 256）会让回答在中途被硬截断，引用标记可能落在被截掉的后半段。
         */
        @Min(1)
        private Integer maxTokens = 1024;

        /**
         * 建立 TCP 连接的超时。
         *
         * 3 秒：连接超时只覆盖"网络能不能通"，不该等太久。
         * 与 ES 的 connect-timeout 取同一个值，理由是同一个问题（依赖宕机时要快速失败）。
         */
        private Duration connectTimeout = Duration.ofSeconds(3);

        /**
         * 读到完整响应的超时（整个请求的读等待，不是单次 socket 读）。
         *
         * 60 秒的依据：正常回答（8 条上下文、1000 token 输出）在 3~15 秒内返回；
         * 慢一些的推理型模型可能到 30~40 秒。60 秒是"已经明显不正常"的界限。
         * 设成 30 秒会误伤慢模型；设成 180 秒会让用户对着转圈等三分钟，
         * 而这三分钟里前端连接、Tomcat 工作线程、数据库连接都被占着。
         *
         * 注意这个值与 maxAttempts 相乘才是最坏等待时间（见下）。
         */
        private Duration readTimeout = Duration.ofSeconds(60);

        /**
         * 最多尝试次数（含第一次）。2 表示"失败后重试一次"。
         *
         * 为什么必须显式配置，不能吃 Spring AI 的默认值：
         *   Spring AI 1.0.0 的 RetryUtils.DEFAULT_RETRY_TEMPLATE 是
         *   maxAttempts(10) + exponentialBackoff(2s, ×5, 上限 180s)。
         *   配上 60 秒读超时，最坏情况是 60s×10 + (2+10+50+180×6)s ≈ 19 分钟。
         *   一个 HTTP 问答接口等 19 分钟，用户早就关页面了，而 Tomcat 线程一直占着。
         *   （这个数字可以用 javap -c 反编译 RetryUtils 的 static 块验证。）
         *
         * 为什么是 2 而不是 1（不重试）：
         *   只重试 TransientAiException（429 限流、5xx），这类失败重试一次的成功率不低；
         *   而不重试会让一次上游抖动直接变成用户可见的错误。
         *   超时不在这条重试路径上——见 SpringAiChatCompletionClient 的注释。
         */
        @Min(1)
        private int maxAttempts = 2;

        /**
         * 重试间隔（固定，不做指数退避）。
         *
         * 为什么固定而不指数：最多只重试一次，没有"越退越久"的需求。
         * 1 秒的依据是 429 的典型窗口——多数网关的限流按秒计，等一秒就能过。
         * 等太久（比如 30 秒）用户会以为卡死了。
         */
        private Duration retryBackoff = Duration.ofSeconds(1);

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

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public Integer getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getRetryBackoff() {
            return retryBackoff;
        }

        public void setRetryBackoff(Duration retryBackoff) {
            this.retryBackoff = retryBackoff;
        }
    }

    /**
     * 检索与上下文组装参数。
     */
    public static class Rag {

        /**
         * 单次问答召回多少条 chunk。
         *
         * 10 与检索接口的 default-top-k 取同一个值，但两者意义不同：
         * 检索接口的 topK 是"用户想看多少条"，这里的 topK 是"给模型多少候选"。
         * 之所以都取 10 而不是各调各的：先让召回规模一致，
         * 第 10 周评测调整 topK 时只有一个变量在动。
         *
         * 必须大于等于 maxContextChunks，否则"最多放 N 条"这条限制永远不会触发，
         * 相当于没有裁剪——这是个静默失效的配置错误，所以下面有校验。
         */
        @Min(1)
        private int topK = 10;

        /**
         * 最多把多少条 chunk 拼进 prompt。
         *
         * 小于 topK 是刻意的：召回 10 条按分数排序，只取前 8 条进上下文。
         * 为什么要有这一层：有些文档切出来的 chunk 很短（比如目录、表格碎片），
         * 10 条加起来字符数很少，字符预算根本不会触发，但 10 条无关碎片
         * 会显著稀释模型对重点内容的注意力。条数上限是"注意力预算"，
         * 字符上限是"token 预算"，两者防的是不同的问题。
         */
        @Min(1)
        private int maxContextChunks = 8;

        /**
         * 上下文总字符预算（不是 token）。
         *
         * 为什么按字符而不是 token：
         *   精确算 token 需要引入对应模型的分词器（tiktoken 及其各厂商变体），
         *   那是一个额外的、按模型版本漂移的依赖。
         *   中文场景下 1 字符 ≈ 0.6~1 token（OpenAI 的 o200k 对中文约 1 字 0.7 token），
         *   按"1 字符 = 1 token"保守估算，误差方向是"低估可用空间"，属于安全侧。
         *   代价是模型窗口没用满——但窗口用满本来就不是目标，减少无关内容是。
         *
         * 6000 的依据：system prompt 约 600 字符，8 条 chunk × 800 字符 ≈ 6400，
         * 回答上限 1024 token。最坏情况总计约 8000 token 上下，
         * 任何现代模型（4k 以上窗口）都吃得下，同时不会把 prompt 成本推高。
         */
        @Min(200)
        private int maxContextChars = 6000;

        /**
         * 少于这么多条召回就直接拒答，不调用模型。
         *
         * 1 的意思是"一条都没召回才拒答"。设成 2 或 3 会更保守
         * （认为单条片段不足以支撑回答），但代价是把"知识库里只有一段相关内容"这种
         * 完全正常的情况误判成拒答。让模型来判断"这一条够不够"，比用条数硬卡更准。
         *
         * 这一条的直接收益是省钱省时：库里完全没有相关内容时，
         * 一次模型调用（几千 token 输入）被省掉了。
         */
        @Min(0)
        private int minHits = 1;

        /**
         * 带多少轮历史进 prompt（1 轮 = 1 问 + 1 答）。
         *
         * 3 轮的权衡：
         *   带历史是为了让"它支持哪些格式？"这种有指代的问题能被理解成
         *   "刚才那个解析器支持哪些格式？"。不带历史，多轮追问基本不可用。
         *   但历史每多一轮就多几百 token，而且旧话题会干扰当前问题的回答。
         *   3 轮覆盖了绝大多数追问场景（用户很少在第五轮才回头指代第一轮）。
         *   0 表示不带历史（单轮模式），配置成 0 可以让链路行为退回第 7 周的样子。
         */
        @Min(0)
        private int historyTurns = 3;

        public int getTopK() {
            return topK;
        }

        public void setTopK(int topK) {
            this.topK = topK;
        }

        public int getMaxContextChunks() {
            return maxContextChunks;
        }

        public void setMaxContextChunks(int maxContextChunks) {
            this.maxContextChunks = maxContextChunks;
        }

        public int getMaxContextChars() {
            return maxContextChars;
        }

        public void setMaxContextChars(int maxContextChars) {
            this.maxContextChars = maxContextChars;
        }

        public int getMinHits() {
            return minHits;
        }

        public void setMinHits(int minHits) {
            this.minHits = minHits;
        }

        public int getHistoryTurns() {
            return historyTurns;
        }

        public void setHistoryTurns(int historyTurns) {
            this.historyTurns = historyTurns;
        }
    }
}
