package com.knowledgehub.knowledge.controller;

import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.knowledge.dto.KbMemberAddRequest;
import com.knowledgehub.knowledge.dto.KbMemberUpdateRequest;
import com.knowledgehub.knowledge.dto.KbMemberView;
import com.knowledgehub.knowledge.service.KbMemberService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 知识库成员接口。
 *
 * 为什么路径挂在 /kbs/{kbId}/members 而不是顶层 /members?kbId=：
 *   成员是知识库的子资源，生命周期完全依附于它——库删了成员行也跟着没意义。
 *   放在子路径下，看 URL 就知道"这个操作作用于某个库的成员集合"，
 *   也让将来"列出我所有的成员身份"这类反查接口有地方放（/members/mine）。
 *
 * 与 KnowledgeBaseController 分开而不是塞在一起：
 *   两个 Controller 的权限要求不同（知识库本体是 VIEWER/EDITOR/OWNER 三档，
 *   成员管理写操作全是 OWNER）。分开后"成员接口只有 OWNER 能写"这件事
 *   在一个文件里就能看完，不用在几十行方法之间来回确认。
 *
 * 成员标识用 {targetUserId} 而不是成员行主键，理由见 KbMemberView 的注释。
 */
@RestController
@RequestMapping("/api/v1/kbs/{kbId}/members")
public class KbMemberController {

    private final KbMemberService kbMemberService;

    public KbMemberController(KbMemberService kbMemberService) {
        this.kbMemberService = kbMemberService;
    }

    /**
     * 成员列表，OWNER 排最前。
     *
     * 只有 VIEWER 门槛：知道"谁也能看这个库"是成员身份的自然延伸，
     * 而且没有这条信息，用户无法判断自己该找谁申请更高权限。
     */
    @GetMapping
    public ApiResponse<List<KbMemberView>> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId) {
        return ApiResponse.success(kbMemberService.list(currentUserId(principal), kbId));
    }

    /**
     * 添加成员，仅 OWNER。返回 201 以与"创建了一个子资源"的语义对齐。
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<KbMemberView> add(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @Valid @RequestBody KbMemberAddRequest request) {
        return ApiResponse.success(
                kbMemberService.add(currentUserId(principal), kbId, request));
    }

    /**
     * 修改成员角色，仅 OWNER。
     *
     * 用 PUT 而不是 PATCH：这个接口只接受一个完整的 role 字段，
     * 语义是"把这个人的角色设为 X"，天然幂等，符合 PUT 的定义。
     */
    @PutMapping("/{targetUserId}")
    public ApiResponse<KbMemberView> updateRole(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @PathVariable Long targetUserId,
            @Valid @RequestBody KbMemberUpdateRequest request) {
        return ApiResponse.success(
                kbMemberService.updateRole(currentUserId(principal), kbId, targetUserId, request));
    }

    /**
     * 移除成员，仅 OWNER。允许移除自己（主动退出），但不能移除到 0 个 OWNER。
     *
     * 返回 200 + 统一响应壳而不是 204，理由同 KnowledgeBaseController.delete：
     * 204 不能带响应体，前端拿不到 code 与 requestId。
     */
    @DeleteMapping("/{targetUserId}")
    public ApiResponse<Void> remove(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @PathVariable Long targetUserId) {
        kbMemberService.remove(currentUserId(principal), kbId, targetUserId);
        return ApiResponse.success();
    }

    /**
     * 从令牌里取用户ID，与 KnowledgeBaseController 中的同名方法一致：
     * 即便 SecurityConfig 已经保证认证，仍显式判断一次，
     * 将来若某条路径被改成 permitAll，这里会给出明确错误而不是 NPE。
     */
    private static Long currentUserId(UserPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no principal in context");
        }
        return principal.id();
    }
}
