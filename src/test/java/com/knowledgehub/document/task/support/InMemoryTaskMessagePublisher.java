package com.knowledgehub.document.task.support;

import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.mq.TaskMessagePublisher;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 内存版任务消息发布器，用于测试。
 *
 * 为什么不用 Mockito mock 掉 TaskMessagePublisher：
 *   mock 只能 verify"调了几次"，而测试真正关心的是"到底发布了哪些消息、顺序如何"，
 *   内存列表能把这些直接断言出来。而且扫描器、入队、处理器都依赖同一个发布器，
 *   用一个共享的内存实现，可以在测试里看到全链路的发布记录，比分散的 mock 更直观。
 */
public class InMemoryTaskMessagePublisher implements TaskMessagePublisher {

    private final List<TaskMessage> published = new CopyOnWriteArrayList<>();

    @Override
    public void publish(TaskMessage message) {
        published.add(message);
    }

    public List<TaskMessage> published() {
        return List.copyOf(published);
    }

    public int size() {
        return published.size();
    }

    public void clear() {
        published.clear();
    }
}
