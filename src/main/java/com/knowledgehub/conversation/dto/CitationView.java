package com.knowledgehub.conversation.dto;

import com.knowledgehub.conversation.entity.MessageSource;

/**
 * 一条引用来源的对外视图。
 *
 * 为什么带 quoteText 而不只是"文档名 + 页码"：
 *   引用的价值在于"让用户能就地核对"。只给文档名和页码，用户还得打开原文、
 *   再自己找到那一段——大多数情况下没人会去做，于是引用就退化成一个装饰。
 *   带上一小段原文快照，用户扫一眼就能判断"这个回答是不是真的基于我上传的东西"。
 *   这段文本来自召回结果而非模型输出（见 V8 脚本 message_sources 注释），
 *   所以它不会因为模型改写而失真。
 *
 * 为什么**不**暴露 score：
 *   三种检索模式的分数（BM25 无界 / 余弦 [-1,1] / RRF 约 0.03）量纲完全不同，
 *   一旦出现在响应里，前端一定会有人拿它画进度条或卡阈值，
 *   而这个数字在同一段内容上换一种检索模式就会剧变。它只落库供评测用。
 *
 * 为什么带 documentId 与 chunkId：
 *   "打开原文"按钮需要 documentId 拼下载/预览地址；
 *   chunkId 用于前端做高亮定位（将来），以及报错时能精确指向一段内容。
 *   两个都是内部 id，不泄露任何用户数据——能拿到它们的前提是已经有权访问该文档。
 */
public record CitationView(
        int citationNo,
        long chunkId,
        long documentId,
        long kbId,
        String documentName,
        int chunkIndex,
        Integer pageStart,
        Integer pageEnd,
        String quoteText) {

    public static CitationView from(MessageSource source) {
        return new CitationView(
                source.getCitationNo(),
                source.getChunkId(),
                source.getDocumentId(),
                source.getKbId(),
                source.getDocumentName(),
                source.getChunkIndex(),
                source.getPageStart(),
                source.getPageEnd(),
                source.getQuoteText());
    }
}
