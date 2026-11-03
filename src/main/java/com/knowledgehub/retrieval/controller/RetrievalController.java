package com.knowledgehub.retrieval.controller;

import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.retrieval.dto.RetrievalQuery;
import com.knowledgehub.retrieval.dto.SearchResultView;
import com.knowledgehub.retrieval.search.RetrievalService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 检索接口（本周的验收入口；第 9 周的 RAG 问答会复用它背后的 RetrievalService）。
 *
 * 为什么用 POST 而不是 GET：
 *   查询文本可能很长（上限 500 字符），且未来会加"知识库范围、过滤条件"这类结构化参数，
 *   用 GET 就得把这些塞进 query string，一是长度受限，二是中文查询串在 URL 里
 *   被多编码一次很常见（前端 encodeURIComponent 之后网关再编一次），排查起来很烦。
 *   POST 用 JSON body，编码问题一次解决。
 *   "POST 做查询"不是 RESTful 洁癖问题，Elasticsearch 自己的 _search 也是 POST。
 *
 * 为什么没有 kbId 参数：
 *   见 RetrievalQuery 的注释——检索范围由登录态推导，客户端无权指定。
 *
 * 这个接口不在本期的"产品接口清单"里，它是开发期验证三种模式用的调试入口。
 * 第 9 周的产品形态是 /api/v1/conversations/{id}/messages，那个接口内部调 RetrievalService。
 */
@RestController
@RequestMapping("/api/v1/retrieval")
public class RetrievalController {

    private final RetrievalService retrievalService;

    public RetrievalController(RetrievalService retrievalService) {
        this.retrievalService = retrievalService;
    }

    @PostMapping("/search")
    public ApiResponse<SearchResultView> search(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody RetrievalQuery request) {
        return ApiResponse.success(
                SearchResultView.from(retrievalService.search(currentUserId(principal), request)));
    }

    /**
     * 从登录态取 userId，取不到就是 401。
     *
     * 为什么不用 SecurityContextHolder 直接取：
     *   @AuthenticationPrincipal 已经把它翻译成类型安全的 UserPrincipal，
     *   再走一次 SecurityContextHolder 只是把"当前用户"这个依赖又藏回隐式上下文里。
     *   第 1 周定的规矩是：Service 层收显式 userId 参数，身份只在 Controller 边界出现一次。
     */
    private static Long currentUserId(UserPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no principal in context");
        }
        return principal.id();
    }
}
