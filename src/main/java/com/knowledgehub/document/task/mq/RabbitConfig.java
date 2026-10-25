package com.knowledgehub.document.task.mq;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 拓扑声明：任务交换机、主队列、死信交换机、死信队列。
 *
 * 拓扑图：
 *   publisher ──(document.task)──▶ 主队列
 *                                      │ 消费失败且超限 → reject(requeue=false)
 *                                      ▼
 *                                 死信交换机 ──(document.task.dlq)──▶ 死信队列
 *
 * 为什么用 direct 交换机而不是 fanout/topic：
 *   任务只有"文档处理"这一类消费者，不需要按 routing key 分流到多类消费者，
 *   direct + 一个明确的 routing key 是最简单的够用方案。
 *
 * 为什么所有声明都 durable：
 *   broker 重启后队列、交换机、绑定关系都不能丢，否则正在排队的任务凭空消失。
 *   注意：durable 只保证"元数据"不丢，消息是否持久化还取决于消息的 deliveryMode，
 *   这里由 RabbitTemplate 默认的持久化消息保证（convertAndSend 默认 deliveryMode=2）。
 *
 * 为什么死信队列由 RabbitMQ 原生机制接管，而不是手动 publish 进去：
 *   消费失败且达上限时对消息做 basicReject(requeue=false)，broker 会把它按主队列
 *   声明里配置的 x-dead-letter-* 参数自动路由进死信队列。这样"什么算死信"由
 *   broker 统一判定，不会出现业务代码忘记 publish 死信、或 publish 了但 routing 配错。
 */
@Configuration
public class RabbitConfig {

    public static final String TASK_EXCHANGE = "knowledgehub.document.tasks";
    public static final String TASK_QUEUE = "knowledgehub.document.tasks.queue";
    public static final String TASK_ROUTING_KEY = "document.task";

    public static final String TASK_DLX = "knowledgehub.document.tasks.dlx";
    public static final String TASK_DLQ = "knowledgehub.document.tasks.dlq";
    public static final String TASK_DLQ_ROUTING_KEY = "document.task.dlq";

    @Bean
    public DirectExchange taskExchange() {
        return new DirectExchange(TASK_EXCHANGE, true, false);
    }

    @Bean
    public Queue taskQueue() {
        // 主队列带死信配置：被 reject 的消息按下面两个参数路由到死信队列
        return QueueBuilder.durable(TASK_QUEUE)
                .withArgument("x-dead-letter-exchange", TASK_DLX)
                .withArgument("x-dead-letter-routing-key", TASK_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public DirectExchange taskDeadLetterExchange() {
        return new DirectExchange(TASK_DLX, true, false);
    }

    @Bean
    public Queue taskDeadLetterQueue() {
        return QueueBuilder.durable(TASK_DLQ).build();
    }

    @Bean
    public Binding taskBinding() {
        return BindingBuilder.bind(taskQueue()).to(taskExchange()).with(TASK_ROUTING_KEY);
    }

    @Bean
    public Binding taskDeadLetterBinding() {
        return BindingBuilder.bind(taskDeadLetterQueue())
                .to(taskDeadLetterExchange())
                .with(TASK_DLQ_ROUTING_KEY);
    }
}
