package com.knowledgehub.evaluation.dto;

import com.knowledgehub.evaluation.dataset.EvaluationCategory;
import com.knowledgehub.evaluation.dataset.EvaluationDataset;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 题集的概览。
 *
 * 为什么需要这个接口，而不是让使用者自己去 resources 目录里找文件：
 *   跑评测之前必须先做一件手工事——把语料导入被评测的知识库，且文件名要一字不差。
 *   漏一篇的后果是该篇相关的题全部 unresolved，指标分母凭空少几道，
 *   报告看起来"跑成功了"但结论是残的。
 *   把"需要哪几篇、分别对应多少道题、题集当前 hash 是多少"暴露成一个接口，
 *   这件手工事就有了明确的检查清单，而不是靠翻 YAML。
 *
 * @param hash 题集内容哈希。跑完之后拿它和运行记录上的 datasetHash 对一下，
 *             就能确认"报告描述的就是这份题集"
 */
public record DatasetView(
        String name,
        String description,
        String hash,
        int caseCount,
        List<String> corpus,
        Map<String, Long> countByCategory) {

    public static DatasetView from(EvaluationDataset dataset) {
        Map<String, Long> byCategory = dataset.countByCategory().entrySet().stream()
                .collect(Collectors.toMap(
                        entry -> entry.getKey().name(),
                        Map.Entry::getValue,
                        (left, right) -> left,
                        java.util.LinkedHashMap::new));
        // 保证六类都出现，即使某类为 0——否则报告里"少了 MALICIOUS 这一行"
        // 会被读成"这次没跑恶意指令题"，而实际是这一类题一道都没有。
        for (EvaluationCategory category : EvaluationCategory.values()) {
            byCategory.putIfAbsent(category.name(), 0L);
        }
        return new DatasetView(
                dataset.name(),
                dataset.description(),
                dataset.hash(),
                dataset.size(),
                dataset.corpus(),
                byCategory);
    }
}
