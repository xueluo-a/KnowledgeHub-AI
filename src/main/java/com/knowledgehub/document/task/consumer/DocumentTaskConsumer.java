package com.knowledgehub.document.task.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.mq.RabbitConfig;
import com.knowledgehub.document.task.processor.DocumentTaskProcessor;
import com.knowledgehub.document.task.processor.MessageDisposition;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 任务队列的消费者薄壳。
 *
 * 这个类只做三件事：收消息 → 反序列化 → 按调度结果 ack/reject。
 * 所有业务调度逻辑都在 DocumentTaskProcessor 里，这里不写任何状态判断，
 * 因此它不需要、也无法在无 broker 的环境下被测试 —— 这正是分层的目的。
 *
 * acknowledge-mode 是 manual（见 application.yml），所以每次消费结束时
 * 必须显式 basicAck 或 basicReject，否则消息会一直卡在 unacked 状态，
 * 消费者重连后又被重新投递。
 */
@Component
public class DocumentTaskConsumer {

    private static final Logger log = LoggerFactory.getLogger(DocumentTaskConsumer.class);

    private final DocumentTaskProcessor processor;

    private final ObjectMapper objectMapper;

    public DocumentTaskConsumer(DocumentTaskProcessor processor, ObjectMapper objectMapper) {
        this.processor = processor;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitConfig.TASK_QUEUE)
    public void onMessage(
            String payload,
            Channel channel,
            @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) {

        TaskMessage message;
        try {
            message = objectMapper.readValue(payload, TaskMessage.class);
        } catch (JsonProcessingException e) {
            // 消息体根本不是合法 JSON：重试也救不回来，直接进死信供人工排查
            log.error("malformed task message, dead-lettering: payload={}", payload, e);
            reject(channel, deliveryTag);
            return;
        }

        MessageDisposition disposition = processor.process(message);
        if (disposition == MessageDisposition.REJECT) {
            reject(channel, deliveryTag);
        } else {
            ack(channel, deliveryTag);
        }
    }

    private void ack(Channel channel, long deliveryTag) {
        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException e) {
            log.error("failed to ack message, deliveryTag={}", deliveryTag, e);
        }
    }

    private void reject(Channel channel, long deliveryTag) {
        try {
            // requeue=false：不回主队列，按死信配置路由进死信队列
            channel.basicReject(deliveryTag, false);
        } catch (IOException e) {
            log.error("failed to reject message, deliveryTag={}", deliveryTag, e);
        }
    }
}
