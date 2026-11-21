package com.knowledgehub.auth.controller;

import com.knowledgehub.auth.dto.UserBriefView;
import com.knowledgehub.auth.service.UserDirectoryService;
import com.knowledgehub.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户目录接口：给"选人"场景用。
 *
 * 为什么路径是 /api/v1/users 而不是 /api/v1/kbs/{kbId}/members/candidates：
 *   用户是全局资源，不属于任何知识库。挂在知识库下面会让两个概念耦合——
 *   将来"分享会话""指派评审人"都要选人，到时候要么复制一份接口，
 *   要么被迫先造一个知识库。路径按资源本性走，比按当前调用场景走活得久。
 *
 * 这个接口没有显式的权限注解：
 *   SecurityConfig 里 anyRequest().authenticated() 已经保证未登录访问拿不到 401 以外的东西，
 *   而"能搜到同事"在单组织模型里不需要额外的角色门槛。
 *   真正的约束在 Service 里：只返回启用用户 + 硬上限 20 条。
 */
@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserDirectoryService userDirectoryService;

    public UserController(UserDirectoryService userDirectoryService) {
        this.userDirectoryService = userDirectoryService;
    }

    /**
     * 按关键字搜索用户。
     *
     * @param keyword 匹配 username 或 displayName，可省略（省略时返回前若干启用用户）
     * @param limit   期望条数，服务端按 1~20 截断，可省略
     */
    @GetMapping
    public ApiResponse<List<UserBriefView>> search(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer limit) {
        return ApiResponse.success(userDirectoryService.search(keyword, limit));
    }
}
