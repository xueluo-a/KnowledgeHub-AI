package com.knowledgehub.document.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Content-Disposition 构造的单元测试。
 *
 * 这个类看起来只是拼字符串，但它有两个真实风险：
 *   ① 文件名里带 `"` 或 `\` 会破坏 header 结构（响应头注入）；
 *   ② 中文文件名不做 RFC 5987 编码，浏览器会显示成一串下划线或直接下载失败。
 * 两条都用具体字符串断言，而不是"能跑就行"。
 */
class DownloadDispositionTest {

    @Test
    void shouldEmitBothPlainAndExtendedFilenameForAsciiName() {
        String value = DownloadDisposition.of("report.pdf");
        assertEquals("attachment; filename=\"report.pdf\"; filename*=UTF-8''report.pdf", value);
    }

    @Test
    void shouldPercentEncodeChineseFilenamePerRfc5987() {
        String value = DownloadDisposition.of("需求.pdf");

        // 需 = U+9700 → E9 9C 80；求 = U+6C42 → E6 B1 82；点号属于 attr-char，不编码
        assertTrue(value.contains("filename*=UTF-8''%E9%9C%80%E6%B1%82.pdf"), value);
        // ASCII 降级部分：两个中文字符各占一个下划线，保证老客户端至少能下载
        assertTrue(value.contains("filename=\"__.pdf\""), value);
    }

    @Test
    void shouldEscapeQuotesAndBackslashesInFallback() {
        String value = DownloadDisposition.of("a\"b\\c.txt");
        assertTrue(value.contains("filename=\"a\\\"b\\\\c.txt\""), value);
    }

    @Test
    void shouldEncodeSpaceAsPercent20NotPlus() {
        // URLEncoder 会把空格变成 '+'，而 header 里的 '+' 是字面加号 —— 这是最常见的实现错误
        String value = DownloadDisposition.of("a b.txt");
        assertTrue(value.contains("a%20b.txt"), value);
        assertTrue(!value.contains("a+b.txt"), value);
    }

    @Test
    void shouldRejectBlankFilename() {
        assertThrows(IllegalArgumentException.class, () -> DownloadDisposition.of(""));
        assertThrows(IllegalArgumentException.class, () -> DownloadDisposition.of(null));
    }

    @Test
    void filenameForShouldAppendMissingExtension() {
        // 第 3 周的 JSON 接口允许 name 不带扩展名，下载时要靠 docType 补齐，
        // 否则操作系统不知道该用哪个程序打开
        assertEquals("产品需求.pdf", DownloadDisposition.filenameFor("产品需求", "pdf"));
        assertEquals("产品需求.md", DownloadDisposition.filenameFor("产品需求", "MD"));
        // 已经有扩展名时原样返回，不要变成 "a.pdf.pdf"
        assertEquals("a.pdf", DownloadDisposition.filenameFor("a.pdf", "pdf"));
        // 类型未知时不做猜测
        assertEquals("a", DownloadDisposition.filenameFor("a", "unknown"));
        // 名字全是空白时给一个兜底名，并按类型补扩展名 —— 不能返回空字符串，
        // 否则 Content-Disposition 里会出现 filename=""，部分浏览器会直接放弃下载
        assertEquals("document.pdf", DownloadDisposition.filenameFor("  ", "pdf"));
    }
}
