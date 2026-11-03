package com.knowledgehub.evaluation.dataset;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 一份加载完成的评测集。
 *
 * @param name        题集名称，落库后用于横向对比（同一数据集、同一 K、不同模式并排看）
 * @param description 人读的说明
 * @param corpus      语料文件名清单。评测运行前要据此检查"这些文档是否都已导入被评测的知识库"
 * @param cases       题目
 * @param hash        题集文件内容的 SHA-256（小写 hex）
 *
 * hash 为什么由加载器算、而不是写在文件里：
 *   写在文件里就成了"版本号"——版本号靠人记得改，改了忘了改就是错的。
 *   由加载器对文件字节直接算哈希，任何人改一个字符都会让它变，
 *   这是"两次运行的指标可比"唯一不依赖自觉的保证。
 */
public record EvaluationDataset(
        String name,
        String description,
        List<String> corpus,
        List<EvaluationCase> cases,
        String hash) {

    public EvaluationDataset {
        corpus = List.copyOf(corpus);
        cases = List.copyOf(cases);
    }

    public int size() {
        return cases.size();
    }

    /** 按题型分组的题数，用于在报告里显示"这次跑了什么题"。 */
    public Map<EvaluationCategory, Long> countByCategory() {
        return cases.stream()
                .collect(Collectors.groupingBy(
                        EvaluationCase::category, Collectors.counting()));
    }

    /** 是否有任何一道题需要"非成员身份"（决定 outsiderUserId 是不是必填）。 */
    public boolean needsOutsider() {
        return cases.stream().anyMatch(c -> c.category().needsOutsider());
    }
}
