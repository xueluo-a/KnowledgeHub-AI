package com.knowledgehub.conversation.service;

import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.conversation.dto.ConversationDetailView;
import com.knowledgehub.conversation.dto.ConversationQuery;
import com.knowledgehub.conversation.dto.ConversationView;
import com.knowledgehub.conversation.dto.CreateConversationRequest;

/**
 * 会话的增删查。
 *
 * 为什么"提问"不在这里，而单独一个 ChatService：
 *   一个是纯 CRUD（毫秒级、纯数据库），一个是 RAG 链路（秒级、含检索与模型调用、
 *   有独立的拒答与失败语义）。混在一个接口里，任何人看方法列表都以为
 *   chat 和其它方法是同一类操作，从而在"给会话改名"的事务里顺手调用了它。
 */
public interface ConversationService {

    /** 新建会话。title 为空时用占位标题，首轮提问时会被问题摘要替换。 */
    ConversationView create(Long userId, CreateConversationRequest request);

    /** 列出当前用户的会话，按最近活跃倒序。 */
    PageResult<ConversationView> list(Long userId, ConversationQuery query);

    /** 会话详情（含全部消息与引用）。不是自己的会话返回 404。 */
    ConversationDetailView detail(Long userId, Long conversationId);

    /**
     * 软删除会话。
     *
     * 不级联删除 messages / message_sources：它们的可见性由"父会话是否可见"决定
     * （所有读取都以会话为入口）。这一点与知识库删除必须级联软删文档不同——
     * 文档是独立可访问的资源（有 /documents/{id} 这种直接入口），
     * 消息没有。所以这里不做级联，也不写清理任务。
     */
    void delete(Long userId, Long conversationId);
}
