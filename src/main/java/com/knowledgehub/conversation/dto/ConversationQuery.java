package com.knowledgehub.conversation.dto;

import com.knowledgehub.common.api.PageQuery;

/**
 * 会话列表的查询参数。
 *
 * 只用到 page / size，**刻意不支持自定义排序**：
 *   会话列表的产品语义就是"最近聊过的在最上面"。一旦允许客户端传 sortBy，
 *   就有人按 created_at 排，用户会发现"刚聊过的会话不在第一屏"，
 *   而这看起来像 bug 而不是配置。
 *   所以这里继承 PageQuery 只为了复用 page/size 的归一化与上限
 *   （第 3 周定的规矩：分页参数只有一个实现），
 *   但 sortBy / order 两个字段在本接口被忽略。
 *
 * 这个"忽略"是显式写在文档里的，而不是默默不管：
 * 客户端传了 sortBy=title 会得到正常结果（但不按 title 排），
 * 因为它无害；如果将来真需要多排序，再加枚举白名单（与 KbSortField 同一手法），
 * 而不是直接放开字符串。
 */
public class ConversationQuery extends PageQuery {
}
