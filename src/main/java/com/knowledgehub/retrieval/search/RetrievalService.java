package com.knowledgehub.retrieval.search;

import com.knowledgehub.retrieval.dto.RetrievalQuery;

/**
 * 检索的业务入口。第 9 周的 RAG 链路会调用它拿上下文。
 *
 * 权限在这一层解析：把 userId 翻译成"可访问的 kbId 列表"，然后交给索引层拼 filter。
 * 索引层拿到的 SearchQuery 里已经没有 userId，它无法构造出不带权限过滤的查询。
 */
public interface RetrievalService {

    /**
     * 执行一次检索。
     *
     * @param userId  当前登录用户（由 Controller 从 SecurityContext 取出后显式传入，
     *                不依赖任何隐式上下文——见第 1 周"禁止自建 ThreadLocal"的约定）
     * @param request 查询条件
     * @return 检索结果；用户没有任何可访问知识库时返回空结果且不发出查询
     */
    SearchResult search(Long userId, RetrievalQuery request);
}
