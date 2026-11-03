package com.knowledgehub.conversation.chat;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.conversation.enums.MessageRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.List;

/**
 * 走 Spring AI 的同步模型调用实现。
 *
 * 本类只做四件事：拼消息、调一次、取结果、把异常翻译成业务错误。
 * 其余（超时、重试、鉴权）全部由 ChatConfig 在装配时定死，这里不再插手——
 * 两处都能配超时的结果是"改了这里没生效，因为那边覆盖了"。
 *
 * 日志纪律（本类是最容易违反的一条路径）：
 *   systemPrompt 里含检索到的文档原文，turns 里含用户提问与历史回答。
 *   两者都属于"用户数据"，绝不能整段打进日志：
 *     - INFO 级只打长度、条数、耗时、token 用量——足够判断"上下文预算是否打满"
 *       和"是不是被截断了"，而看不出任何内容；
 *     - 排障需要看内容时用 DEBUG，且要接受"DEBUG 开了就等于把用户数据写进日志"这个事实。
 *       本仓库的 application.yml 里 com.knowledgehub 是 DEBUG（开发期要看到链路细节），
 *       上线前必须调到 INFO —— 这一步不做，日志里就会有用户文档原文。
 *   异常消息里也不能带 prompt：Spring AI 的异常 message 可能包含请求体片段。
 */
public class SpringAiChatCompletionClient implements ChatCompletionClient {

    private static final Logger log = LoggerFactory.getLogger(SpringAiChatCompletionClient.class);

    private final ChatModel chatModel;

    private final String modelId;

    public SpringAiChatCompletionClient(ChatModel chatModel, String modelId) {
        this.chatModel = chatModel;
        this.modelId = modelId;
    }

    @Override
    public ChatCompletion complete(String systemPrompt, List<ChatTurn> turns) {
        if (turns.isEmpty()) {
            // 调用方即使出 bug 也不该发出"没有任何消息"的请求：多数网关会返回 400，
            // 而那个 400 会被翻译成"模型服务不可用"，掩盖真正的编码错误。
            throw new IllegalArgumentException("turns must not be empty");
        }

        List<Message> messages = new ArrayList<>(turns.size() + 1);
        messages.add(new SystemMessage(systemPrompt));
        for (ChatTurn turn : turns) {
            if (turn.role() == MessageRole.USER) {
                messages.add(new UserMessage(turn.content()));
            } else {
                messages.add(new AssistantMessage(turn.content()));
            }
        }

        long start = System.currentTimeMillis();
        ChatResponse response;
        try {
            response = chatModel.call(new Prompt(messages));
        } catch (TransientAiException exception) {
            // 429 限流或 5xx。重试已经在 ChatConfig 的 RetryTemplate 里做过，
            // 走到这里说明重试用尽，上游确实不可用。
            log.warn("chat upstream transient failure after retries: model={}, turns={}, elapsedMs={}",
                    modelId, turns.size(), System.currentTimeMillis() - start, exception);
            throw new BusinessException(ErrorCode.LLM_UNAVAILABLE,
                    "chat upstream transient failure: " + exception.getMessage());
        } catch (NonTransientAiException exception) {
            // 4xx（除 429）：key 失效、模型名不存在、请求体被拒。
            // 这类错误重试无用，属于配置问题——但对用户就是"服务不可用"。
            log.error("chat upstream rejected the request (check api-key / model name): model={}, reason={}",
                    modelId, exception.getMessage());
            throw new BusinessException(ErrorCode.LLM_UNAVAILABLE,
                    "chat upstream rejected request: " + exception.getMessage());
        } catch (RestClientException exception) {
            // 超时（ResourceAccessException）与网络错误。注意超时不在 RetryTemplate 的重试
            // 名单里（只列了 TransientAiException），所以走到这里就是最终失败，不会重复等待。
            log.warn("chat upstream unreachable or timed out: model={}, elapsedMs={}",
                    modelId, System.currentTimeMillis() - start, exception);
            throw new BusinessException(ErrorCode.LLM_UNAVAILABLE,
                    "chat upstream unreachable: " + exception.getMessage());
        }

        return toCompletion(response, turns.size(), System.currentTimeMillis() - start);
    }

    @Override
    public String modelId() {
        return modelId;
    }

    private ChatCompletion toCompletion(ChatResponse response, int turnCount, long elapsedMs) {
        Generation generation = response == null ? null : response.getResult();
        String content = generation == null || generation.getOutput() == null
                ? null
                : generation.getOutput().getText();

        if (content == null || content.isBlank()) {
            // 上游返回 200 但内容为空：可能是内容审核拦截、也可能是网关的畸形响应。
            // 不能把空回答当成"正常但简短"——那会让引用校验直接判 NO_CITATION，
            // 用户看到的是"答不上来"，而真实原因在上游。这里显式失败，让错误定位到源头。
            log.warn("chat upstream returned empty content: model={}, turns={}, elapsedMs={}",
                    modelId, turnCount, elapsedMs);
            throw new BusinessException(ErrorCode.LLM_UNAVAILABLE,
                    "chat upstream returned empty content");
        }

        ChatResponseMetadata metadata = response.getMetadata();
        Integer promptTokens = null;
        Integer completionTokens = null;
        String responseModel = modelId;

        if (metadata != null) {
            Usage usage = metadata.getUsage();
            if (usage != null) {
                promptTokens = usage.getPromptTokens();
                completionTokens = usage.getCompletionTokens();
            }
            if (metadata.getModel() != null && !metadata.getModel().isBlank()) {
                responseModel = metadata.getModel();
            }
        }

        log.info("chat completion done: model={}, turns={}, promptTokens={}, completionTokens={}, elapsedMs={}",
                responseModel, turnCount, promptTokens, completionTokens, elapsedMs);

        return new ChatCompletion(content, responseModel, promptTokens, completionTokens);
    }
}
