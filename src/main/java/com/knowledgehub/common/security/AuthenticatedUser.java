package com.knowledgehub.common.security;

/**
 * "当前请求已认证的身份"的最小契约。
 *
 * 为什么要在 common 里再定义一次，而不是直接让过滤器引用 auth 模块的 UserPrincipal：
 *   依赖方向不允许。auth 依赖 common（用 ApiResponse、ErrorCode、RequestContext），
 *   如果 common 反过来 import auth.security.UserPrincipal，两个包就成了循环依赖。
 *   包级循环依赖在 Java 里能编译通过（同一构件内），但它会让"common 是最底层、
 *   可以被任何模块安全依赖"这个前提失效——今天只是两个过滤器用它，
 *   明天就会有人在 common 里塞业务逻辑。
 *
 * 为什么不干脆用 Authentication#getName() 当作身份：
 *   UsernamePasswordAuthenticationToken 的 getName() 在 principal 不是
 *   UserDetails / Principal 时退化成 principal.toString()，
 *   而 UserPrincipal 是 record，toString 的结果是
 *   "UserPrincipal[id=7, username=alice, role=USER]"。
 *   把它当 Redis key 的一部分，既长又含空格与括号，
 *   而且一旦给 record 加字段，key 的构成就悄悄变了（老 key 变成孤儿，
 *   幂等记录与限流状态全部失效且没有报错）。
 *   显式取 id，key 的构成才是稳定的。
 *
 * 代价：auth 的 UserPrincipal 必须 implements 这个接口（一行改动）。
 *   这个代价换来的是一条单向依赖：common 定义契约，auth 实现它。
 */
public interface AuthenticatedUser {

    /** 用户主键。用于限流分桶与幂等键，不用于任何展示。 */
    Long id();

    /** 登录名。仅用于日志，不进 Redis key（改用户名会让限流状态漂移）。 */
    String username();
}
