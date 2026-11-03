package com.knowledgehub.conversation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 提问请求。
 *
 * 为什么不接受 kbIds 参数：与第 7 周的 RetrievalQuery 同一个理由——
 *   检索范围由登录态推导（KbAccessGuard.listAccessibleKbIds），
 *   一旦允许客户端指定"在哪些库里查"，就必须校验"你指定的库你都有权访问"，
 *   而这个校验漏一处就是跨库越权。产品上也确实没有"跨库检索但不含某个有权库"的需求。
 *
 * 为什么保留 mode / topK 两个可选参数（而检索接口有、这里也有）：
 *   它们是开发与评测期的对照开关（第 10 周要跑 KEYWORD / VECTOR / HYBRID 三组）。
 *   不给客户端传就是走配置默认值，给了也不改变权限范围。
 *   注意 topK 在这里会被再截断一次（不超过 rag 配置的 topK），
 *   否则客户端传 100 就等于绕过"最多 8 条进上下文"的设计。
 *
 * @param question 本轮问题。500 字符上限与检索接口一致：
 *                 再长的"问题"已经是文档而不是问题，而且超长查询会让排序失去意义。
 * @param mode     检索模式，KEYWORD / VECTOR / HYBRID，大小写不敏感，缺省 HYBRID。
 * @param topK     召回条数，缺省取 rag 配置；超过配置值会被压回配置值。
 */
public record ChatRequest(
        @NotBlank(message = "question must not be blank")
        @Size(max = 500, message = "question must not exceed 500 characters")
        String question,

        String mode,

        Integer topK) {
}
