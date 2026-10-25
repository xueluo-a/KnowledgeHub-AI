package com.knowledgehub.document.task.handler;

import com.knowledgehub.document.task.dto.DocumentTaskContext;

/**
 * 文档处理器的扩展点。
 *
 * 为什么把"处理"抽象成接口，而不是让 DocumentTaskProcessor 直接写死处理逻辑：
 *   调度框架（领取、幂等、重试、死信）是稳定的，而"具体处理什么"是逐步长出来的——
 *   第 5 周只有占位实现，第 6 周换成解析切分，第 7 周追加索引。
 *   用接口隔离后，处理器演进时调度框架一行不用改，这是把"变化的部分"和
 *   "不变的部分"分开的标准做法。
 *
 * 约定：处理器内部抛出的任何异常都被视为"本次处理失败"，由调度框架决定
 * 重试还是进死信。处理器不需要也不应该自己处理重试逻辑。
 */
public interface DocumentTaskHandler {

    /**
     * 处理一个文档任务。
     *
     * @param context 任务上下文（taskId + documentId），不含可变状态
     */
    void handle(DocumentTaskContext context);
}
