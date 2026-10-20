package com.knowledgehub.auth.security;

/**
 * 已认证用户的身份快照，来自 access token 的 claims。
 *
 * 为什么不直接放 User 实体进 SecurityContext：
 *   实体带 passwordHash 字段，一旦被日志、调试器或某个 toString 打印出来就是事故；
 *   而且每次请求都查库会白白多一次 IO——JWT 的意义正是"令牌自证身份，不必查库"。
 *
 * 为什么不实现 UserDetails：
 *   UserDetails 是给 DaoAuthenticationProvider 用的。本项目登录是手动校验密码
 *   （见 AuthService.login），不走 provider 链，所以不需要背这个接口的 7 个方法。
 *   将来如果换成 AuthenticationManager 方案，再让这个类实现 UserDetails 即可。
 */
public record UserPrincipal(Long id, String username, String role) {
}
