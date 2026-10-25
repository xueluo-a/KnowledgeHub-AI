package com.knowledgehub.document.task.support;

import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.handler.DocumentTaskHandler;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 可编程的任务处理器替身，用于测试调度框架。
 *
 * 测试需要"让处理成功"或"让处理抛异常"两种行为，以验证成功路径与重试/死信路径。
 * 用一个可配置的 stub 比 Mockito 更直观：直接设置 failWith，处理器就会在下一次
 * handle 时抛出该异常，测试读 handledCount / handled 即可断言被处理的上下文。
 */
public class StubDocumentTaskHandler implements DocumentTaskHandler {

    private final List<DocumentTaskContext> handled = new CopyOnWriteArrayList<>();

    private RuntimeException failWith;

    @Override
    public void handle(DocumentTaskContext context) {
        handled.add(context);
        if (failWith != null) {
            throw failWith;
        }
    }

    public void failWith(RuntimeException exception) {
        this.failWith = exception;
    }

    public List<DocumentTaskContext> handled() {
        return List.copyOf(handled);
    }

    public int handledCount() {
        return handled.size();
    }

    public void clear() {
        handled.clear();
        failWith = null;
    }
}
