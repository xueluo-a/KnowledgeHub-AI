package com.knowledgehub.retrieval.index;

/**
 * 索引的业务编排入口：负责"一条文档的 chunk 该以什么形态进索引"。
 *
 * 与 {@link ChunkIndexStore} 的分工：
 *   本接口知道"要从哪读 chunk、向量怎么算、旧数据先清"；
 *   Store 只知道"怎么落地、怎么把条件翻译成一次查询"。
 *
 * 为什么把入口暴露成接口而不是让调用方直接注入实现：
 *   document 模块的解析处理器（ParsingDocumentTaskHandler）要调用它，
 *   而 document 与 retrieval 是两个模块。按项目约定，跨模块只能走接口，
 *   否则 retrieval 的实现类一改构造函数，document 模块就编译失败。
 */
public interface ChunkIndexService {

    /**
     * 把某文档当前的 chunk 全量写入索引（先清旧版本、后写新版本）。
     *
     * 为什么是"全量"而不是"增量"：
     *   重解析后 chunk 的 id、内容、数量都可能变，增量 diff 需要先比对 content_hash
     *   才能判断哪些该删、哪些该加，逻辑复杂且容易漏删。全量重写的代价只是
     *   多写几条 ES 文档（一份文档几十到几百条，bulk 一次完成），
     *   换来的是"索引内容 == 数据库内容"这个强不变式。
     *
     * 不加 @Transactional：方法里有对 embedding 服务的外部调用（网络 IO），
     *   按第 4 周定下的准则"事务里不能有网络 IO"。而且 MySQL 事务管不到 ES，
     *   包上事务只会给人一种"两边一起回滚"的错觉。
     *
     * @param documentId      文档 id
     * @param documentVersion 本次写入对应的文档版本号。必须是任务入队时的快照，
     *                        不能让本方法自己回查 documents 表（理由见 V7 脚本注释）
     * @return 写入结果。discarded=true 表示索引里已经是更新的版本，本次没有写入任何内容
     * @throws com.knowledgehub.common.exception.BusinessException 文档不存在或已删除
     */
    IndexResult indexDocument(Long documentId, int documentVersion);

    /**
     * 删除某文档在索引里的全部 chunk。
     */
    void deleteByDocument(Long documentId);
}
