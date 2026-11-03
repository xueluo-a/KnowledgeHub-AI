package com.knowledgehub.common.web;

/**
 * 过滤器顺序常量。
 *
 * 为什么需要集中定义：Servlet 过滤器是一个扁平的、按 order 升序执行的链条，
 * "谁在谁前面"完全由几个数字决定，而这些数字本身没有任何语义。
 * 散落在各个 @Order 注解里时，调整顺序的唯一办法是"把两个数字都看一遍再比较"，
 * 而一旦有人用了 0、1 这类相邻值，中间就再也插不进新的过滤器。
 *
 * 关键事实：Spring Security 的过滤器链（FilterChainProxy）在 Boot 里注册为
 * order = -100（SecurityProperties.DEFAULT_FILTER_ORDER）。
 * 小于 -100 的过滤器跑在安全链之前（拿不到认证信息），
 * 大于 -100 的跑在之后（SecurityContext 里已经有身份）。
 *
 * 本项目的顺序：
 *   REQUEST_ID  （Integer.MIN_VALUE） 最早，让安全链的日志也带 requestId
 *   SECURITY    （-100）              JWT 解析，写入 SecurityContext
 *   RATE_LIMIT  （-90）               需要 userId，所以必须在安全链之后
 *   IDEMPOTENCY （-89）               需要 userId；放在限流之后，
 *                                     让"被限流拒绝的请求"不占用幂等记录
 *
 * 为什么不用 HttpSecurity.addFilterAfter(custom, XxxFilter.class)：
 *   Spring Security 6 的 addFilterAfter 要求参照类是注册在
 *   FilterOrderRegistration 里的标准过滤器，传入自定义类会抛
 *   IllegalArgumentException（"does not have a registered order"）。
 *   用它就得把参照点改成 JwtAuthenticationFilter（我们的自定义类），
 *   而那条路径依赖框架内部实现细节。直接用 Servlet 层的 order 更稳定。
 */
public final class WebFilterOrder {

    /** 请求追踪，最早执行。 */
    public static final int REQUEST_ID = Integer.MIN_VALUE;

    /** Spring Security 链的固定 order，此处只用于对照，不改它。 */
    public static final int SECURITY = -100;

    /** 限流：安全链之后，能拿到 userId。 */
    public static final int RATE_LIMIT = -90;

    /** 幂等：限流之后，避免被拒的请求留下幂等记录。 */
    public static final int IDEMPOTENCY = -89;

    private WebFilterOrder() {
    }
}
