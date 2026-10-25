package com.knowledgehub.document.storage;

/**
 * 对象存储的基础设施故障。
 *
 * 为什么继承 RuntimeException 而不是 BusinessException：
 *   BusinessException 表达的是"业务规则不允许"（比如重名、超配额），
 *   它的 message 会进日志但堆栈被 GlobalExceptionHandler 吞掉（只 warn 一行）。
 *   而 MinIO 连不上是基础设施故障，排查时必须看到完整堆栈和底层 cause。
 *   继承 RuntimeException 后它落到兜底处理器，日志里有完整 stacktrace，
 *   对外仍然是统一的 INTERNAL_ERROR(500)，不会把部署细节泄漏给客户端。
 *
 * 为什么不用受检异常：
 *   存储不可用在本项目里没有任何"调用方可以补救"的分支，
 *   声明受检异常只会让每一层都写一遍 try-catch 再原样抛出。
 */
public class StorageException extends RuntimeException {

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }

    public StorageException(String message) {
        super(message);
    }
}
