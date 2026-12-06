package com.knowledgehub.document.storage;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 对象存储配置。
 *
 * 为什么 endpoint 由配置注入而不是写死在代码里：
 *   本地是 http://localhost:9000（Docker 容器），测试/生产是集群内域名，
 *   写死等于每换一个环境就要改代码重新打包。
 *
 * 为什么 accessKey/secretKey 在仓库里有默认值：
 *   这两个默认值只能访问本地开发用的 MinIO 容器（compose 里写死的 root 账号），
 *   没有任何生产价值。真正的环境通过环境变量覆盖（MINIO_ACCESS_KEY 等），
 *   这样新同学 clone 下来直接能跑，而生产不会因为"忘了配"而用上开发密钥。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.storage")
public class StorageProperties {

    /** MinIO 的 S3 API 地址，必须带 http:// 或 https:// 前缀，不要写控制台的 9001 端口。 */
    @NotBlank
    private String endpoint;

    @NotBlank
    private String accessKey;

    @NotBlank
    private String secretKey;

    /** bucket 名必须已存在（由 docker-compose 里的 minio-init 容器创建），应用不做建桶。 */
    @NotBlank
    private String bucket;

    /**
     * 预签名 URL 有效期。
     *
     * 5 分钟是一个有意偏短的取值：签名 URL 是"谁拿到谁能下"的能力凭证，
     * 一旦出现在浏览器历史、Referer、日志里就等于泄露。
     * 而它的正常生命周期只有"前端拿到 → 立刻 window.open"这一瞬间，5 分钟绰绰有余。
     * 上限是 7 天（S3 协议限制），所以这个值不能随便写大。
     */
    @NotNull
    private Duration presignTtl = Duration.ofMinutes(5);

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public void setAccessKey(String accessKey) {
        this.accessKey = accessKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public Duration getPresignTtl() {
        return presignTtl;
    }

    public void setPresignTtl(Duration presignTtl) {
        this.presignTtl = presignTtl;
    }
}
