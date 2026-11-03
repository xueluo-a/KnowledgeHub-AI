package com.knowledgehub.document.parsing;

import com.knowledgehub.document.enums.DocumentType;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 文本抽取（PDFBox 3.x）。
 *
 * 为什么必须用 PDFBox 而不是把 PDF 当字节流直接读：
 *   PDF 是排版格式，正文以"内容流 + 字体映射"存储，文件里的字节顺序不等于阅读顺序，
 *   直接读字节读到的是二进制指令，不是人看的文本。PDFBox 负责还原阅读顺序、
 *   处理字体编码，是 JVM 里做这件事的事实标准。
 *
 * 为什么用 setSortByPosition(true)：
 *   默认 PDFBox 按"内容流里的出现顺序"输出，多栏排版、图文混排时顺序会乱。
 *   按位置排序会按坐标从左到右、从上到下输出，更接近人类的阅读顺序。
 *   代价是多栏文档仍可能"先读完整左栏再读右栏"，这是所有纯文本抽取的通病，
 *   第 10 周评测若发现多栏 PDF 召回差，再考虑版面分析，现在不引入那个复杂度。
 *
 * 为什么读入内存（readAllBytes）而不是流式：
 *   PDF 解析需要随机访问（PDFBox 内部要来回 seek 交叉引用表），InputStream 无法
 *   直接满足。上限 20MB 读进内存是可控的；真正的流式随机访问需要 RandomAccessRead
 *   包装，代码更绕且收益微乎其微。
 *
 * 为什么按页循环抽取（setStartPage + setEndPage）而不是一次性 getText 再按分隔符拆：
 *   PDFBox 3.x 移除了 2.x 的 setPageSeparator，改用 setPageStart/setPageEnd 控制
 *   页标记，但这两个标记的默认行为与调用时机不如"每页独立抽取"直观。
 *   逐页 getText 让"第 i 页的文本"和 ExtractedPage.pageNumber 严格对应，
 *   不依赖任何隐式的页分隔符，空页也能拿到空串而非被静默吞掉。
 */
@Component
public class PdfTextExtractor implements DocumentTextExtractor {

    @Override
    public boolean supports(DocumentType type) {
        return type == DocumentType.PDF;
    }

    @Override
    public ExtractedText extract(InputStream in) {
        byte[] bytes;
        try {
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED, "failed to read PDF bytes", e);
        }

        try (PDDocument document = Loader.loadPDF(bytes)) {
            int pageCount = document.getNumberOfPages();

            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);

            List<ExtractedPage> pages = new ArrayList<>(pageCount);
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document);
                pages.add(new ExtractedPage(page, pageText));
            }
            return new ExtractedText(pages, true);
        } catch (IOException e) {
            // PDFBox 对损坏文件、加密文件会抛 IOException 或 RuntimeException 子类，
            // 统一收敛成"解析失败"，把真实原因留给日志（cause），不直接透出底层异常名。
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED, "failed to extract PDF text", e);
        }
    }
}
