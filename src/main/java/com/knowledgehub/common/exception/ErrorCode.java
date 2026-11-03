package com.knowledgehub.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 对外错误码：只能新增，不能修改已有条目的 code 与 HttpStatus。
 * 前端按 code 做分支，改一个字母就等于破坏契约。
 */
public enum ErrorCode {

    VALIDATION_ERROR(
            "VALIDATION_ERROR",
            "请求参数校验失败",
            HttpStatus.BAD_REQUEST
    ),
    BAD_REQUEST(
            "BAD_REQUEST",
            "请求格式不正确",
            HttpStatus.BAD_REQUEST
    ),
    UNAUTHORIZED(
            "UNAUTHORIZED",
            "未认证或认证已失效",
            HttpStatus.UNAUTHORIZED
    ),
    TOKEN_EXPIRED(
            "TOKEN_EXPIRED",
            "访问令牌已过期",
            HttpStatus.UNAUTHORIZED
    ),
    TOKEN_INVALID(
            "TOKEN_INVALID",
            "访问令牌无效",
            HttpStatus.UNAUTHORIZED
    ),
    FORBIDDEN(
            "FORBIDDEN",
            "没有执行该操作的权限",
            HttpStatus.FORBIDDEN
    ),
    RESOURCE_NOT_FOUND(
            "RESOURCE_NOT_FOUND",
            "请求的资源不存在",
            HttpStatus.NOT_FOUND
    ),
    CONFLICT(
            "CONFLICT",
            "请求与当前资源状态冲突",
            HttpStatus.CONFLICT
    ),
    /**
     * 413。单个文件或整个请求超过体积上限。
     *
     * 为什么不用 400：413 是 HTTP 里专为"载荷过大"定义的状态码，
     * 前端和 Nginx 这类中间层能直接按状态码做特殊处理（比如不再重试）。
     * 而且上传超限是部署层面的事实（multipart 上限配多少就是多少），
     * 与"参数写错了"不是一类问题。
     */
    PAYLOAD_TOO_LARGE(
            "PAYLOAD_TOO_LARGE",
            "文件超过大小限制",
            HttpStatus.PAYLOAD_TOO_LARGE
    ),
    /**
     * 415。声明的扩展名与实际内容不符，或类型不在白名单内。
     *
     * 这个码的存在意义是"让前端能区分两种失败"：
     *   415 → 换一个文件（类型不对，重试无用）
     *   400 → 改一下请求（参数缺失、文件为空等）
     * 如果统一回 400，前端只能把两种情况合并成"上传失败"，用户不知道该干什么。
     */
    UNSUPPORTED_MEDIA_TYPE(
            "UNSUPPORTED_MEDIA_TYPE",
            "不支持的文件类型",
            HttpStatus.UNSUPPORTED_MEDIA_TYPE
    ),
    INTERNAL_ERROR(
            "INTERNAL_ERROR",
            "服务器内部错误",
            HttpStatus.INTERNAL_SERVER_ERROR
    ),
    /**
     * 503。模型服务调用失败（超时、限流、鉴权失效、返回空内容）。
     *
     * 为什么单独一个码，而不是并进 INTERNAL_ERROR：
     *   两者的责任方完全不同。INTERNAL_ERROR 是我们的 bug，监控上要按"代码缺陷"排查；
     *   503 是上游依赖不可用，处理方式是"等一下再试"或"联系模型供应商"。
     *   合成一个码之后，告警值班看到 500 涨了无法判断该翻自己的日志还是去看第三方状态页。
     *
     * 为什么拒答（知识库里没有相关内容）不在这里：
     *   拒答是产品的正常输出，走 200 + refused=true。理由写在 RefusalReason 的注释里。
     *   这个码只覆盖"我们没能拿到模型回答"——那时确实什么都没能给用户。
     *
     * 为什么不是 504：504 专指"作为网关/代理时上游超时"，我们是调用方；
     * 而且这里还包括 429 限流与 key 失效，它们都不是超时。
     */
    LLM_UNAVAILABLE(
            "LLM_UNAVAILABLE",
            "问答模型暂时不可用，请稍后重试",
            HttpStatus.SERVICE_UNAVAILABLE
    ),
    /**
     * 422。评测集内容自相矛盾：片段在语料里找不到、同一片段出现多次、
     * 题型与证据不匹配、语料文件缺失等。
     *
     * 为什么新增一个码，而不是复用 VALIDATION_ERROR：
     *   VALIDATION_ERROR 的语义是"调用方传的参数不合法"——用户改一下输入就能过。
     *   题集问题不是请求参数，而是一份部署期资产与语料/代码对不上，
     *   要改的是文件不是请求。混用一个码，监控上就分不清"有人传错了参数"
     *   和"我们发布的题集是坏的"，而这两件事的处置人在两个不同的岗位。
     *   而且这个码的 message 需要具体到"哪一题、哪个片段、为什么不行"，
     *   与 FieldViolation 拼出来的字段级提示是两种形状。
     *
     * 为什么是 422 而不是 500：
     *   请求本身合法，是我们手上的资产不合格，属于"语义正确但无法处理"。
     *   用 422 能让告警规则继续只盯 5xx（真故障），不会被"题集写错了"污染。
     */
    EVALUATION_DATASET_INVALID(
            "EVALUATION_DATASET_INVALID",
            "评测集内容不合法，无法执行评测",
            HttpStatus.UNPROCESSABLE_ENTITY
    );

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;

    ErrorCode(
            String code,
            String message,
            HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }
}
