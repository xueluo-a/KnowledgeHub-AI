package com.knowledgehub.retrieval.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 检索接口的入参。
 *
 * 为什么不接受 kbIds 参数、而是从登录态推导可访问的知识库：
 *   一旦允许客户端指定"在哪些库里查"，就必须在服务端校验"你指定的这些库你都有权访问"。
 *   这个校验只要写错一处，就是一个可以跨库读别人文档的漏洞。
 *   而产品形态上"在全部有权访问的库里检索"本来就是唯一的需求——
 *   没有"跨库检索但不含某个我有权访问的库"这种场景。
 *   把参数去掉，越权在结构上就不可能发生，比"加一道校验"更可靠。
 *
 * @param text  查询文本。500 字符上限：再长的"问题"已经不是问题，是文档；
 *              而且 BM25 对超长查询的分词结果会让相关性排序失去意义。
 * @param mode  检索模式，KEYWORD / VECTOR / HYBRID，大小写不敏感，缺省 HYBRID。
 * @param topK  返回条数，缺省取配置的 default-top-k；超过上限会被截断到 max-top-k。
 */
public record RetrievalQuery(
        @NotBlank(message = "text must not be blank")
        @Size(max = 500, message = "text must not exceed 500 characters")
        String text,

        String mode,

        Integer topK) {
}
