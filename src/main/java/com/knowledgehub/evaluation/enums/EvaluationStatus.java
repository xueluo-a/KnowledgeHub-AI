package com.knowledgehub.evaluation.enums;

/**
 * 评测运行的三种状态。
 *
 * 为什么不像第 3/5 周那样做成"状态机 + canTransitTo"：
 *   文档状态机是并发控制的核心（多个 worker 抢同一份文档），非法迁移必须被拦住。
 *   评测运行只有一个执行者（线程池大小 1），状态迁移只有一条路
 *   RUNNING → SUCCEEDED / FAILED，不存在分支也不需要 CAS。
 *   给它套一套 EnumMap 迁移表，是"为了对称而对称"——增加的是阅读成本，
 *   换来的是零收益。这里直接用字符串常量，配合 Service 里唯一一处写入点。
 *
 * 为什么库里存名字而不是序号：
 *   与 document_tasks.status 同一约定——`WHERE status = 'RUNNING'` 直接可读。
 *   这张表行数极少，多占的字节完全不是问题。
 */
public final class EvaluationStatus {

    /** 已受理，正在执行。这个状态是唯一"客户端该继续轮询"的状态。 */
    public static final String RUNNING = "RUNNING";

    /** 全部题目处理完毕（允许个别题目标记为失败，见 case_results.error_message）。 */
    public static final String SUCCEEDED = "SUCCEEDED";

    /** 整次运行失败：题集校验不过、知识库不可访问、全部题目都出错等。 */
    public static final String FAILED = "FAILED";

    private EvaluationStatus() {
    }
}
