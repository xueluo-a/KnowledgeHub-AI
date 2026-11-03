package com.knowledgehub.document.task.handler;

import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.enums.TaskType;

/**
 * 文档处理器的扩展点。
 *
 * 为什么把"处理"抽象成接口，而不是让 DocumentTaskProcessor 直接写死处理逻辑：
 *   调度框架（领取、幂等、重试、死信）是稳定的，而"具体处理什么"是逐步长出来的——
 *   第 5 周只有占位实现，第 6 周换成解析切分，第 7 周追加索引，第 8 周多了清理。
 *   用接口隔离后，处理器演进时调度框架一行不用改。
 *
 * 第 8 周从"一个处理器"变成"一组处理器"：
 *   task_type 决定走哪个实现。分发方式与第 6 周的文本抽取器一致——
 *   注入 List<DocumentTaskHandler>，按 supports(TaskType) 选，
 *   新增任务类型只加一个实现类，处理器和调度框架都不动。
 *
 * 约定：处理器内部抛出的任何异常都被视为"本次处理失败"，由调度框架决定
 * 重试还是进死信。处理器不需要也不应该自己处理重试逻辑。
 */
public interface DocumentTaskHandler {

    /**
     * 本处理器负责哪一类任务。
     *
     * 为什么用 supports 而不是让实现类自己声明一个枚举字段供扫描：
     *   注解式声明（比如 @TaskHandler(TaskType.PARSE)）也能做，
     *   但那要把分发逻辑写成反射扫描，出错时（漏标、重复标）只能在启动后才发现。
     *   一个方法就够用，且编译期就能保证"每个实现都回答了这个问题"。
     */
    boolean supports(TaskType type);

    /**
     * 处理一个文档任务。
     *
     * @param context 任务上下文（taskId + documentId + 类型 + 版本号），不含可变状态
     */
    void handle(DocumentTaskContext context);
}
