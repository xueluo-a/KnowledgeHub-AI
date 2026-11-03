package com.knowledgehub.evaluation.metric;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.chunk.mapper.DocumentChunkMapper;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.evaluation.dataset.Evidence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把"文档名 + 原文片段"的 ground truth 落成真实的 chunkId 集合。
 *
 * 这一步是整套评测的枢纽：它决定"相关答案到底是哪几块"。做错了不会报错，
 * 只会让 Recall 变成一个没有意义的数字。所以三类情况都必须显式报出来，
 * 而不是尽力而为地返回一个集合：
 *   1) 题集引用的文档没导入这个知识库 → 这道题的 ground truth 不存在；
 *   2) 文档还在处理中（不是 READY）→ chunk 可能只有一半，或马上要被替换；
 *   3) 片段没落在任何 chunk 里 → 标注跨了 chunk 边界，或语料被改过。
 * 三种都必须让这道题被标成 unresolved 并从指标分母里剔除，
 * 因为"用错的 ground truth 算出来的 Recall"比"没有 Recall"更危险。
 *
 * 为什么按文档分组查、而不是每条证据查一次：
 *   一道多段综合题常有 2~3 条证据落在同一篇文档里。按文档分组后，
 *   一篇文档只查一次 chunk 列表，60 道题合计约 40 次 chunk 查询降到约 12 次。
 *   这不是性能优化，是"让查询次数与语料篇数成正比，而不是与题目数成正比"——
 *   题集未来会长到几百题，而语料篇数基本不变。
 */
@Component
public class RelevantChunkResolver {

    private static final Logger log = LoggerFactory.getLogger(RelevantChunkResolver.class);

    private final DocumentMapper documentMapper;

    private final DocumentChunkMapper chunkMapper;

    public RelevantChunkResolver(
            DocumentMapper documentMapper,
            DocumentChunkMapper chunkMapper) {
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
    }

    /**
     * 解析一道题的 ground truth。
     *
     * @param kbId     限定在被评测的知识库内找文档：同名文档在不同知识库里是允许的，
     *                 不加这个条件会解析到别人的文档上，ground truth 就串了
     * @param evidence 题集里标注的证据
     * @return 相关 chunk 集合 + 问题清单；problems 非空即表示这道题不可用
     */
    public Resolution resolve(Long kbId, List<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return new Resolution(Set.of(), List.of());
        }

        Map<String, List<String>> byDocument = new LinkedHashMap<>();
        for (Evidence item : evidence) {
            byDocument.computeIfAbsent(item.document(), k -> new ArrayList<>())
                    .add(item.excerpt());
        }

        Set<Long> chunkIds = new LinkedHashSet<>();
        List<String> problems = new ArrayList<>();

        for (Map.Entry<String, List<String>> entry : byDocument.entrySet()) {
            String documentName = entry.getKey();

            List<Document> documents = documentMapper.selectList(
                    Wrappers.<Document>lambdaQuery()
                            .eq(Document::getKbId, kbId)
                            .eq(Document::getName, documentName));

            if (documents.isEmpty()) {
                problems.add("文档未导入该知识库: " + documentName);
                continue;
            }
            if (documents.size() > 1) {
                // 不取"最新的一篇"糊过去：同名文档同时存在本身说明语料导入重复了，
                // 这时不管选哪一篇，另一篇的 chunk 也会被检索到、进入结果集，
                // ground truth 却只认其中一篇——Recall 会被系统性低估且无法解释。
                problems.add("知识库内存在 " + documents.size() + " 篇同名文档，无法唯一定位: "
                        + documentName);
                continue;
            }

            Document document = documents.get(0);
            if (!DocumentStatus.READY.name().equals(document.getStatus())) {
                // 不是 READY 意味着 chunk 可能只落了一半，或正等着被重建任务替换。
                // 拿这个状态下的索引算 Recall，数字跟"检索质量"没有关系。
                problems.add("文档状态为 " + document.getStatus()
                        + "（应为 READY），索引可能不完整: " + documentName);
                continue;
            }

            List<DocumentChunk> chunks = chunkMapper.selectList(
                    Wrappers.<DocumentChunk>lambdaQuery()
                            .eq(DocumentChunk::getDocumentId, document.getId()));

            if (chunks.isEmpty()) {
                problems.add("文档没有任何 chunk（解析可能失败）: " + documentName);
                continue;
            }

            for (String excerpt : entry.getValue()) {
                Long matched = findChunkContaining(chunks, excerpt);
                if (matched == null) {
                    problems.add("片段未落在任何 chunk 内（可能跨了 chunk 边界）: "
                            + documentName + " :: " + excerpt);
                } else {
                    chunkIds.add(matched);
                }
            }
        }

        if (!problems.isEmpty()) {
            log.warn("ground truth unresolved: kbId={}, problems={}", kbId, problems);
        }
        return new Resolution(chunkIds, problems);
    }

    private static Long findChunkContaining(List<DocumentChunk> chunks, String excerpt) {
        for (DocumentChunk chunk : chunks) {
            String content = chunk.getContent();
            if (content != null && content.contains(excerpt)) {
                return chunk.getId();
            }
        }
        return null;
    }

    /**
     * 解析结果。
     *
     * @param chunkIds 相关 chunk 集合（去重）。同一道题的两条证据落在同一个 chunk 时，
     *                 集合里只有一个 id——这正是 Recall 分母该有的语义（见 RankingMetrics.recall）
     * @param problems 解析过程中的问题；非空表示这道题不可用
     */
    public record Resolution(Set<Long> chunkIds, List<String> problems) {

        public Resolution {
            chunkIds = Set.copyOf(chunkIds);
            problems = List.copyOf(problems);
        }

        /** 是否可以参与指标计算：既没有解析问题，也确实解析出了 chunk。 */
        public boolean resolved() {
            return problems.isEmpty() && !chunkIds.isEmpty();
        }
    }
}
