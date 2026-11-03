package com.knowledgehub.document.parsing;

import com.knowledgehub.document.enums.DocumentType;

import java.io.InputStream;

/**
 * 文本抽取器的扩展点。
 *
 * 为什么把"抽取"抽象成接口，而不是在 handler 里按类型 if-else：
 *   抽取逻辑会随格式增多而变复杂（现在 PDF/MD/TXT，将来可能 docx），
 *   且每种格式的解析器都自带一套异常语义（PDF 损坏、编码错误）。
 *   接口 + supports() 让 handler 只问一句"谁能抽这个类型"，不关心具体怎么做。
 *   新增格式时加一个实现类，handler 的遍历分发不用改。
 */
public interface DocumentTextExtractor {

    /**
     * 本抽取器是否能处理该文档类型。
     */
    boolean supports(DocumentType type);

    /**
     * 从输入流抽取文本。
     *
     * @param in 文档字节流（不负责关闭，由调用方管理）
     * @return 统一结构的抽取结果
     * @throws DocumentParseException 解析失败（文件损坏、编码异常等）
     */
    ExtractedText extract(InputStream in);
}
