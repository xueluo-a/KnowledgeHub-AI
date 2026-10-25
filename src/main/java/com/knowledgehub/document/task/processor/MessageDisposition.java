package com.knowledgehub.document.task.processor;

/**
 * 一条消息被消费后的处置结果。
 *
 * ACK：正常确认（含"任务已终态、重复投递、被人领走"这类跳过场景）。
 * REJECT：拒绝且不重回队列，消息按主队列的死信配置路由进死信队列。
 *
 * 为什么把"怎么处置消息"从消费逻辑里抽成返回值，而不是在消费逻辑里直接 ack/reject：
 *   ack / reject 需要 RabbitMQ 的 Channel 与 deliveryTag，属于传输层的动作。
 *   把它抽成返回值后，DocumentTaskProcessor 只依赖业务对象（mapper、handler），
 *   不依赖任何 RabbitMQ 类型，于是可以在没有 broker 的测试里直接调用并断言结果。
 *   真正调 channel.basicAck / basicReject 的动作由 DocumentTaskConsumer 这个薄壳完成。
 */
public enum MessageDisposition {
    ACK,
    REJECT
}
