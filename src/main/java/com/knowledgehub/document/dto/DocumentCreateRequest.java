package com.knowledgehub.document.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 创建文档元数据请求体。
 *
 * 第 3 周只接收元数据，不接收文件流：文件上传（MinIO、四重校验、SHA-256 摘要）
 * 在第 4 周实现。那时本类会被 DocumentUploadService 复用为"上传流程的前半步"，
 * 接口形状不会变。
 *
 * 为什么不接受 status 字段：
 *   状态只能由服务端推进。如果允许客户端传 status，用户可以直接把文档标成 READY，
 *   绕过整个解析与索引流程，检索时就会拿到一条"没有任何 chunk 的 READY 文档"。
 *   同理也不接受 docVersion、errorCode——它们都是流程产物，不是输入。
 *
 * docType 为什么在入口就限制成三种：
 *   第 4 周的四重校验（扩展名 / 真实内容类型 / 大小 / 数量）会做得更细，
 *   但"允许哪些类型"这个白名单从第一天就得有，否则等到第 4 周才收紧，
 *   期间写进库的脏类型要写数据修复脚本。
 *
 * 正则为什么写 (?i)：用户上传的文件名十有八九是「需求说明.PDF」这种大写扩展名。
 *   校验发生在 Service 归一化之前（Bean Validation 跑在参数绑定阶段），
 *   所以这里必须先允许大小写混写，再由 Service 统一转小写入库。
 *   如果只写 pdf|md|txt，大写扩展名的请求会在 400 被拦掉，
 *   而用户看到的错误是"文档类型只支持 pdf、md、txt"——他明明传的就是 PDF。
 */
public record DocumentCreateRequest(

        @NotBlank(message = "文档名称不能为空")
        @Size(max = 255, message = "文档名称长度不能超过 255")
        String name,

        @NotBlank(message = "文档类型不能为空")
        @Pattern(regexp = "(?i)(pdf|md|txt)", message = "文档类型只支持 pdf、md、txt")
        String docType) {
}
