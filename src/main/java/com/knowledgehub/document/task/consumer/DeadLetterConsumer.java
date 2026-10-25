package com.knowledgehub.document.task.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.mq.RabbitConfig;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 死信队列消费者：接收"重试到上限仍然失败"的任务，记录 ERROR 日志供告警与人工排查。
 *
 * 死信消息已经无法自动恢复（任务在 DocumentTaskProcessor 里已标 FAILED、
 * 文档已标 FAILED），这里只做"记日志 + 确认"，不做任何重试。
 * 生产环境里这一层通常会接到告警系统（钉钉/邮件），第 11 周接入监控时再扩展。
 */
@Component
public class DeadLetterConsumer {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterConsumer.class);

    private final ObjectMapper objectMapper;

    public DeadLetterConsumer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitConfig.TASK_DLQ)
    public void onDeadLetter(
            String payload,
            Channel channel,
            @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) {

        try {
            TaskMessage message = objectMapper.readValue(payload, TaskMessage.class);
            log.error("dead-lettered document task: taskId={}, documentId={}, idempotencyKey={}",
                    message.taskId(), message.documentId(), message.idempotencyKey());
        } catch (JsonProcessingException e) {
            log.error("dead-lettered malformed message: payload={}", payload);
        }

        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException e) {
            log.error("failed to ack dead letter, deliveryTag={}", deliveryTag, e);
        }
    }
}
