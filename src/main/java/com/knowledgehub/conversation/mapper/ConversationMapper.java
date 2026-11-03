package com.knowledgehub.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.conversation.entity.Conversation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * conversations 表数据访问。
 *
 * 单表 CRUD 全部由 BaseMapper 提供，只有"更新最后活跃时间"需要手写：
 *   它是纯 SQL 的增量更新（不改实体其他字段），而且必须在 SQL 里写
 *   last_message_at = #{lastMessageAt} 而不是先查再改——见方法注释。
 */
@Mapper
public interface ConversationMapper extends BaseMapper<Conversation> {

    /**
     * 更新会话的最后活跃时间，可选地同时更新标题。返回影响行数。
     *
     * 为什么要手写而不是 selectById + updateById：
     *   后者会把整行字段都写一遍，包括 title / userId。两个请求并发提问时，
     *   后提交的那个会用自己读到的旧 title 覆盖掉对方的更新（经典的丢失更新）。
     *   只更新该更新的列，并发下不需要任何锁。
     *
     * 为什么标题更新并进这一条 UPDATE，而不是单独一条：
     *   首轮提问要做两件事——写 last_message_at、把"新会话"这个占位标题换成问题摘要。
     *   拆成两条 SQL 就在中间留了一个窗口：并发两个请求同时发现"标题还是占位值"，
     *   各自写一次标题，最后留下的那个可能是更晚提问的人写的。
     *   合成一条之后，标题的覆盖仍然是"后写者赢"，但至少不会出现
     *   "标题来自一次提问、时间戳来自另一次"这种自相矛盾的状态。
     *
     * 为什么条件里带 deleted = 0：
     *   手写 SQL 不走 @TableLogic（第 3 周踩过），漏掉就会把已删除的会话"复活"——
     *   行还是删除状态，但 last_message_at 被改了，列表排序里可能出现一条看不见的会话
     *   占据位置（如果将来改成按时间窗口扫）。
     *
     * updatedAt 由调用方传入，不用 NOW()：应用侧统一按 UTC 写时间，
     * 让数据库产生时间会把"数据库时区配置"变成正确性的隐式依赖。
     *
     * @param title 为 null 时不动标题（后续轮次）；非 null 时覆盖
     * @return 1 表示更新成功；0 表示会话不存在、已删除，或已经被并发删除
     */
    int touchLastMessage(
            @Param("id") Long id,
            @Param("lastMessageAt") LocalDateTime lastMessageAt,
            @Param("updatedAt") LocalDateTime updatedAt,
            @Param("title") String title);
}
