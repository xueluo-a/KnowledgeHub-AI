package com.knowledgehub.evaluation.service;

import com.knowledgehub.common.api.PageQuery;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.evaluation.dto.CaseResultView;
import com.knowledgehub.evaluation.dto.DatasetView;
import com.knowledgehub.evaluation.dto.EvaluationRunView;
import com.knowledgehub.evaluation.dto.StartEvaluationRequest;

/**
 * 评测的业务入口。
 *
 * 为什么"发起"与"执行"分在两个类（EvaluationService / EvaluationRunner）：
 *   发起是 HTTP 线程上的短操作（校验 + 落一行 + 交给线程池），
 *   执行是后台线程上的长操作。放在同一个类里，@Async 会因为类内自调用而失效
 *   （Spring 的代理只在外部调用时生效），结果是接口同步卡几分钟。
 *   分成两个 bean，不只是"代码整洁"，是让注解真的生效。
 */
public interface EvaluationService {

    /**
     * 发起一次评测。立即返回 RUNNING 状态的运行记录，实际执行在后台线程池里。
     *
     * @param adminUserId 发起人（仅用于日志与审计；鉴权已由 @PreAuthorize 在入口完成）
     * @throws com.knowledgehub.common.exception.BusinessException
     *         知识库不存在 / 观者不是成员（404），参数不合法（400），题集不合法（422）
     */
    EvaluationRunView start(Long adminUserId, StartEvaluationRequest request);

    /** 查询一次运行（轮询进度也走这里）。 */
    EvaluationRunView get(Long runId);

    /** 运行列表，按 id 倒序。kbId 为空表示不限定知识库。 */
    PageResult<EvaluationRunView> list(Long kbId, PageQuery query);

    /** 一次运行下的逐题明细，可按题型过滤。 */
    PageResult<CaseResultView> listCases(Long runId, String category, PageQuery query);

    /** 当前加载到的题集概览（含需要导入的语料清单）。 */
    DatasetView dataset();
}
