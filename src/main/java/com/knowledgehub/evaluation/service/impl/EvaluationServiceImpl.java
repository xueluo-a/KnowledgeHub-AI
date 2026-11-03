package com.knowledgehub.evaluation.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.common.api.PageQuery;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.evaluation.config.EvaluationProperties;
import com.knowledgehub.evaluation.dataset.EvaluationDataset;
import com.knowledgehub.evaluation.dataset.EvaluationDatasetLoader;
import com.knowledgehub.evaluation.dto.CaseResultView;
import com.knowledgehub.evaluation.dto.DatasetView;
import com.knowledgehub.evaluation.dto.EvaluationRunView;
import com.knowledgehub.evaluation.dto.StartEvaluationRequest;
import com.knowledgehub.evaluation.entity.EvaluationCaseResult;
import com.knowledgehub.evaluation.entity.EvaluationRun;
import com.knowledgehub.evaluation.enums.EvaluationStatus;
import com.knowledgehub.evaluation.mapper.EvaluationCaseResultMapper;
import com.knowledgehub.evaluation.mapper.EvaluationRunMapper;
import com.knowledgehub.evaluation.metric.CutoffMetrics;
import com.knowledgehub.evaluation.runner.EvaluationRunner;
import com.knowledgehub.evaluation.service.EvaluationService;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import com.knowledgehub.knowledge.entity.KnowledgeBase;
import com.knowledgehub.knowledge.mapper.KnowledgeBaseMapper;
import com.knowledgehub.retrieval.search.SearchMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

/**
 * 评测服务的实现。
 *
 * 这个类里没有任何 @Transactional，是有意的：
 *   一次评测要跑 60 次 ES 查询 + 可能的 60 次模型调用，耗时几分钟。
 *   把整段包进事务，等于让一个数据库连接被占住几分钟——连接池一般 10 个左右，
 *   同时来几次评测就能把整个应用的数据库访问拖死。
 *   而评测本来就不需要原子性：逐题结果各自独立落库，"跑到第 37 题失败"
 *   比"什么都没留下"有用得多（V9 脚本里写了这条的理由）。
 *   这与第 9 周把"模型调用"挤出事务是同一条原则，只是这里走得更彻底：
 *   连事务都不需要，因为写进去的每一条都是独立事实。
 *
 * 为什么这个类不做指标计算：
 *   计算在 EvaluationRunner 里，因为指标必须与"当次执行的检索结果"同时产生。
 *   如果把结果落库后再由本类汇总，中间会多一次读库，而且"汇总失败"会变成
 *   一个新的失败模式（数据在、指标空）。让执行者顺手汇总，少一个环节。
 */
@Service
public class EvaluationServiceImpl implements EvaluationService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationServiceImpl.class);

    /** 默认检索条数。必须 ≥ 配置里最大的 cutoff（默认 10），否则 K 曲线右端会被截平。 */
    private static final int DEFAULT_TOP_K = 10;

    /** 默认主指标 K。第 10 周的项目约定是 Recall@5 / MRR@5。 */
    private static final int DEFAULT_MAIN_CUTOFF_K = 5;

    private final EvaluationRunMapper runMapper;

    private final EvaluationCaseResultMapper caseResultMapper;

    private final EvaluationDatasetLoader datasetLoader;

    private final EvaluationRunner runner;

    private final EvaluationProperties properties;

    private final KnowledgeBaseMapper knowledgeBaseMapper;

    private final KbAccessGuard kbAccessGuard;

    private final ObjectMapper objectMapper;

    public EvaluationServiceImpl(
            EvaluationRunMapper runMapper,
            EvaluationCaseResultMapper caseResultMapper,
            EvaluationDatasetLoader datasetLoader,
            EvaluationRunner runner,
            EvaluationProperties properties,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KbAccessGuard kbAccessGuard,
            ObjectMapper objectMapper) {
        this.runMapper = runMapper;
        this.caseResultMapper = caseResultMapper;
        this.datasetLoader = datasetLoader;
        this.runner = runner;
        this.properties = properties;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.kbAccessGuard = kbAccessGuard;
        this.objectMapper = objectMapper;
    }

    @Override
    public EvaluationRunView start(Long adminUserId, StartEvaluationRequest request) {
        Long kbId = request.kbId();

        // 知识库必须存在且未被删除。selectById 走 @TableLogic，已删除的返回 null，
        // 于是"不存在"与"已删除"在这里自然合并成同一个 404——与第 3 周的约定一致。
        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        if (kb == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                    "knowledge base not found: " + kbId);
        }

        Long viewerUserId = request.viewerUserId() == null ? kb.getOwnerId() : request.viewerUserId();
        // 校验观者确实是这个库的成员。不做这一步，会跑出"全是 0 召回"的报告：
        // 检索层解析出的可访问库列表里没有这个 kbId，于是每道题都返回空结果，
        // 而报告上写的是"Recall@5 = 0.00"，看起来像检索彻底坏了。
        // 这不是防御性编程，是把一个"会误导决策的假结论"变成一个明确的 400/404。
        kbAccessGuard.requireRole(kbId, viewerUserId, KbRole.VIEWER);

        Long outsiderUserId = request.outsiderUserId();
        if (outsiderUserId != null) {
            if (kbAccessGuard.listAccessibleKbIds(outsiderUserId).contains(kbId)) {
                // 选了一个本来就能访问这个库的人当"越权测试对象"，
                // 那 10 道越权题会全部报"泄漏"——但那不是权限漏洞，是用例选错了。
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "outsiderUserId 对知识库 " + kbId + " 已有访问权限，"
                                + "无法用作越权测试身份，请换一个非成员账号");
            }
        }

        int topK = request.topK() == null ? defaultTopK() : request.topK();
        int mainCutoffK = request.mainCutoffK() == null ? DEFAULT_MAIN_CUTOFF_K : request.mainCutoffK();
        if (mainCutoffK > topK) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "mainCutoffK(" + mainCutoffK + ") 不能大于 topK(" + topK
                            + ")：主指标算的排名区间不能超过实际召回的条数");
        }
        SearchMode mode = SearchMode.parse(request.mode());
        boolean withGeneration = Boolean.TRUE.equals(request.withGeneration());

        // 先加载题集：既做校验，也拿到 hash。题集有问题时在这里就 422，
        // 不会先插一行 RUNNING 再失败——那会留下一条永远查不出原因的空运行记录。
        EvaluationDataset dataset = datasetLoader.load();
        if (dataset.needsOutsider() && outsiderUserId == null) {
            log.warn("evaluation dataset needs outsider identity but none provided: "
                    + "OUT_OF_SCOPE cases will be skipped, dataset={}", dataset.name());
        }

        EvaluationRun run = new EvaluationRun();
        run.setKbId(kbId);
        run.setViewerUserId(viewerUserId);
        run.setOutsiderUserId(outsiderUserId);
        run.setDataset(dataset.name());
        run.setDatasetHash(dataset.hash());
        run.setMode(mode.name());
        run.setTopK(topK);
        run.setMainCutoffK(mainCutoffK);
        run.setWithGeneration(withGeneration);
        run.setStatus(EvaluationStatus.RUNNING);
        run.setCaseTotal(dataset.size());
        run.setCaseScorable(0);
        run.setCaseUnresolved(0);
        run.setCaseDone(0);
        run.setStartedAt(LocalDateTime.now(ZoneOffset.UTC));
        runMapper.insert(run);

        log.info("evaluation run accepted: runId={}, admin={}, kbId={}, viewer={}, outsider={}, "
                        + "mode={}, topK={}, mainK={}, generation={}, dataset={}, cases={}",
                run.getId(), adminUserId, kbId, viewerUserId, outsiderUserId,
                mode, topK, mainCutoffK, withGeneration, dataset.name(), dataset.size());

        try {
            runner.execute(run.getId());
        } catch (RejectedExecutionException e) {
            // 线程池满了（默认队列容量 2）。把已经写进去的 RUNNING 行改成 FAILED，
            // 否则它会永远停在 RUNNING，让轮询的人以为还在跑。
            // 调用方拿到 409，语义是"当前状态冲突，稍后重试"。
            EvaluationRun failed = new EvaluationRun();
            failed.setId(run.getId());
            failed.setStatus(EvaluationStatus.FAILED);
            failed.setErrorMessage("评测执行队列已满，本次运行未开始");
            failed.setFinishedAt(LocalDateTime.now(ZoneOffset.UTC));
            runMapper.updateById(failed);
            throw new BusinessException(ErrorCode.CONFLICT,
                    "已有评测任务在执行或排队，请稍后重试");
        }

        return EvaluationRunView.from(run, List.of());
    }

    @Override
    public EvaluationRunView get(Long runId) {
        EvaluationRun run = runMapper.selectById(runId);
        if (run == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                    "evaluation run not found: " + runId);
        }
        return EvaluationRunView.from(run, parseCutoffs(run.getMetricsByCutoff()));
    }

    @Override
    public PageResult<EvaluationRunView> list(Long kbId, PageQuery query) {
        Page<EvaluationRun> page = new Page<>(query.resolvePage(), query.resolveSize());
        // 排序固定 id 倒序，不开放 sortBy。理由与会话列表相同：
        // 评测记录只在"最近几次"这个语境下有意义，支持按任意列排序会让
        // page/size 之外的排序参数成为一个需要白名单维护的新面。
        IPage<EvaluationRun> result = runMapper.selectPage(page,
                Wrappers.<EvaluationRun>lambdaQuery()
                        .eq(kbId != null, EvaluationRun::getKbId, kbId)
                        .orderByDesc(EvaluationRun::getId));

        List<EvaluationRunView> views = result.getRecords().stream()
                .map(run -> EvaluationRunView.from(run, parseCutoffs(run.getMetricsByCutoff())))
                .toList();
        return PageResult.of(views, result.getTotal(), query);
    }

    @Override
    public PageResult<CaseResultView> listCases(Long runId, String category, PageQuery query) {
        // 校验运行存在：不校验的话，"runId 写错"会返回空列表，
        // 而空列表和"这次运行真的没有逐题结果"无法区分。
        if (runMapper.selectById(runId) == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                    "evaluation run not found: " + runId);
        }

        String normalizedCategory = StringUtils.hasText(category)
                ? category.trim().toUpperCase()
                : null;

        Page<EvaluationCaseResult> page = new Page<>(query.resolvePage(), query.resolveSize());
        IPage<EvaluationCaseResult> result = caseResultMapper.selectPage(page,
                Wrappers.<EvaluationCaseResult>lambdaQuery()
                        .eq(EvaluationCaseResult::getRunId, runId)
                        .eq(normalizedCategory != null,
                                EvaluationCaseResult::getCategory, normalizedCategory)
                        // 按 id 升序 = 按题集顺序。复盘时"从第 1 题往后翻"比
                        // "按指标排序"更有用：你想看的是完整的一条一条，而不是挑最差的。
                        .orderByAsc(EvaluationCaseResult::getId));

        List<CaseResultView> views = result.getRecords().stream()
                .map(CaseResultView::from)
                .toList();
        return PageResult.of(views, result.getTotal(), query);
    }

    @Override
    public DatasetView dataset() {
        return DatasetView.from(datasetLoader.load());
    }

    /**
     * 默认 topK：取"配置里最大的 cutoff"和 10 的较大者。
     *
     * 为什么不是写死 10：cutoffs 是配置项，有人可能配成 1,3,5,10,20 想看更长的曲线。
     *   这时若 topK 仍是 10，effectiveCutoffs 会把 20 裁掉，曲线上就少一个点，
     *   而配置里明明写了——这种"我配了但没生效"最难查。
     * 为什么还要和不小于 10：cutoffs 配成 1,3 时（只想看前三条准不准），
     *   topK 也该留出余量，否则"召回不足"和"K 太小"会混在一起。
     * 上限由 RetrievalProperties.maxTopK 在检索层兜住，这里不做二次截断。
     */
    private int defaultTopK() {
        int maxCutoff = properties.getCutoffs().stream()
                .filter(cutoff -> cutoff != null && cutoff > 0)
                .mapToInt(Integer::intValue)
                .max()
                .orElse(DEFAULT_TOP_K);
        return Math.max(DEFAULT_TOP_K, maxCutoff);
    }

    /**
     * 解析落库的 K 曲线 JSON。
     *
     * 解析失败返回空列表而不是抛异常：曲线是"附加信息"，
     * 主指标 recallAtK / mrr 是单独两列。曲线坏了不该让整个查询接口 500——
     * 那会把"少了一张图"放大成"评测结果完全看不到"。
     */
    private List<CutoffMetrics> parseCutoffs(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<CutoffMetrics>>() {
            });
        } catch (Exception e) {
            log.warn("failed to parse metrics_by_cutoff, returning empty curve: {}",
                    e.getMessage());
            return List.of();
        }
    }
}
