package com.knowledgehub.document.task.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.document.task.dto.TaskMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * TaskMessagePublisher 的 RabbitMQ 实现。
 *
 * 为什么消息体手动序列化成 JSON 字符串，而不是直接发 TaskMessage 对象：
 *   RabbitTemplate 对普通对象默认走 Java 原生序列化（不可读、且要求类实现
 *   Serializable），而配置 Jackson2JsonMessageConverter 又会引入 __TypeId__ 类型头
 *   与 trustedPackages 白名单这两个坑（默认只信任 java.util/java.lang，本项目的
 *   消息类会被反序列化拒绝）。手写 JSON 串让消息体是纯文本、可读、无类型头，
 *   在 RabbitMQ 控制台里能直接看懂消息内容，排查时省去一层心智负担。
 *   代价是生产/消费两端各多一行序列化代码，可忽略。
 */
@Component
public class RabbitTaskMessagePublisher implements TaskMessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(RabbitTaskMessagePublisher.class);

    private final RabbitTemplate rabbitTemplate;

    private final ObjectMapper objectMapper;

    public RabbitTaskMessagePublisher(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper) {
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void publish(TaskMessage message) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            // 序列化失败是"消息对象本身有问题"，属于编程错误，不应该吞掉
            throw new IllegalStateException("failed to serialize task message: " + message, e);
        }
        rabbitTemplate.convertAndSend(
                RabbitConfig.TASK_EXCHANGE,
                RabbitConfig.TASK_ROUTING_KEY,
                payload);
        log.info("task message published: taskId={}, documentId={}, idempotencyKey={}",
                message.taskId(), message.documentId(), message.idempotencyKey());
    }
}
