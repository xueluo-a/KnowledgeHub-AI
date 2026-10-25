package com.knowledgehub.document.storage;

import com.knowledgehub.document.enums.DocumentType;

import java.nio.charset.StandardCharsets;

/**
 * 构造下载响应的 Content-Disposition。
 *
 * 为什么必须由服务端生成、并且放进签名里：
 *   对象 key 是随机十六进制，浏览器从预签名 URL 下载时文件名叫
 *   `6f1c0b9e4d7a4c9b8e2f1a3d5c7b9e0f.pdf` —— 用户完全看不出这是什么。
 *   用 S3 的 response-content-disposition 参数可以覆盖响应头，
 *   但这个参数参与签名，前端改一个字节签名就失效，因此只能服务端拼。
 *
 * 为什么同时给 filename 和 filename*：
 *   RFC 6266 规定：非 ASCII 文件名要用 filename*（RFC 5987 的
 *   `UTF-8''<百分号编码>` 形式），而老客户端只认 filename。
 *   两个都给，浏览器优先用 filename*（中文正确），
 *   不支持的客户端退回 filename（ASCII 降级，至少能下载）。
 *   只给 filename*：老客户端拿到乱码文件名或直接失败；
 *   只给 filename：中文文件名变成一串下划线。
 *
 * 为什么不用 URLEncoder 做百分号编码：
 *   URLEncoder 是为 x-www-form-urlencoded 设计的，它把空格编码成 `+`
 *   （在 header 里 `+` 是字面加号，不是空格），并且不编码 `*`；
 *   而 RFC 5987 的 attr-char 集合不含 `*`。用它会导致文件名里带 `+` 或 `*` 时出错。
 */
public final class DownloadDisposition {

    /**
     * RFC 5987 attr-char 允许的字符集合。
     * 定义的字符直接输出，其余一律百分号编码，这是最保守也最兼容的做法。
     */
    private static final String ATTR_CHAR_EXTRA = "!#$&+-.^_`|~";

    private DownloadDisposition() {
    }

    /**
     * 生成形如：
     * {@code attachment; filename="doc.pdf"; filename*=UTF-8''%E9%9C%80%E6%B1%82.pdf}
     *
     * attachment 而不是 inline：知识库里的文件一律下载，不在浏览器内联渲染。
     * 原因是内联渲染 PDF 会执行 PDF 阅读器（历史上有大量解析器漏洞），
     * 而且内联打开的页面里，同源策略对本地文件的保护更弱。
     */
    public static String of(String filename) {
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException("filename must not be blank");
        }
        return "attachment; filename=\"" + asciiFallback(filename) + "\"; filename*=UTF-8''"
                + percentEncode(filename);
    }

    /**
     * 按 documents 里存的名字与类型推导下载文件名。
     *
     * 为什么可能要补扩展名：第 3 周的 JSON 接口允许 name 不带扩展名
     * （用户写"产品需求"而不是"产品需求.pdf"），而下载时没有扩展名，
     * 操作系统的"打开方式"就失效了。docType 是权威的，用它补齐。
     */
    public static String filenameFor(String name, String docType) {
        String safeName = name == null || name.isBlank() ? "document" : name;
        if (DocumentType.extensionOf(safeName) != null) {
            return safeName;
        }
        DocumentType type = DocumentType.fromExtension(docType);
        return type == null ? safeName : safeName + "." + type.extension();
    }

    /**
     * ASCII 降级版本：非可见 ASCII 一律替换成下划线，双引号与反斜杠转义。
     *
     * 必须转义 `"` 和 `\`：它们是 quoted-string 的定界符与转义符，
     * 一个文件名里带 `"` 就能让整个 header 的结构错乱（响应头注入的经典入口）。
     */
    static String asciiFallback(String filename) {
        StringBuilder sb = new StringBuilder(filename.length());
        for (int i = 0; i < filename.length(); i++) {
            char c = filename.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20 || c > 0x7E) {
                // 非 ASCII（中文、emoji）与控制字符：下划线占位，保证长度与可读性
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * RFC 5987 的百分号编码：先按 UTF-8 取字节，再对 attr-char 之外的字节编码。
     */
    static String percentEncode(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (byte b : bytes) {
            int unsigned = b & 0xFF;
            if (isAttrChar(unsigned)) {
                sb.append((char) unsigned);
            } else {
                sb.append('%')
                        .append(Character.toUpperCase(Character.forDigit((unsigned >> 4) & 0xF, 16)))
                        .append(Character.toUpperCase(Character.forDigit(unsigned & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    private static boolean isAttrChar(int c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
            return true;
        }
        return ATTR_CHAR_EXTRA.indexOf(c) >= 0;
    }
}
