package com.knowledgehub.document.parsing;

/**
 * 抽取出的单页文本。
 *
 * 为什么把"页码"和"文本"捆成一个不可变记录，而不是让抽取器返回 Map<Integer, String>：
 *   页码必须和它对应的文本不可分割地绑定，Map 的 key 天然可以被误写（重复覆盖、
 *   顺序丢失）。record 让"这一页的文本"成为一个不可再拆的最小单位，
 *   切分器拿着它就能确定 chunk 落在第几页。
 *
 * @param pageNumber 页码（从 1 开始）。MD/TXT 没有页概念，统一给 1，由 ExtractedText.paged 决定是否写入 chunk
 * @param text       这一页抽取出的原始文本（未切分）
 */
public record ExtractedPage(int pageNumber, String text) {
}
