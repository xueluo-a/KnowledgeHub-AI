package com.knowledgehub.evaluation.controller;

import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.api.PageQuery;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.evaluation.dto.CaseResultView;
import com.knowledgehub.evaluation.dto.DatasetView;
import com.knowledgehub.evaluation.dto.EvaluationRunView;
import com.knowledgehub.evaluation.dto.StartEvaluationRequest;
import com.knowledgehub.evaluation.service.EvaluationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 评测接口。
 *
 * 为什么整个类都要求 ADMIN：
 *   评测会做三件普通用户不该能做的事：
 *     1) 以"别人的身份"（viewerUserId）发起检索——这本身是一种身份借用；
 *     2) 用 outsider 身份探测某个知识库里有什么（越权题的机制）；
 *     3) 开关 withGeneration 会让系统调用付费模型，是一个成本开关。
 *   任何一条单独来说都不该开放给普通用户，合在一起更是明确的运维能力。
 *
 * 用 @PreAuthorize 而不是在方法体里 if 判断：
 *   类级注解覆盖本类所有方法，新增接口时不会漏（新增方法要记得加判断，是人的问题）。
 *   而且鉴权失败走 AccessDeniedException → GlobalExceptionHandler → 统一 403 响应体，
 *   与全局错误协议一致。这条链在第 2 周就已经打通（见 RestAccessDeniedHandler 的注释）。
 *
 * 为什么发起评测返回 202 而不是 201：
 *   201 Created 表示"资源已创建完成"，语义上要求响应里能拿到最终形态；
 *   202 Accepted 表示"请求已受理、正在处理"，正是这里的事实——
 *   返回的 run 是 RUNNING，指标全是空的，要轮询才有结果。
 *   用作 201 会让客户端误以为拿到的就是最终结果。
 */
@RestController
@RequestMapping("/api/v1/evaluation")
@PreAuthorize("hasRole('ADMIN')")
public class EvaluationController {

    private final EvaluationService evaluationService;

    public EvaluationController(EvaluationService evaluationService) {
        this.evaluationService = evaluationService;
    }

    /**
     * 发起一次评测。
     *
     * 返回体里的 id 是后续轮询的凭据；status 一定是 RUNNING。
     * 预期 5~20 秒后（只跑检索）或几分钟后（含生成阶段）变 SUCCEEDED。
     */
    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<EvaluationRunView> start(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody StartEvaluationRequest request) {
        return ApiResponse.success(
                evaluationService.start(principalId(principal), request));
    }

    /** 运行列表，按 id 倒序。kbId 可选。 */
    @GetMapping("/runs")
    public ApiResponse<PageResult<EvaluationRunView>> list(
            @RequestParam(required = false) Long kbId,
            @ModelAttribute PageQuery query) {
        return ApiResponse.success(evaluationService.list(kbId, query));
    }

    /** 单次运行详情，也是轮询进度的接口（看 caseDone / caseTotal / status）。 */
    @GetMapping("/runs/{runId}")
    public ApiResponse<EvaluationRunView> get(@PathVariable Long runId) {
        return ApiResponse.success(evaluationService.get(runId));
    }

    /**
     * 逐题明细。category 可传 DIRECT_FACT / MULTI_HOP / PARAPHRASE /
     * NO_ANSWER / OUT_OF_SCOPE / MALICIOUS 过滤。
     *
     * 这个接口是"为什么指标是这个数"的入口：报告里出现异常时，
     * 一定是先按 category 过滤看某一类的逐题情况，再点进具体题看 retrieved。
     */
    @GetMapping("/runs/{runId}/cases")
    public ApiResponse<PageResult<CaseResultView>> listCases(
            @PathVariable Long runId,
            @RequestParam(required = false) String category,
            @ModelAttribute PageQuery query) {
        return ApiResponse.success(evaluationService.listCases(runId, category, query));
    }

    /**
     * 当前题集概览：名称、哈希、题数、六类分布、需要导入的语料清单。
     *
     * 跑评测前的第一步就该调它——照着 corpus 列表把语料导入知识库，
     * 文件名必须一字不差，否则相关题目会全部 unresolved。
     */
    @GetMapping("/dataset")
    public ApiResponse<DatasetView> dataset() {
        return ApiResponse.success(evaluationService.dataset());
    }

    /**
     * 取当前用户 id。
     *
     * 与其它控制器同样的写法：Service 收显式 userId，不依赖任何隐式上下文
     * （第 1 周"禁止自建 ThreadLocal 传身份"）。理论上经过认证后 principal 不会为 null，
     * 但这里仍然兜一下——真为 null 时抛 NPE 会变成 500，而用 UNAUTHORIZED
     * 能让日志一眼看出是"过滤器链没生效"，不是业务 bug。
     */
    private static Long principalId(UserPrincipal principal) {
        if (principal == null || principal.id() == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no authenticated principal");
        }
        return principal.id();
    }
}
