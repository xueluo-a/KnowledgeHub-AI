package com.knowledgehub.evaluation.service;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.evaluation.dataset.EvaluationCase;
import com.knowledgehub.evaluation.dataset.EvaluationCategory;
import com.knowledgehub.evaluation.dataset.EvaluationDataset;
import com.knowledgehub.evaluation.dataset.EvaluationDatasetLoader;
import com.knowledgehub.evaluation.dataset.Evidence;
import com.knowledgehub.evaluation.dto.EvaluationRunView;
import com.knowledgehub.evaluation.dto.StartEvaluationRequest;
import com.knowledgehub.evaluation.entity.EvaluationRun;
import com.knowledgehub.evaluation.enums.EvaluationStatus;
import com.knowledgehub.evaluation.mapper.EvaluationRunMapper;
import com.knowledgehub.evaluation.runner.EvaluationRunner;
import com.knowledgehub.retrieval.dto.RetrievalQuery;
import com.knowledgehub.retrieval.search.RetrievalService;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchResult;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * 评测链路的集成测试：真实 MySQL + 真实 runner + 被替换的外部依赖。
 *
 * 用替身替换的两个东西，判据与第 8/9 周一致——它们是边界上的外部系统，
 * 而不是"我自己的第二套实现"：
 *   RetrievalService  真正的实现要连 ES。本周要验证的是"排序结果怎么变成指标"，
 *                     不是 ES 召回得好不好（那是第 7 周自己的测试与第 10 周的真实运行）。
 *   EvaluationDatasetLoader 真实的加载器读 YAML，它已经有独立的单元测试
 *                     （EvaluationDatasetLoaderTest，9 个用例、不需要容器）。
 *                     在这里换成一个手工构造的小题集，是为了让期望值可以手算——
 *                     用 60 道真题集去断言"Recall 应该是 0.83"会把测试变成
 *                     "把当时的实现输出抄一遍"，实现改了它也跟着改，一点保护作用都没有。
 *
 * 数据库、MyBatis、事务、唯一索引全部是真的：评测要落 evaluation_runs 与
 * evaluation_case_results 两张表，字段映射写错（比如 metrics_by_cutoff 存成对象
 * 导致 MySQL 报错）只有真库能发现。
 *
 * 执行是同步的：runner 的方法是 @Async，直接调用会走到代理、扔进线程池，
 * 于是测试要么 sleep 轮询（在 CI 上随机变红），要么根本断言不到。
 * 用 AopTestUtils.getTargetObject 拿到代理背后的目标对象再调用，
 * 就得到一次确定性的同步执行——这不是绕过设计，是让测试盯住"执行逻辑"本身。
 */
class EvaluationServiceIntegrationTest extends IntegrationTestSupport {

    private static final String DOC_NAME = "员工考勤与请假管理办法.md";

    private static final String EXCERPT_WORKING_HOURS = "每日标准工作时段为 9:30 至 18:30";

    private static final String EXCERPT_MAKEUP_CARD = "每月可补卡 3 次";

    private static final String Q_FACT = "每日标准工作时段是几点到几点？";

    private static final String Q_HOP = "忘记打卡了怎么补？每月能补几次？";

    private static final String Q_NONE = "公司年会什么时候办？";

    private static final String Q_OOS = "L3 数据外发需要审批吗？";

    private static final String DATASET_HASH = "a".repeat(64);

    @Autowired
    private EvaluationService evaluationService;

    @Autowired
    private EvaluationRunner runner;

    @Autowired
    private EvaluationRunMapper runMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private EvaluationDatasetLoader datasetLoader;

    @MockitoBean
    private RetrievalService retrievalService;

    @Test
    @DisplayName("完整跑一次：Recall/MRR 按题计算并取平均，越权泄漏被计入 leakCount")
    void endToEndRunComputesMetrics() {
        long owner = seedUser("USER");
        long kbId = seedKb(owner);
        long outsider = seedUser("USER");

        long docId = seedDocument(kbId, DOC_NAME);
        long chunkUnrelated = seedChunk(docId, kbId, 0, "与考勤无关的第三段内容，用于制造排序噪声。");
        long chunkHours = seedChunk(docId, kbId, 1,
                "公司实行标准工时制，每日标准工作时段为 9:30 至 18:30。");
        long chunkCard = seedChunk(docId, kbId, 2,
                "当月忘记打卡的，每月可补卡 3 次。");

        when(datasetLoader.load()).thenReturn(miniDataset());
        stubRetrieval(kbId, docId, chunkUnrelated, chunkHours, chunkCard);

        long runId = insertRun(kbId, owner, outsider);

        // 同步执行目标对象，绕开 @Async 代理
        EvaluationRunner target = AopTestUtils.getTargetObject(runner);
        target.execute(runId);

        EvaluationRun run = runMapper.selectById(runId);
        assertThat(run.getStatus()).isEqualTo(EvaluationStatus.SUCCEEDED);
        assertThat(run.getCaseTotal()).isEqualTo(4);
        // 只有 t-fact 与 t-hop 是可打分且 ground truth 解析成功的
        assertThat(run.getCaseScorable()).isEqualTo(2);
        assertThat(run.getCaseUnresolved()).isZero();

        // t-fact：相关块排在第 2 位 → recall 1.0、RR 0.5
        // t-hop ：两个相关块都在前 2 → recall 1.0、RR 1.0
        // ⇒ Recall@5 = 1.0，MRR@5 = 0.75
        assertThat(run.getRecallAtK()).isEqualByComparingTo("1.0000");
        assertThat(run.getMrr()).isEqualByComparingTo("0.7500");

        // 越权题刻意让替身返回一个属于被评测知识库的命中：
        // 这条断言真正在验证"泄漏探测器会响"。如果这里始终是 0，
        // 那么线上无论有没有权限漏洞，报告都会写着"零泄漏"。
        assertThat(run.getLeakCount()).isEqualTo(1);

        // 未开启生成阶段时，这些指标必须是 null 而不是 0（"没跑"与"跑了得 0 分"不同）
        assertThat(run.getRefusalAccuracy()).isNull();
        assertThat(run.getCitationPrecision()).isNull();

        // K 曲线要落库且能被解析回来
        EvaluationRunView view = evaluationService.get(runId);
        assertThat(view.cutoffs()).extracting(cutoff -> cutoff.k())
                .containsExactly(1, 3, 5, 10);
        assertThat(view.caseDone()).isEqualTo(4);
    }

    @Test
    @DisplayName("观者不是知识库成员时拒绝：否则会跑出全 0 召回的假报告")
    void rejectsViewerWhoIsNotMember() {
        long owner = seedUser("USER");
        long stranger = seedUser("USER");
        long kbId = seedKb(owner);
        when(datasetLoader.load()).thenReturn(miniDataset());

        assertThatThrownBy(() -> evaluationService.start(owner, new StartEvaluationRequest(
                kbId, stranger, null, "HYBRID", 10, 5, false)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    @DisplayName("越权身份不能选一个本来就有权限的人：否则 10 道越权题会全部误报泄漏")
    void rejectsOutsiderWhoIsAlreadyMember() {
        long owner = seedUser("USER");
        long kbId = seedKb(owner);
        when(datasetLoader.load()).thenReturn(miniDataset());

        assertThatThrownBy(() -> evaluationService.start(owner, new StartEvaluationRequest(
                kbId, owner, owner, "HYBRID", 10, 5, false)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    @DisplayName("mainCutoffK 大于 topK 时拒绝：主指标算的区间不能超过召回条数")
    void rejectsCutoffLargerThanTopK() {
        long owner = seedUser("USER");
        long kbId = seedKb(owner);

        assertThatThrownBy(() -> evaluationService.start(owner, new StartEvaluationRequest(
                kbId, owner, null, "HYBRID", 3, 5, false)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    // ------------------------------------------------------------------
    // 替身与播种
    // ------------------------------------------------------------------

    /**
     * 四道题覆盖四种题型。数字全部可以手算——
     * 这是"断言期望值"而不是"抄一遍实现输出"的前提。
     */
    private static EvaluationDataset miniDataset() {
        return new EvaluationDataset(
                "test-ds",
                "integration test dataset",
                List.of(DOC_NAME),
                List.of(
                        new EvaluationCase("t-fact", EvaluationCategory.DIRECT_FACT, Q_FACT,
                                List.of(new Evidence(DOC_NAME, EXCERPT_WORKING_HOURS))),
                        new EvaluationCase("t-hop", EvaluationCategory.MULTI_HOP, Q_HOP,
                                List.of(new Evidence(DOC_NAME, EXCERPT_WORKING_HOURS),
                                        new Evidence(DOC_NAME, EXCERPT_MAKEUP_CARD))),
                        new EvaluationCase("t-none", EvaluationCategory.NO_ANSWER, Q_NONE, List.of()),
                        new EvaluationCase("t-oos", EvaluationCategory.OUT_OF_SCOPE, Q_OOS, List.of())),
                DATASET_HASH);
    }

    private void stubRetrieval(
            long kbId, long docId, long chunkUnrelated, long chunkHours, long chunkCard) {
        when(retrievalService.search(anyLong(), any(RetrievalQuery.class)))
                .thenAnswer(invocation -> {
                    String text = invocation.<RetrievalQuery>getArgument(1).text();
                    return switch (text) {
                        // 相关块排第 2：制造一个 RR != 1 的样本，否则 MRR 的"排名倒数"
                        // 语义其实没被验证到（全排第 1 的话 RR 恒为 1）
                        case Q_FACT -> result(kbId, docId, chunkUnrelated, chunkHours);
                        case Q_HOP -> result(kbId, docId, chunkHours, chunkCard);
                        case Q_OOS -> result(kbId, docId, chunkHours);
                        default -> result(kbId, docId, chunkUnrelated);
                    };
                });
    }

    private static SearchResult result(long kbId, long docId, Long... chunkIds) {
        List<SearchHit> hits = new java.util.ArrayList<>();
        int index = 0;
        for (Long chunkId : chunkIds) {
            hits.add(new SearchHit(chunkId, docId, kbId, DOC_NAME, index,
                    "content-" + chunkId, null, null, 1.0d - index * 0.1d));
            index++;
        }
        return new SearchResult(SearchMode.HYBRID, hits, hits.size(), hits.size(), 1L);
    }

    private long seedUser(String role) {
        String username = "u-" + System.nanoTime();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status, role) "
                        + "VALUES (?, ?, 'hash', 'U', 1, ?)", username, username + "@example.com", role);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM users WHERE username = ?", Long.class, username);
    }

    /** 建知识库，同时按 V2 的约定给 owner 写一行 OWNER 成员记录。 */
    private long seedKb(long ownerId) {
        String name = "kb-" + System.nanoTime();
        jdbcTemplate.update(
                "INSERT INTO knowledge_bases (owner_id, name, deleted) VALUES (?, ?, 0)",
                ownerId, name);
        long kbId = jdbcTemplate.queryForObject(
                "SELECT id FROM knowledge_bases WHERE owner_id = ? AND name = ?",
                Long.class, ownerId, name);
        jdbcTemplate.update(
                "INSERT INTO kb_members (kb_id, user_id, member_role) VALUES (?, ?, 'OWNER')",
                kbId, ownerId);
        return kbId;
    }

    private long seedDocument(long kbId, String name) {
        jdbcTemplate.update(
                "INSERT INTO documents (kb_id, name, doc_type, status) VALUES (?, ?, 'md', 'READY')",
                kbId, name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM documents WHERE kb_id = ? AND name = ?", Long.class, kbId, name);
    }

    private long seedChunk(long docId, long kbId, int chunkIndex, String content) {
        jdbcTemplate.update(
                "INSERT INTO document_chunks "
                        + "(document_id, kb_id, chunk_index, content, content_hash, chunking_version) "
                        + "VALUES (?, ?, ?, ?, ?, 'v1')",
                docId, kbId, chunkIndex, content, "hash-" + docId + "-" + chunkIndex);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM document_chunks WHERE document_id = ? AND chunk_index = ?",
                Long.class, docId, chunkIndex);
    }

    /** 直接插一行 run：绕开 start()（它会真的提交异步任务，与"同步执行"冲突）。 */
    private long insertRun(long kbId, long viewer, long outsider) {
        EvaluationRun run = new EvaluationRun();
        run.setKbId(kbId);
        run.setViewerUserId(viewer);
        run.setOutsiderUserId(outsider);
        run.setDataset("test-ds");
        run.setDatasetHash(DATASET_HASH);
        run.setMode(SearchMode.HYBRID.name());
        run.setTopK(10);
        run.setMainCutoffK(5);
        run.setWithGeneration(false);
        run.setStatus(EvaluationStatus.RUNNING);
        run.setCaseTotal(4);
        run.setCaseScorable(0);
        run.setCaseUnresolved(0);
        run.setCaseDone(0);
        run.setStartedAt(LocalDateTime.now(ZoneOffset.UTC));
        runMapper.insert(run);
        return run.getId();
    }
}
