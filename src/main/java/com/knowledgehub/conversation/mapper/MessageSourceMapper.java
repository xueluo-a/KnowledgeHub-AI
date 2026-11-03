package com.knowledgehub.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.conversation.entity.MessageSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/**
 * message_sources 表数据访问。
 *
 * 为什么批量插入要手写：MyBatis-Plus 的 BaseMapper 没有 insertBatch（批量能力在
 * IService 层，且本质仍是循环）。一条回答最多 8 个引用，逐条 insert 就是 8 次往返，
 * 而且在同一个事务里连续 8 次网络往返会拉长事务持有锁的时间。
 * 一条 INSERT ... VALUES (...),(...) 只占一次往返。
 *
 * 为什么没有 update / delete：
 *   引用是"这条回答当时引用了什么"的不可变记录，与 messages 同理。
 *   唯一索引 (message_id, citation_no) 保证不可能写出两条 [1]，
 *   所以也不需要"先删后插"来修正——修正应该发生在写入之前（见 CitationBinder）。
 */
@Mapper
public interface MessageSourceMapper extends BaseMapper<MessageSource> {

    /**
     * 批量插入。调用方保证 messageId 已落库（自增主键已回填）。
     *
     * @param sources 不允许为空列表——MyBatis 的 foreach 生成空 VALUES 会导致 SQL 语法错误，
     *                调用方应在"没有有效引用"时就不落库（那种情况本来就要拒答）
     * @return 影响行数，应等于 sources.size()
     */
    int insertBatch(@Param("sources") List<MessageSource> sources);

    /**
     * 按消息 id 批量查引用，用于详情页一次取完所有回答的来源。
     *
     * 为什么不逐条消息查：一个会话 20 条回答就是 20 次查询（典型 N+1）。
     * 一次 IN 查询取回来再在内存里按 messageId 分组，往返次数与消息数无关。
     *
     * 返回顺序按 (message_id, citation_no) 升序，即每条消息的引用按 [1][2][3] 排列，
     * 前端可以直接按顺序渲染，不需要自己排序。
     *
     * @param messageIds 不允许为空集合（空 IN () 是非法 SQL），调用方先判空
     */
    List<MessageSource> selectByMessageIds(
            @Param("messageIds") Collection<Long> messageIds);
}
