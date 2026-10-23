package com.knowledgehub.document.service;

import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.document.dto.DocumentCreateRequest;
import com.knowledgehub.document.dto.DocumentQuery;
import com.knowledgehub.document.dto.DocumentView;

/**
 * 文档元数据与状态管理接口。
 *
 * 本周只覆盖"元数据 + 状态机"，文件本体（MinIO）、解析、切分、索引分别在
 * 第 4、6、7 周接入。接口形状已经按最终形态设计：上传接口将来调用 create()，
 * 而不是另起一套入库逻辑——文档入库只有一个入口，否则状态初始值就可能有第二处定义。
 */
public interface DocumentService {

    /**
     * 在指定知识库下创建文档元数据，初始状态 UPLOADED。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不可访问 / FORBIDDEN(403) 只读成员 /
     *         CONFLICT(409) 同一知识库下已有同名文档
     */
    DocumentView create(Long userId, Long kbId, DocumentCreateRequest request);

    /**
     * 分页查询知识库下的文档。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不可访问 / VALIDATION_ERROR(400) 排序或状态过滤参数非法
     */
    PageResult<DocumentView> list(Long userId, Long kbId, DocumentQuery query);

    DocumentView get(Long userId, Long docId);

    /**
     * 删除文档：状态 DELETING → DELETED，同时写逻辑删除标记。
     */
    void delete(Long userId, Long docId);

    /**
     * 重试失败的文档：仅当当前状态为 FAILED 时，迁移到 QUEUED。
     *
     * 为什么重试要单独一个接口，而不是让客户端传目标状态：
     *   一旦允许客户端指定目标状态，"服务器推进状态"这条约定就破了——
     *   传 status=READY 就能凭空造出一份"已索引"的文档。
     *   所以目标状态写死在服务端代码里，客户端只能表达"我要重试"这个意图。
     */
    DocumentView retry(Long userId, Long docId);

    /**
     * 级联软删除某知识库下的全部文档，供 KnowledgeBaseService 在删除知识库时调用。
     *
     * 本方法不做权限校验：调用方 KnowledgeBaseService 已经校验过 OWNER。
     * 为什么要暴露出来而不是让知识库模块直接操作 documents 表：
     *   跨模块只能通过 Service 接口交互，否则 document 表结构一变，
     *   知识库模块跟着编译失败。代价是接口多了一个"内部方法"，
     *   用注释标明调用方责任即可。
     */
    void markAllDeletedByKb(Long kbId);
}
