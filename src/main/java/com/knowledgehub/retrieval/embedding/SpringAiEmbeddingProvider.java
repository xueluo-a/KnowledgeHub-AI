package com.knowledgehub.retrieval.embedding;

import com.knowledgehub.retrieval.config.RetrievalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.ArrayList;
import java.util.List;

/**
 * 走 Spring AI 的远程向量化实现（OpenAI 兼容协议）。
 *
 * 为什么这层只做三件事（分批、归一化、记录模型标识），不自己拼 HTTP：
 *   协议细节（重试、超时、错误体解析）交给 Spring AI 的 OpenAiApi。自己写一遍的代价是
 *   第 9 周 ChatClient 接入时要维护两套 HTTP 客户端，两套的超时/重试参数必然漂移。
 *
 * 为什么必须自己归一化：
 *   similarity=cosine 的排序不受模长影响，但"归一化"这件事在不同服务端实现上不一致——
 *   官方 OpenAI 端点返回的是已归一化向量，而 vLLM / Ollama / 某些国产兼容网关不一定。
 *   依赖上游行为等于把正确性押在别人的实现细节上。自己再做一次 L2 归一化成本是
 *   O(dim) 的浮点乘加，可以忽略。
 */
public class SpringAiEmbeddingProvider implements EmbeddingProvider {

    private static final Logger log = LoggerFactory.getLogger(SpringAiEmbeddingProvider.class);

    private final EmbeddingModel embeddingModel;

    private final String modelId;

    private final int dimension;

    private final int batchSize;

    public SpringAiEmbeddingProvider(
            EmbeddingModel embeddingModel,
            RetrievalProperties properties) {
        this.embeddingModel = embeddingModel;
        this.modelId = properties.getEmbedding().getModel();
        this.dimension = properties.getEmbedding().getDimension();
        this.batchSize = properties.getEmbedding().getBatchSize();
    }

    @Override
    public float[] embed(String text) {
        float[] vector = embeddingModel.embed(text == null ? "" : text);
        if (vector.length != dimension) {
            // 配置里的 dimension 与模型实际输出不一致：这不是可以继续跑的错误——
            // 写进 ES 会被拒绝，检索时会拿长度不同的向量做相似度计算。
            throw new IllegalStateException(
                    "embedding dimension mismatch: configured=" + dimension
                            + ", actual=" + vector.length + ", model=" + modelId);
        }
        normalize(vector);
        return vector;
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        if (texts.isEmpty()) {
            return List.of();
        }

        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += batchSize) {
            int to = Math.min(from + batchSize, texts.size());
            List<String> batch = texts.subList(from, to);

            List<float[]> batchVectors = embeddingModel.embed(batch);
            if (batchVectors.size() != batch.size()) {
                // 上游返回条数与请求条数不一致时必须立刻失败：
                // 继续按 index 取用会把 A 的向量写到 B 的 chunk 上，索引从此错乱且无法察觉。
                throw new IllegalStateException(
                        "embedding batch size mismatch: requested=" + batch.size()
                                + ", returned=" + batchVectors.size());
            }

            for (float[] vector : batchVectors) {
                if (vector.length != dimension) {
                    throw new IllegalStateException(
                            "embedding dimension mismatch: configured=" + dimension
                                    + ", actual=" + vector.length + ", model=" + modelId);
                }
                normalize(vector);
                vectors.add(vector);
            }
            log.debug("embedded batch: from={}, to={}, total={}", from, to, texts.size());
        }
        return vectors;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String modelId() {
        return modelId;
    }

    /** 原地 L2 归一化；全零向量保持为零向量。 */
    private static void normalize(float[] vector) {
        double sumOfSquares = 0.0;
        for (float v : vector) {
            sumOfSquares += (double) v * v;
        }
        if (sumOfSquares == 0.0) {
            return;
        }
        float norm = (float) Math.sqrt(sumOfSquares);
        for (int i = 0; i < vector.length; i++) {
            vector[i] = vector[i] / norm;
        }
    }
}
