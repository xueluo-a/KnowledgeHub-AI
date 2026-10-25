package com.knowledgehub.document.enums;

import java.util.Locale;

/**
 * 允许上传的文档类型白名单。
 *
 * 为什么把"扩展名 → MIME"的映射做成枚举，而不是散在 Service 的 if-else 里：
 *   白名单一旦散落，加一个类型要改三处（校验、入库、第 6 周的解析器分发），
 *   漏一处的结果是"校验通过了但解析器不认识这个类型"，故障出现在几百行之外。
 *   收成枚举后，新增类型只改这一个文件，编译器会把所有 switch 的遗漏点报出来。
 *
 * 为什么只有 pdf / md / txt：
 *   这三种能被第 6 周的解析器完整吃下（PDFBox 抽文本、纯文本直读）。
 *   docx / xlsx 需要额外解析库，而项目技术栈里没有；html / epub 的清洗规则
 *   会显著拉长第 6 周的工作量，且对"企业知识库"这个场景收益不大。
 *   先把三种做到位，比支持十种但每种都有损要好。
 */
public enum DocumentType {

    /**
     * PDF：二进制格式，靠魔数 %PDF- 精确识别，这是四种校验里最可靠的一环。
     */
    PDF("pdf", "application/pdf"),

    /**
     * Markdown：纯文本，没有魔数，只能靠"扩展名声明 + 内容不含二进制特征"双重判断。
     * contentType 用 text/markdown（RFC 7763），而不是 text/plain ——
     * 浏览器据此决定是当纯文本显示还是下载，前端也能据此选渲染器。
     */
    MD("md", "text/markdown"),

    /**
     * 纯文本：同上，contentType 用 text/plain。
     */
    TXT("txt", "text/plain");

    private final String extension;

    private final String contentType;

    DocumentType(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    public String extension() {
        return extension;
    }

    public String contentType() {
        return contentType;
    }

    /**
     * 是否为文本类（非二进制）。
     *
     * 这个分类直接决定校验策略：
     *   二进制（PDF）→ 必须有魔数，没有就是伪造；
     *   文本（MD/TXT）→ 没有魔数可验，改为"必须不含二进制特征"的反向判断。
     * 把这条规则做成枚举的方法而不是校验器里的 if，是为了让第 5 周的类型分发
     * 也能复用它，避免"校验时算文本、分发时又算二进制"这种两套判断。
     */
    public boolean isTextBased() {
        return this != PDF;
    }

    /**
     * 按扩展名查找，找不到返回 null（由调用方决定怎么报错）。
     *
     * 为什么不在这里抛异常：扩展名非法时调用方要写"不支持的文件类型"，
     * 而这里连错误的原始值都不一定知道（filename 可能没有扩展名）。
     * 返回 null 让调用方保留完整的上下文信息，异常消息才写得出人话。
     */
    public static DocumentType fromExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return null;
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        for (DocumentType type : values()) {
            if (type.extension.equals(normalized)) {
                return type;
            }
        }
        return null;
    }

    /**
     * 从文件名取扩展名（不含点，小写）。
     *
     * 只认最后一个点之后的部分：`a.b.pdf` 的扩展名是 pdf，
     * 而不是 `b.pdf`。同时拒绝 `archive.tar.gz` 这种"看起来是 gz"的
     * 多层扩展名被误判成 zip —— 对白名单来说，取最后一段是唯一可行的规则。
     */
    public static String extensionOf(String filename) {
        if (filename == null) {
            return null;
        }
        int dot = filename.lastIndexOf('.');
        // dot <= 0 覆盖两种情况：没有点，以及 ".hidden"（点在最前面，不是扩展名）
        if (dot <= 0 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
