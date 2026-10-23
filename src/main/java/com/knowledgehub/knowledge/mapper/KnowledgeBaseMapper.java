package com.knowledgehub.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.knowledgehub.knowledge.dto.KbListRow;
import com.knowledgehub.knowledge.entity.KnowledgeBase;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * knowledge_bases 表数据访问。
 *
 * 单表 CRUD 全部由 BaseMapper 提供，只有"列表页"需要手写 SQL，因为它要 JOIN 成员表
 * 取当前用户角色，并且 ORDER BY 必须用 ${} 拼接受控的列名。
 */
@Mapper
public interface KnowledgeBaseMapper extends BaseMapper<KnowledgeBase> {

    /**
     * 分页查询"我有权访问的知识库"。
     *
     * 为什么权限过滤写在 SQL 里，而不是查出来再在 Java 里筛：
     *   先查全表再筛，等于把别人的数据读进了应用内存。一旦有人在上层漏了筛除逻辑、
     *   或者日志把中间结果打了出去，就是数据泄露。让 SQL 只返回合法数据，
     *   上层无论怎么写都不会越权。这与第 7 周"ES 的权限过滤写进 query filter"是同一个原则。
     *
     * 为什么用 INNER JOIN 而不是 EXISTS：
     *   成员关系是 (kb_id, user_id) 上的唯一索引，JOIN 走索引等值查找即可命中一行；
     *   而且 JOIN 能顺带把 member_role 取出来（EXISTS 需要再查一次或额外子查询）。
     *
     * @param page          MyBatis-Plus 分页对象，由分页插件自动改写为 LIMIT 并生成 count
     * @param userId        当前登录用户，来自令牌，不接受外部传入
     * @param keyword       名称模糊匹配，可为空
     * @param orderByClause 已由 SortResolver 白名单校验过的 ORDER BY 片段（不含兜底列）
     */
    IPage<KbListRow> selectVisiblePage(
            IPage<KbListRow> page,
            @Param("userId") Long userId,
            @Param("keyword") String keyword,
            @Param("orderByClause") String orderByClause);
}
