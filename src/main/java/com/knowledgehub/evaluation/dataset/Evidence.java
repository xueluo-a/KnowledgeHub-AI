package com.knowledgehub.evaluation.dataset;

/**
 * 一条 ground truth 证据：某篇语料里的某段原文。
 *
 * 为什么不直接用 chunkId 作为 ground truth：
 *   chunkId 是切分的产物。切分参数（target 800 / max 1200）或切分算法一变，
 *   chunk 的数量、边界、id 全部改变，写死的 chunkId 立刻全部指向别的内容。
 *   而第 10 周的核心动作恰恰是"通过评测来决定切分参数"——
 *   如果 ground truth 绑在 chunk 上，那这个评测集只能用一次，第二次就得重标。
 *   用"文档 + 原文片段"标注，切分怎么变都能重新落位，评测集才有复用价值。
 *
 * 为什么不只用关键词：
 *   关键词匹配太松。"报销"这个词会命中好几个 chunk，把"相关集合"撑得很大，
 *   Recall 被人为抬高——而且抬高的程度取决于关键词的常见程度，不是检索质量。
 *   用整段原文片段（12~40 字）匹配，等价于要求"命中的 chunk 确实包含这段信息"。
 *
 * 代价（必须写清楚）：
 *   片段必须落在同一个 chunk 内部。如果它跨了两个 chunk 的边界，
 *   两边都不包含完整片段，resolve 就会失败，这道题被标记为 unresolved 并从
 *   指标分母里剔除。所以标注纪律是"只摘一个自然段内的连续文字"，
 *   由 EvaluationDatasetLoader 在加载期做跨行检查。
 *
 * @param document 语料文件名，必须与 corpus 目录下的文件名完全一致
 * @param excerpt  原文片段，必须在该文档中逐字出现且只出现一次
 */
public record Evidence(String document, String excerpt) {
}
