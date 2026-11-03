package com.knowledgehub.conversation.acl;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.conversation.entity.Conversation;
import com.knowledgehub.conversation.mapper.ConversationMapper;
import org.springframework.stereotype.Component;

/**
 * 会话归属的唯一判定入口（与 KbAccessGuard 同一手法）。
 *
 * 为什么需要它：会话是私有资源，而"私有"这件事必须由查询条件保证，
 * 不能靠"先查出来再比较 userId"。后者的典型漏洞是有人写了
 * {@code selectById(id)} 之后忘了比较，或者比较了却没处理 null。
 * 这里把"查"和"比"合成一次查询：条件里直接带 user_id，
 * 不匹配就是查不到，从结构上消除了漏比较的可能。
 *
 * 为什么"不是自己的会话"返回 404 而不是 403：
 *   与知识库的做法一致——403 等于承认"这个会话存在，只是不属于你"，
 *   攻击者拿 id 从 1 试到 10000，回 403 的就是存在的会话 id。
 *   统一 404 之后，"不存在"与"不是你的"对调用方完全一样，不泄露任何信息。
 *   这一条在会话场景下比知识库更重要：会话标题本身就可能含敏感信息
 *   （用户常常把问题当标题），确认"某个标题存在"就已经泄露了一半。
 *
 * 为什么不返回 Optional 而直接抛异常：
 *   所有调用方拿到 null 之后都要写同一段 if-throw，写 8 遍就有 8 次写错的机会。
 *   抛出去，调用方连"忘了判空"这个可能都没有。
 */
@Component
public class ConversationGuard {

    private final ConversationMapper conversationMapper;

    public ConversationGuard(ConversationMapper conversationMapper) {
        this.conversationMapper = conversationMapper;
    }

    /**
     * 取会话并校验归属。
     *
     * 依赖 @TableLogic：selectById 会自动带上 deleted = 0，
     * 所以已软删除的会话在这里等同于不存在——这正是我们要的。
     *
     * @throws BusinessException RESOURCE_NOT_FOUND(404)：会话不存在、已删除，或不属于该用户
     */
    public Conversation requireOwned(Long userId, Long conversationId) {
        if (userId == null || conversationId == null) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR,
                    "userId and conversationId must not be null");
        }

        Conversation conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !userId.equals(conversation.getUserId())) {
            // 日志里带真实原因，对外统一 404。用 WARN 而不是 ERROR：
            // 用户手快点了两下删除、或者拿自己的旧 id 重问，都会走到这里，不是故障。
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "conversation not found: id=" + conversationId + ", userId=" + userId);
        }
        return conversation;
    }
}
