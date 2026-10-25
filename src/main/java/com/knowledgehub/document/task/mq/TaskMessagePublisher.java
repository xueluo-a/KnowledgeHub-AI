package com.knowledgehub.document.task.mq;

import com.knowledgehub.document.task.dto.TaskMessage;

/**
 * 任务消息发布端口。
 *
 * 为什么定义一个接口而不是让入队逻辑直接依赖 RabbitTemplate：
 *   1) 可测试：集成测试里换成内存实现，就能断言"到底发布了哪些消息、顺序如何"，
 *      不需要真的跑一个 RabbitMQ（本机开发也没有）。
 *   2) 依赖收敛：只有 RabbitTaskMessagePublisher 一个类 import org.springframework.amqp.*，
 *      broker 相关异常不会泄漏到调度逻辑里。
 *   3) 语义清晰：入队逻辑要的只是"把这个任务投递出去"，不该关心 exchange/queue 叫什么。
 */
public interface TaskMessagePublisher {

    /**
     * 发布一条任务消息。失败时抛异常，由调用方决定是否交给扫描器兜底。
     *
     * @param message 待发布的任务消息
     */
    void publish(TaskMessage message);
}
