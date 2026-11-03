package com.knowledgehub.document.service;

import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.document.dto.DocumentCreateRequest;
import com.knowledgehub.document.dto.DocumentQuery;
import com.knowledgehub.document.dto.DocumentView;
import com.knowledgehub.document.dto.DownloadUrlView;
import org.springframework.web.multipart.MultipartFile;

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
     * 上传文件并创建文档（第 4 周新增）。
     *
     * 与上面的 create() 的区别：
     *   create() 只写元数据（文档名 + 类型），文件在别处；它是第 3 周留下的入口，
     *   现在仍然有用（比如从外部系统导入元数据、或第 6 周"从已有对象重建文档"）。
     *   upload() 是面向用户的真实入口：文件 + 元数据一次性建立。
     *
     * 为什么参数是 MultipartFile 而不是自定义的 UploadCommand：
     *   MultipartFile 是 Spring 的框架抽象（不是 Servlet API），它已经是
     *   "文件名 + 大小 + 可读流"的最小接口，再包一层只是把同名的方法抄一遍。
     *   代价是 Service 层依赖 spring-web —— 但 spring-web 早就在 classpath 上
     *   （Controller 需要它），不构成实际的耦合成本。
     *   如果将来要做"从 S3 拉取后导入"，那时再加一个接收 Path 的重载即可。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不可访问 / FORBIDDEN(403) 只读成员 /
     *         VALIDATION_ERROR(400) 文件为空或文件名非法 /
     *         PAYLOAD_TOO_LARGE(413) 超过体积上限 /
     *         UNSUPPORTED_MEDIA_TYPE(415) 类型不在白名单或内容与扩展名不符 /
     *         CONFLICT(409) 同库同名、同库同内容、或文档数达到配额
     */
    DocumentView upload(Long userId, Long kbId, MultipartFile file);

    /**
     * 获取下载链接（预签名 URL）。
     *
     * 权限校验（VIEWER）在服务端完成，链接本身在有效期内不再校验 ——
     * 这是预签名的固有代价，所以 TTL 必须短。
     */
    DownloadUrlView createDownloadUrl(Long userId, Long docId);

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

    /**
     * 内部使用：按 id 取文档元数据，**不做权限校验**。
     *
     * 为什么需要一个不做权限校验的入口：
     *   第 7 周的索引流程跑在 MQ 消费者线程里，没有"当前登录用户"——
     *   它处理的是"系统自己的任务"，不是某个用户的请求。此时用 get(userId, docId)
     *   根本没法传 userId（传个假 id 更糟：等于用某个用户的身份去读别人的文档）。
     *
     * 为什么这个"后门"是安全的：
     *   调用方只有索引链路（retrieval 模块的 ChunkIndexService），它不对外暴露任何接口；
     *   文档的可见性由**检索侧的 filter** 保证（按 kbIds 过滤），
     *   而不是靠"谁能读文档元数据"。写入侧只要保证"写的是真实存在的文档"就够了。
     *
     * 命名为什么带 ForIndexing 而不是 getInternal：
     *   前者把"谁在调、为什么不需要权限"直接写在方法名上，后来的人 add 调用方时
     *   会先看一眼名字，不至于顺手把它用在对外接口里。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 文档不存在或已软删除
     */
    DocumentView getForIndexing(Long docId);
}
