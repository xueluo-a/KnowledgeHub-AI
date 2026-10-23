package com.knowledgehub.knowledge.controller;

import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.knowledge.dto.KbCreateRequest;
import com.knowledgehub.knowledge.dto.KbQuery;
import com.knowledgehub.knowledge.dto.KbUpdateRequest;
import com.knowledgehub.knowledge.dto.KbView;
import com.knowledgehub.knowledge.service.KnowledgeBaseService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 知识库接口。
 *
 * 路径里带 v1：接口一旦被前端或第三方依赖，改形状就是破坏契约，
 * 版本号给了"并行维护新旧两版"的余地。
 *
 * 本类没有任何一行权限判断：认证由 SecurityConfig 的过滤器链保证，
 * 授权（第二层 ACL）由 Service 调 KbAccessGuard 完成。
 * Controller 越薄，越不会出现"某个接口忘了校验"的漏网。
 */
@RestController
@RequestMapping("/api/v1/kbs")
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;

    public KnowledgeBaseController(KnowledgeBaseService knowledgeBaseService) {
        this.knowledgeBaseService = knowledgeBaseService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<KbView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody KbCreateRequest request) {
        return ApiResponse.success(knowledgeBaseService.create(currentUserId(principal), request));
    }

    /**
     * 列表用 @ModelAttribute 接查询串（?page=1&size=20&sortBy=created_at&order=desc）。
     *
     * 为什么不用 @RequestParam 逐个声明：分页参数属于公共基类，
     * 逐个声明会导致每个新接口都要复制 4 个参数，新增字段时漏改。
     */
    @GetMapping
    public ApiResponse<PageResult<KbView>> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @ModelAttribute KbQuery query) {
        return ApiResponse.success(knowledgeBaseService.list(currentUserId(principal), query));
    }

    @GetMapping("/{kbId}")
    public ApiResponse<KbView> get(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId) {
        return ApiResponse.success(knowledgeBaseService.get(currentUserId(principal), kbId));
    }

    @PutMapping("/{kbId}")
    public ApiResponse<KbView> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @Valid @RequestBody KbUpdateRequest request) {
        return ApiResponse.success(
                knowledgeBaseService.update(currentUserId(principal), kbId, request));
    }

    /**
     * 删除成功返回 200 + 统一响应壳，而不是 204 No Content。
     *
     * 为什么放弃语义更准确的 204：
     *   204 按 RFC 不能带响应体，前端拿不到 code / requestId，
     *   "所有响应同构"这条约定就被打破了——前端一处要按 204 特判，
     *   而 requestId 恰恰是排查删除类问题时最需要的东西。
     */
    @DeleteMapping("/{kbId}")
    public ApiResponse<Void> delete(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId) {
        knowledgeBaseService.delete(currentUserId(principal), kbId);
        return ApiResponse.success();
    }

    /**
     * 从令牌里取用户ID。
     *
     * 理论上 principal 不会为空（SecurityConfig 的 anyRequest().authenticated() 已经拦住），
     * 这里保留判断是为了两件事：
     *   1) 将来若有人把某条路径改成 permitAll，这里能给出明确错误而不是 NPE；
     *   2) 让"userId 从哪来"这件事在每个接口上都是显式的一行，不依赖注解的隐式行为。
     */
    private static Long currentUserId(UserPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no principal in context");
        }
        return principal.id();
    }
}
