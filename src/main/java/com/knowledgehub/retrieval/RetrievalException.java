package com.knowledgehub.retrieval;

/**
 * 检索/索引层的外部故障（ES 不可用、写入被拒、维度不匹配等）。
 *
 * 为什么不复用 document.storage.StorageException：
 *   两者都是"外部依赖挂了"，但处置方式不同——对象存储失败文档要标 FAILED、
 *   用户会去重新上传；而 ES 失败是"派生索引没建成"，正确处置是重试后
 *   仍失败就重建索引（第 8 周 /reindex），文档本身的数据完好无损。
 *   共用一个异常类型会让 catch 分支无法按故障来源区分，最后只能笼统地
 *   "全标 FAILED"，把一个可自愈的问题报成了用户可见的失败。
 *
 * 为什么不继承 BusinessException：
 *   BusinessException 是"业务规则被违反"，会带对外错误码、由 GlobalExceptionHandler
 *   转成 4xx。ES 挂了不是调用方的错，映射成 5xx 才对，所以走 RuntimeException 分支。
 */
public class RetrievalException extends RuntimeException {

    public RetrievalException(String message) {
        super(message);
    }

    public RetrievalException(String message, Throwable cause) {
        super(message, cause);
    }
}
