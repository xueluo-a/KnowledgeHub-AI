package com.knowledgehub.document.parsing;

import java.util.List;

/**
 * 文本抽取的统一结果，屏蔽 PDF / MD / TXT 三种格式的差异。
 *
 * 为什么需要 paged 这个布尔标志：
 *   只有 PDF 有"第几页"的概念；MD/TXT 是纯文本，页码没有意义。切分器往 chunk 里写
 *   page_start/page_end 时，必须知道"手里的 pageNumber 是真页码还是占位的 1"。
 *   用 paged 区分，而不是约定"MD/TXT 页码写成 null 的 ExtractedPage"，因为后者
 *   会让 ExtractedPage 里的 pageNumber 语义分裂（一会儿是有效页码、一会儿是 null）。
 *
 * @param pages 按阅读顺序排列的页；PDF 每页一个，MD/TXT 只有一个（pageNumber=1）
 * @param paged true 表示 pages 里的 pageNumber 是真实页码，可写入 chunk；false 表示无页码语义
 */
public record ExtractedText(List<ExtractedPage> pages, boolean paged) {
}
