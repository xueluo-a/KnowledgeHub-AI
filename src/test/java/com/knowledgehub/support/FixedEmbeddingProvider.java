package com.knowledgehub.support;

import com.knowledgehub.retrieval.embedding.EmbeddingProvider;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 测试专用的确定性向量源：同样的文本必然得到同样的向量，不同的文本得到不同的向量。
 *
 * 为什么不做成语义向量：
 *   测试要断言的是"写进去的 chunk 能不能被检索到""权限 filter 有没有生效"
 *   "旧版本会不会覆盖新版本"——这些都与语义相似度无关。
 *   一个确定性的哈希向量恰好满足：查"内容与某个 chunk 完全相同"的文本时，
 *   余弦相似度为 1，排名必然第一，断言稳定。
 *   如果要测"同义改写能不能召回"，那属于第 10 周的评测，用真实模型在真实环境跑。
 *
 * 为什么放在 src/test 下：
 *   它是测试替身。生产包里留一份"没有语义的向量实现"，早晚会有人在生产环境
 *   图省事把它打开——那种情况下 RAG 会安静地给出答非所问的结果，
 *   比启动失败危险得多。第 8 周把原来的 LocalHashingEmbeddingProvider 从 main 移到了这里。
 */
public class FixedEmbeddingProvider implements EmbeddingProvider {

    /** 写进索引文档的模型标识。检索侧比对它就能确认"这些向量来自同一个源"。 */
    public static final String MODEL_ID = "test-fixed-embedding-v1";

    private final int dimension;

    public FixedEmbeddingProvider(int dimension) {
        if (dimension <= 0) {
            throw new IllegalArgumentException("dimension must be positive: " + dimension);
        }
        this.dimension = dimension;
    }

    @Override
    public float[] embed(String text) {
        float[] vector = new float[dimension];
        if (text == null || text.isEmpty()) {
            // 空文本返回零向量。零向量与任何向量的余弦相似度都是 0（本实现里下游会判范数为 0），
            // 用一个明确的"无方向"向量表达"这段文本没有可比较的内容"。
            return vector;
        }

        // 每个词单独哈希后累加到对应桶，并保留大小写不敏感 —— 与真实分词的效果差距很大，
        // 但"相同文本 → 相同向量"这条测试真正依赖的性质是成立的。
        for (String token : text.toLowerCase().split("\\s+")) {
            int hash = hash32(token);
            int bucket = Math.floorMod(hash, dimension);
            // 用另一个位决定正负号：有正有负才不会所有维度都单调累加，
            // 否则不同文本的向量会高度相似（都指向"全正"方向），相似度失去区分度。
            float sign = ((hash >>> 16) & 1) == 0 ? 1.0f : -1.0f;
            vector[bucket] += sign;
        }

        normalize(vector);
        return vector;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String modelId() {
        return MODEL_ID;
    }

    /**
     * L2 归一化。与生产实现保持同样的输出约定（接口注释里写明返回归一化向量），
     * 否则测试里算出的余弦相似度与线上就不是一个尺度。
     */
    private static void normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += (double) value * value;
        }
        if (sum == 0) {
            return;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
    }

    private static int hash32(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(token.getBytes(StandardCharsets.UTF_8));
            return ((bytes[0] & 0xFF) << 24)
                    | ((bytes[1] & 0xFF) << 16)
                    | ((bytes[2] & 0xFF) << 8)
                    | (bytes[3] & 0xFF);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 强制必须提供的算法，走到这里说明运行环境异常
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
