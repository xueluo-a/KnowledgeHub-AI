package com.knowledgehub.knowledge.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建知识库请求体。
 *
 * owner 为什么不在请求体里：
 *   归属人只能来自令牌。一旦允许客户端指定 ownerId，就等于允许"以别人名义建库"，
 *   是最典型的越权漏洞。
 *
 * name 的长度上限 128 与 DDL 一致：
 *   应用层不校验的话，超长名字会一路走到数据库才报 Data too long，
 *   用户看到的是 500 而不是"名字太长"。边界校验放在入口，错误信息才对得起用户。
 */
public record KbCreateRequest(

        @NotBlank(message = "知识库名称不能为空")
        @Size(max = 128, message = "知识库名称长度不能超过 128")
        String name,

        @Size(max = 512, message = "知识库简介长度不能超过 512")
        String description) {
}
