package com.knowledgehub.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.conversation.entity.Message;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * messages 表数据访问。
 *
 * 两个查询都手写 XML，原因不同：
 *   selectRecent  需要"倒序取 N 条再反转"，用 Wrapper 只能靠 .last("LIMIT n") 拼字面量；
 *   selectByConversation 本身很简单，但让两个方法出现在同一个 resultMap 下，
 *                 列名映射只有一处定义，加字段时不会漏掉其中一个。
 *
 * 没有 update 方法：消息一旦写入就不修改。这不是"暂时不需要"，
 * 是刻意的——消息是"当时发生了什么"的记录，允许改写就等于允许篡改历史，
 * 而引用校验、拒答统计、第 10 周评测全都建立在这份记录可信的前提上。
 */
@Mapper
public interface MessageMapper extends BaseMapper<Message> {

    /**
     * 取某会话最近 N 条消息，**按 id 升序返回**（最老的在前）。
     *
     * 为什么内部按倒序取、返回前再反转：
     *   "最近 N 条"必须倒序取（否则要先 count 再 offset，多一次查询），
     *   而 prompt 里的历史必须按时间正序排列（模型理解对话顺序依赖它）。
     *   把这个反转收在 SQL/Service 里，调用方拿到的就是可直接用的顺序。
     *
     * 为什么 ORDER BY id 而不是 created_at：见 V8 脚本 messages 表注释——
     *   同一毫秒内的两条消息用 created_at 排序结果不确定。
     *
     * @param limit 取多少条。由 Service 按"轮数 × 2"算好传入，不来自客户端。
     */
    List<Message> selectRecent(
            @Param("conversationId") Long conversationId,
            @Param("limit") int limit);

    /**
     * 取某会话的全部消息，按 id 升序。用于会话详情页。
     *
     * 不分页：一个会话的问答量天然有限（几十条），且详情页需要完整上下文。
     * 如果真出现超长会话，正确做法是"只返回最近 N 条 + 向前翻页加载"，
     * 那是前端交互设计问题，不在这里预先猜。
     */
    List<Message> selectByConversation(@Param("conversationId") Long conversationId);
}
