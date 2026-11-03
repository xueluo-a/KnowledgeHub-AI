package com.knowledgehub.document.parsing;

import com.knowledgehub.document.enums.DocumentType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PdfTextExtractor 的单元测试。
 *
 * 测试用的 PDF 由 PDFBox 自己生成（dogfooding），保证"抽取"和"生成"用的是
 * 同一套格式理解，避免拿一份手工构造的 PDF 去测却引入格式歧义。
 */
class PdfTextExtractorTest {

    private final PdfTextExtractor extractor = new PdfTextExtractor();

    @Test
    void extractsSinglePageText() throws IOException {
        byte[] pdf = createPdf("Hello World");

        ExtractedText result = extractor.extract(new ByteArrayInputStream(pdf));

        assertEquals(1, result.pages().size());
        assertTrue(result.paged());
        assertTrue(result.pages().get(0).text().contains("Hello World"));
    }

    @Test
    void extractsMultiplePagesWithPageNumbers() throws IOException {
        byte[] pdf = createPdf("Page One", "Page Two", "Page Three");

        ExtractedText result = extractor.extract(new ByteArrayInputStream(pdf));

        assertEquals(3, result.pages().size());
        assertEquals(1, result.pages().get(0).pageNumber());
        assertEquals(2, result.pages().get(1).pageNumber());
        assertEquals(3, result.pages().get(2).pageNumber());
        assertTrue(result.pages().get(2).text().contains("Page Three"));
    }

    @Test
    void supportsOnlyPdf() {
        assertTrue(extractor.supports(DocumentType.PDF));
        assertFalse(extractor.supports(DocumentType.MD));
        assertFalse(extractor.supports(DocumentType.TXT));
    }

    @Test
    void corruptedPdfThrowsParseException() {
        // 非 PDF 字节：Loader.loadPDF 抛 IOException，被收敛成 DocumentParseException
        assertThrows(DocumentParseException.class,
                () -> extractor.extract(new ByteArrayInputStream("not a pdf".getBytes())));
    }

    /**
     * 生成多页测试 PDF：每页一行文本。
     */
    private byte[] createPdf(String... pageTexts) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(100, 700);
                    cs.showText(text);
                    cs.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
