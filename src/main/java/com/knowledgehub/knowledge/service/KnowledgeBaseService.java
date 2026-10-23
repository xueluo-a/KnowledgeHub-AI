package com.knowledgehub.knowledge.service;

import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.knowledge.dto.KbCreateRequest;
import com.knowledgehub.knowledge.dto.KbQuery;
import com.knowledgehub.knowledge.dto.KbUpdateRequest;
import com.knowledgehub.knowledge.dto.KbView;

/**
 * 知识库业务接口。
 *
 * 为什么定义接口再写实现，而不是直接用一个 @Service 类：
 *   第 3 周起 document 模块要通过接口调用知识库能力（级联软删除），
 *   ingestion / retrieval / conversation 后续也一样。依赖接口而不是实现类，
 *   模块之间只认"能做什么"，实现重构（换缓存、加代理）时调用方不用动。
 *   代价是多一个文件；模块内只有一个实现的场景可以考虑省掉，本项目统一保留。
 *
 * 注意所有方法的第一个参数都是 userId，且必须来自令牌。
 * 这是第 2 周定下的约定：Service 一律显式收身份，不做 ThreadLocal 隐式传参。
 */
public interface KnowledgeBaseService {

    /**
     * 创建知识库，并在同一事务内把自己写成 member_role=OWNER 的成员。
     *
     * @throws com.knowledgehub.common.exception.BusinessException CONFLICT(409) 同用户下同名
     */
    KbView create(Long userId, KbCreateRequest request);

    /**
     * 分页查询"我有权访问的知识库"，排序字段走白名单。
     *
     * @throws com.knowledgehub.common.exception.BusinessException VALIDATION_ERROR(400) 排序参数非法
     */
    PageResult<KbView> list(Long userId, KbQuery query);

    /**
     * 查询单个知识库，至少需要 VIEWER。
     *
     * @throws com.knowledgehub.common.exception.BusinessException RESOURCE_NOT_FOUND(404) 不存在或无权限
     */
    KbView get(Long userId, Long kbId);

    /**
     * 更新名称与简介，至少需要 EDITOR。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) / FORBIDDEN(403) / CONFLICT(409) 改名撞上同名
     */
    KbView update(Long userId, Long kbId, KbUpdateRequest request);

    /**
     * 软删除知识库并级联软删除其下全部文档，仅 OWNER 可执行。
     *
     * 为什么是软删除：知识库的物理删除要连带清理 MinIO 对象、ES 文档、chunk 表，
     * 这些是第 4-8 周才建立起来的链路。本周先把"对外不可见"做到位，
     * 真正的物理清理放在后续版本，删除接口的语义不会因此改变。
     */
    void delete(Long userId, Long kbId);
}
