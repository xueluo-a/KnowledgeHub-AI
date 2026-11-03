package com.knowledgehub.retrieval.embedding;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本向量化能力的边界。
 *
 * 为什么要有这层接口，而不是直接注入 Spring AI 的 EmbeddingModel：
 *   1) 向量维度是索引的一部分。ES 的 dense_vector 一旦建成"1536 维"，就再也写不进
 *      1024 维的向量（只能重建索引）。把"维度"和"模型标识"提升到本接口上，
 *      调用方（建索引、检索）就能在不关心底层是谁的情况下做一致性校验。
 *   2) 实现可替换让测试能注入一个确定性的向量源。第 8 周删掉了生产侧的"本地哈希向量"，
 *      但"测试不调真实 embedding API"这条要求仍然成立——它会按 token 计费、会限流、
 *      结果还会随模型版本漂移。测试侧的确定性实现放在 src/test 下（FixedEmbeddingProvider），
 *      它不进入生产包，生产的实现只有 SpringAiEmbeddingProvider 一个。
 *
 * 为什么 modelId 是接口的一部分：
 *   不同模型的向量空间互不兼容——A 模型生成的向量用 B 模型的查询向量去比，
 *   余弦相似度依然会返回 0~1 之间的数，不报错，只是结果毫无意义。
 *   这是最难发现的一类错（系统看起来在工作）。把模型标识写进每个索引文档，
 *   检索时比对，就能把"静默错误"变成"显式报错"。
 */
public interface EmbeddingProvider {

    /**
     * 单条文本向量化。
     *
     * @return L2 归一化后的向量，长度等于 {@link #dimension()}
     */
    float[] embed(String text);

    /**
     * 批量向量化。
     *
     * 为什么默认实现是循环：不是每个 provider 都支持批量请求。默认实现保证接口可用，
     * 支持批量的实现（如 OpenAI）覆盖它以减少 HTTP 往返。
     *
     * @return 与入参等长、顺序一一对应的向量列表
     */
    default List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }

    /** 向量维度，必须与 ES mapping 里 dense_vector 的 dims 完全一致。 */
    int dimension();

    /** 模型标识（写进索引文档，用于检索时的一致性校验）。 */
    String modelId();
}
