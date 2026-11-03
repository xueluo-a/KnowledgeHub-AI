package com.knowledgehub.conversation.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.conversation.acl.ConversationGuard;
import com.knowledgehub.conversation.dto.ConversationDetailView;
import com.knowledgehub.conversation.dto.ConversationQuery;
import com.knowledgehub.conversation.dto.ConversationView;
import com.knowledgehub.conversation.dto.CreateConversationRequest;
import com.knowledgehub.conversation.dto.MessageView;
import com.knowledgehub.conversation.entity.Conversation;
import com.knowledgehub.conversation.entity.Message;
import com.knowledgehub.conversation.entity.MessageSource;
import com.knowledgehub.conversation.mapper.ConversationMapper;
import com.knowledgehub.conversation.mapper.MessageMapper;
import com.knowledgehub.conversation.mapper.MessageSourceMapper;
import com.knowledgehub.conversation.service.ConversationService;
import com.knowledgehub.conversation.util.ConversationTitle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话服务实现。
 *
 * 本类刻意**不**加 @Transactional：
 *   四个方法各自只有一到两条 SQL，没有"必须一起成功"的多步写入。
 *   唯一的例外 delete 也只有一条 UPDATE（软删除就是一次 UPDATE），
 *   加事务只会多一次 begin/commit 往返。
 *   相反，如果这里挂了 @Transactional，将来有人在 list() 里加一次
 *   远程调用（比如算未读数），就会把网络 IO 圈进事务——第 4 周定下的
 *   "事务里不能有网络 IO" 是从结构上防的，不是靠自觉。
 */
@Service
public class ConversationServiceImpl implements ConversationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationServiceImpl.class);

    private final ConversationMapper conversationMapper;

    private final MessageMapper messageMapper;

    private final MessageSourceMapper messageSourceMapper;

    private final ConversationGuard guard;

    public ConversationServiceImpl(
            ConversationMapper conversationMapper,
            MessageMapper messageMapper,
            MessageSourceMapper messageSourceMapper,
            ConversationGuard guard) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.messageSourceMapper = messageSourceMapper;
        this.guard = guard;
    }

    @Override
    public ConversationView create(Long userId, CreateConversationRequest request) {
        String title = ConversationTitle.normalize(request == null ? null : request.title());

        Conversation conversation = new Conversation();
        conversation.setUserId(userId);
        conversation.setTitle(title);
        // lastMessageAt 保持 null：新建但还没提问。"有会话没消息"是合法状态，
        // 用当前时间填充会让列表显示"刚刚聊过"，而实际上什么都没聊。
        conversationMapper.insert(conversation);

        log.info("conversation created: id={}, userId={}", conversation.getId(), userId);
        return ConversationView.from(conversation);
    }

    @Override
    public PageResult<ConversationView> list(Long userId, ConversationQuery query) {
        Page<Conversation> page = new Page<>(query.resolvePage(), query.resolveSize());

        LambdaQueryWrapper<Conversation> wrapper = new LambdaQueryWrapper<Conversation>()
                // deleted = 0 由 @TableLogic 自动追加，不需要手写。
                .eq(Conversation::getUserId, userId)
                // 固定排序：最近活跃在前。NULL（新建未提问）在 MySQL 的 DESC 里排最后，
                // 正好符合"没聊过的会话沉底"的产品预期，不需要额外的 NULLS LAST 语法
                // （MySQL 也不支持那个语法）。
                .orderByDesc(Conversation::getLastMessageAt)
                // 兜底唯一列。last_message_at 可能为 NULL 且可能重复（同一毫秒两条），
                // 没有唯一列兜底时 LIMIT/OFFSET 分页会重复或丢行——第 3 周的教训。
                .orderByDesc(Conversation::getId);

        Page<Conversation> result = conversationMapper.selectPage(page, wrapper);
        List<ConversationView> views = result.getRecords().stream()
                .map(ConversationView::from)
                .toList();
        return PageResult.of(views, result.getTotal(), query);
    }

    @Override
    public ConversationDetailView detail(Long userId, Long conversationId) {
        Conversation conversation = guard.requireOwned(userId, conversationId);
        List<Message> messages = messageMapper.selectByConversation(conversationId);
        if (messages.isEmpty()) {
            return new ConversationDetailView(
                    ConversationView.from(conversation), List.of());
        }

        // 一次 IN 查询取回全部引用，再在内存里按 messageId 分组。
        // 逐条消息查就是典型 N+1（一个会话 20 条回答 = 20 次往返）。
        List<Long> messageIds = messages.stream().map(Message::getId).toList();
        List<MessageSource> sources = messageSourceMapper.selectByMessageIds(messageIds);

        Map<Long, List<MessageSource>> byMessage = new LinkedHashMap<>();
        for (MessageSource source : sources) {
            byMessage.computeIfAbsent(source.getMessageId(), key -> new ArrayList<>()).add(source);
        }

        return new ConversationDetailView(
                ConversationView.from(conversation),
                MessageView.fromAll(messages, byMessage));
    }

    @Override
    public void delete(Long userId, Long conversationId) {
        guard.requireOwned(userId, conversationId);

        // @TableLogic 的 delval 是 id，所以 deleteById 生成的是
        // UPDATE conversations SET deleted = id WHERE id = ? AND deleted = 0。
        // 影响行数为 0 说明并发下已被删除，按幂等处理不报错——
        // 与第 8 周 finishDelete 的处理一致。
        int affected = conversationMapper.deleteById(conversationId);
        log.info("conversation delete requested: id={}, userId={}, affected={}",
                conversationId, userId, affected);
    }
}
