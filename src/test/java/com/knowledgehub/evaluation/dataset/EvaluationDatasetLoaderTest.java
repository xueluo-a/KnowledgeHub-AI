package com.knowledgehub.evaluation.dataset;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.evaluation.config.EvaluationProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 题集加载与校验的测试。
 *
 * 这里刻意不启 Spring：加载器的两个依赖（ResourceLoader、EvaluationProperties）
 * 都可以直接 new 出来，那就没必要为了测"YAML 解析对不对"去启动一个应用上下文。
 * 一个不需要容器、不需要 Docker、毫秒级跑完的测试，才会在每次改动后被真的执行。
 *
 * 负向用例占了三分之二，这是有意的：这个类存在的全部意义就是"把题集里的静态错误
 * 拦在跑评测之前"。正向路径（能加载 60 道题）只要一个用例；而那些会让指标变得
 * 无法解释的标注错误，每一种都值得一条独立的断言——
 * 因为它们的失败方式都是"不报错、只是数字变难看"。
 */
class EvaluationDatasetLoaderTest {

    /** 真实题集：验证仓库里那份 cases.yaml 本身是合法的。 */
    @Test
    @DisplayName("加载仓库里的真实题集：60 道、6 类各 10 道、哈希为 64 位十六进制")
    void loadsRealDataset() {
        EvaluationDataset dataset = loader(new EvaluationProperties()).load();

        assertThat(dataset.name()).isEqualTo("cloudqi-internal-v1");
        assertThat(dataset.size()).isEqualTo(60);
        assertThat(dataset.corpus()).hasSize(7);

        Map<EvaluationCategory, Long> byCategory = dataset.countByCategory();
        for (EvaluationCategory category : EvaluationCategory.values()) {
            assertThat(byCategory.get(category))
                    .as("题型 %s 的题数", category)
                    .isEqualTo(10L);
        }

        // 哈希必须是 64 位小写 hex：它是"两次运行可比"的唯一凭据，
        // 长度或大小写不对会让比对逻辑静默失效
        assertThat(dataset.hash()).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("题集内容变化时哈希随之变化")
    void hashChangesWithContent(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, cases("""
                  - id: c1
                    category: DIRECT_FACT
                    question: 工时是几点？
                    evidence:
                      - document: doc.md
                        excerpt: 每日标准工作时段为 9:30 至 18:30
                """));

        String first = loader(dir).load().hash();

        writeCases(dir, cases("""
                  - id: c1
                    category: DIRECT_FACT
                    question: 工时是从几点到几点？
                    evidence:
                      - document: doc.md
                        excerpt: 每日标准工作时段为 9:30 至 18:30
                """));
        String second = loader(dir).load().hash();

        assertThat(second).isNotEqualTo(first);
    }

    @Test
    @DisplayName("excerpt 在语料里出现多次时必须拒绝：相关集合会虚高、Recall 被人为抬高")
    void rejectsDuplicateExcerpt(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, cases("""
                  - id: c1
                    category: DIRECT_FACT
                    question: 重复的句子是什么？
                    evidence:
                      - document: doc.md
                        excerpt: 重复出现的句子在这里
                """));

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("出现 2 次")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.EVALUATION_DATASET_INVALID);
    }

    @Test
    @DisplayName("excerpt 在语料里找不到时必须拒绝：那说明标注与语料已经对不上")
    void rejectsExcerptNotFound(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, cases("""
                  - id: c1
                    category: DIRECT_FACT
                    question: 不存在的句子？
                    evidence:
                      - document: doc.md
                        excerpt: 这句话在语料里根本不存在
                """));

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("找不到");
    }

    @Test
    @DisplayName("excerpt 含换行时必须拒绝：跨行片段会落进两个 chunk，两边都不完整")
    void rejectsMultilineExcerpt(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        // YAML 的 | 块标量保留换行，正好构造出"跨行 excerpt"
        writeCases(dir, cases("""
                  - id: c1
                    category: DIRECT_FACT
                    question: 跨行？
                    evidence:
                      - document: doc.md
                        excerpt: |-
                          第一段：公司每日标准工作时段
                          为 9:30 至 18:30。
                """));

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("含换行");
    }

    @Test
    @DisplayName("无答案题带 evidence 时必须拒绝：它不参与 Recall，写了只会误导")
    void rejectsEvidenceOnNonScorableCategory(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, cases("""
                  - id: c1
                    category: NO_ANSWER
                    question: 食堂几点开饭？
                    evidence:
                      - document: doc.md
                        excerpt: 每日标准工作时段为 9:30 至 18:30
                """));

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不应带 evidence");
    }

    @Test
    @DisplayName("可打分题型缺 evidence 时必须拒绝：它会被算进分母但永远得 0 分")
    void rejectsScorableCategoryWithoutEvidence(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, cases("""
                  - id: c1
                    category: DIRECT_FACT
                    question: 工时是几点？
                """));

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("需要 ground truth");
    }

    @Test
    @DisplayName("题集声明的语料文件不存在时必须拒绝")
    void rejectsMissingCorpusFile(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, """
                dataset: test-ds
                description: unit test
                corpus:
                  - 不存在的文档.md
                cases:
                  - id: c1
                    category: DIRECT_FACT
                    question: 工时是几点？
                    evidence:
                      - document: 不存在的文档.md
                        excerpt: 每日标准工作时段为 9:30 至 18:30
                """);

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("语料文件不存在");
    }

    @Test
    @DisplayName("题型拼错时必须拒绝，不能静默归到默认类")
    void rejectsUnknownCategory(@TempDir Path dir) throws IOException {
        prepareCorpus(dir);
        writeCases(dir, cases("""
                  - id: c1
                    category: PARAPHRSE
                    question: 工时是几点？
                    evidence:
                      - document: doc.md
                        excerpt: 每日标准工作时段为 9:30 至 18:30
                """));

        assertThatThrownBy(() -> loader(dir).load())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("unknown evaluation category");
    }

    // ------------------------------------------------------------------

    /** 默认走 classpath 的加载器（生产配置的默认值）。 */
    private static EvaluationDatasetLoader loader(EvaluationProperties properties) {
        return new EvaluationDatasetLoader(new DefaultResourceLoader(), properties);
    }

    /** 指向临时目录的加载器。 */
    private static EvaluationDatasetLoader loader(Path dir) {
        EvaluationProperties properties = new EvaluationProperties();
        properties.setDatasetLocation(dir.resolve("cases.yaml").toUri().toString());
        properties.setCorpusLocation(dir.resolve("corpus").toUri().toString());
        return loader(properties);
    }

    /**
     * 造一份最小语料。
     *
     * 第三段里的一句话刻意重复两次——那是"重复 excerpt"用例的被测材料。
     * 语料内容本身不重要，重要的是它同时满足：有唯一片段、有重复片段、
     * 有跨行的可能（两个自然段之间）。
     */
    private static void prepareCorpus(Path dir) throws IOException {
        Path corpus = Files.createDirectories(dir.resolve("corpus"));
        Files.writeString(corpus.resolve("doc.md"), """
                # 测试文档

                第一段：公司每日标准工作时段为 9:30 至 18:30。

                第二段：每月可补卡 3 次。

                第三段：重复出现的句子在这里。重复出现的句子在这里。
                """, StandardCharsets.UTF_8);
    }

    private static String cases(String casesBlock) {
        return """
                dataset: test-ds
                description: unit test
                corpus:
                  - doc.md
                cases:
                """ + casesBlock;
    }

    private static void writeCases(Path dir, String yaml) throws IOException {
        Files.writeString(dir.resolve("cases.yaml"), yaml, StandardCharsets.UTF_8);
    }
}
