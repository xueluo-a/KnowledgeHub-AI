package com.knowledgehub.document.upload;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 上传相关配置。
 *
 * maxFileSize 在这里出现，同时被 application.yml 里的 spring.servlet.multipart 引用，
 * 这是有意的"单一数值、两个消费者"：
 *   Servlet 容器用它拒绝超大请求（第一道闸，在进 Controller 之前）；
 *   Service 用它做二次校验（第二道闸，防止配置漂移或将来换成非 multipart 的上传方式）。
 * 如果两处各写一个字面量，某天只改了其中一处，就会出现"控制器放行、业务拒绝"的
 * 诡异现象，或者反过来——容器放进来一个 200MB 的文件，业务校验却用 20MB 判断。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.upload")
public class UploadProperties {

    /**
     * 单文件上限。用 DataSize 而不是 long：
     * 配置文件里可以写 20MB / 20MB / 1GB，语义自明；
     * 用 long 就得约定单位是字节还是 MB，而这个约定一定会有人记错。
     */
    @NotNull
    private DataSize maxFileSize = DataSize.ofMegabytes(20);

    /**
     * 单个知识库的文档数量上限。
     *
     * 为什么这是一个业务口径而不是技术限制：
     *   500 份文档已经是一个知识库能保持检索质量的量级上限，
     *   超过这个量说明用户应该拆分知识库（不同主题混在一个库里，召回会互相干扰）。
     */
    @Min(1)
    private int maxDocumentsPerKb = 500;

    public DataSize getMaxFileSize() {
        return maxFileSize;
    }

    public void setMaxFileSize(DataSize maxFileSize) {
        this.maxFileSize = maxFileSize;
    }

    public int getMaxDocumentsPerKb() {
        return maxDocumentsPerKb;
    }

    public void setMaxDocumentsPerKb(int maxDocumentsPerKb) {
        this.maxDocumentsPerKb = maxDocumentsPerKb;
    }
}
