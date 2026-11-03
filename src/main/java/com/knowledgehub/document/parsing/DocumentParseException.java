package com.knowledgehub.document.parsing;

/**
 * 文档解析失败（携带稳定的 error_code）。
 *
 * 为什么不用 BusinessException 而是单独建一个异常：
 *   BusinessException 走 HTTP 协议层（GlobalExceptionHandler 会把它转成响应），
 *   而解析发生在 MQ 消费者线程里，没有 HTTP 上下文。它携带的 error_code 不是
 *   给 HTTP 响应用的，而是写进 documents.error_code 字段，让"扫描件无文本"和
 *   "解析器崩溃"这类不同失败能被程序、被前端区分（比如前端看到 EMPTY_TEXT
 *   可以直接提示用户"换一份可复制的 PDF"，而不是笼统的"处理失败"）。
 *
 * 为什么会把 error_code 作为常量定义在这里：
 *   这些值要同时被"抛出方（handler）"和"读取方（DocumentTaskProcessor）"引用，
 *   散成字符串字面量会在两处漂移。集中定义，改一处即可。
 */
public class DocumentParseException extends RuntimeException {

    /** PDF 抽取出的文本为空（典型的扫描件：只有图片、没有文本层）。 */
    public static final String EMPTY_TEXT = "EMPTY_TEXT";

    /** 其他解析失败：文件损坏、编码异常、抽取器内部错误等。 */
    public static final String PARSE_FAILED = "PARSE_FAILED";

    private final String errorCode;

    public DocumentParseException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public DocumentParseException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
