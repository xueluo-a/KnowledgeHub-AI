package com.knowledgehub.document.parsing;

import com.knowledgehub.document.enums.DocumentType;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 纯文本（MD / TXT）抽取器。
 *
 * 为什么 MD 和 TXT 共用一个实现：
 *   两者的抽取动作完全相同——按 UTF-8 逐行读、保留换行。区别只在"前端渲染
 *   样式"（MD 要渲染标题/加粗），那属于展示层，不影响抽取出的文本内容。
 *   再拆一个 MarkdownTextExtractor 只会复制粘贴一份读文件逻辑。
 *
 * 为什么固定 UTF-8 解码：
 *   TXT 没有编码自描述（不像 HTML 有 <meta charset>、PDF 有字体表），
 *   GBK 编码的 TXT 用 UTF-8 读会乱码。这里选择"统一按 UTF-8"而不是探测编码，
 *   是因为探测编码（如 juniversalchardet）不可靠且有额外依赖；
 *   产品口径上约定"上传的文本文件必须是 UTF-8"，非 UTF-8 的文件读到乱码
 *   会在切分后进库，第 10 周评测的"无答案/乱码"用例能暴露这类脏数据。
 */
@Component
public class PlainTextExtractor implements DocumentTextExtractor {

    @Override
    public boolean supports(DocumentType type) {
        return type == DocumentType.MD || type == DocumentType.TXT;
    }

    @Override
    public ExtractedText extract(InputStream in) {
        try (BufferedReader reader =
                     new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                // readLine 去掉了行尾，统一补 \n 规范化换行，同时保留空行（空串 + \n）
                sb.append(line).append('\n');
            }
            return new ExtractedText(List.of(new ExtractedPage(1, sb.toString())), false);
        } catch (IOException e) {
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED, "failed to read text document", e);
        }
    }
}
