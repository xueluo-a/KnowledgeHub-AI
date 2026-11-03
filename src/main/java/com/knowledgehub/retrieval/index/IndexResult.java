package com.knowledgehub.retrieval.index;

/**
 * 一次索引写入的结果。
 *
 * 为什么不再用 int 返回"写了几条"（第 7 周的做法）：
 *   第 8 周多了"整个任务被判为过期、什么都没写"这条路径。如果仍用 int，
 *   它和"文档没有可索引内容"都会返回 0，而这两件事的后续处理完全不同：
 *     - 空文档：索引已被清空，文档可以正常进入 READY（它本来就该是空的）；
 *     - 过期任务：索引保持更新版本的内容，本任务应该正常结束但不需要任何后续动作。
 *   调用方要靠返回值区分它们，否则只能去翻日志。用一个显式的小 record 表达，
 *   比在 int 上加约定（比如 -1 表示过期）更难写错。
 */
public record IndexResult(int chunkCount, boolean discarded) {

    /** 写入成功（chunkCount 为 0 表示文档确实没有可索引内容）。 */
    public static IndexResult indexed(int chunkCount) {
        return new IndexResult(chunkCount, false);
    }

    /**
     * 本次任务过期：索引里已经是更新的版本，本次什么都没做。
     *
     * 方法名不能叫 discarded()：record 的组件访问器就是 discarded()，
     * 同名静态方法会与之冲突（编译报"记录中的访问器方法无效"）。
     * 这个命名坑值得记一笔——record + 静态工厂同时用时，工厂名要避开组件名。
     */
    public static IndexResult stale() {
        return new IndexResult(0, true);
    }
}
