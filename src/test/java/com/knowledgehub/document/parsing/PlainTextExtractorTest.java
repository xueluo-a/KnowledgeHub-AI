package com.knowledgehub.document.parsing;

import com.knowledgehub.document.enums.DocumentType;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PlainTextExtractor 的单元测试：MD / TXT 直读。
 */
class PlainTextExtractorTest {

    private final PlainTextExtractor extractor = new PlainTextExtractor();

    @Test
    void extractsMarkdownText() {
        String md = "# 标题\n\n正文内容。";
        ExtractedText result = extractor.extract(
                new ByteArrayInputStream(md.getBytes(StandardCharsets.UTF_8)));

        assertEquals(1, result.pages().size());
        assertFalse(result.paged(), "MD 无页码语义");
        assertTrue(result.pages().get(0).text().contains("# 标题"));
        assertTrue(result.pages().get(0).text().contains("正文内容。"));
    }

    @Test
    void extractsTxtText() {
        String txt = "纯文本内容";
        ExtractedText result = extractor.extract(
                new ByteArrayInputStream(txt.getBytes(StandardCharsets.UTF_8)));

        assertFalse(result.paged());
        assertTrue(result.pages().get(0).text().contains("纯文本内容"));
    }

    @Test
    void supportsMdAndTxt() {
        assertTrue(extractor.supports(DocumentType.MD));
        assertTrue(extractor.supports(DocumentType.TXT));
        assertFalse(extractor.supports(DocumentType.PDF));
    }

    @Test
    void handlesUtf8Chinese() {
        String txt = "知识库检索系统";
        ExtractedText result = extractor.extract(
                new ByteArrayInputStream(txt.getBytes(StandardCharsets.UTF_8)));

        // UTF-8 解码：中文按原样还原，不出现乱码
        assertEquals("知识库检索系统", result.pages().get(0).text().trim());
    }
}
