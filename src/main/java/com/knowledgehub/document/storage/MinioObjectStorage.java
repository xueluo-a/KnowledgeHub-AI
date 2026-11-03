package com.knowledgehub.document.storage;

import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.http.Method;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * MinIO 实现（S3 协议）。
 *
 * 全项目只有这个类会 import io.minio.*，SDK 的十来种受检异常在这里统一收敛成
 * StorageException，业务层不需要知道 S3 的错误码。
 */
public class MinioObjectStorage implements ObjectStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioObjectStorage.class);

    /** S3 协议对预签名 URL 的硬上限：7 天。超过会被服务端拒绝，这里提前拦住。 */
    private static final Duration MAX_PRESIGN_TTL = Duration.ofDays(7);

    /** 分片大小传 -1，由 SDK 按对象大小自动决定（小于 5MB 走单次 PUT）。 */
    private static final long UNKNOWN_PART_SIZE = -1L;

    private final MinioClient client;

    private final StorageProperties properties;

    public MinioObjectStorage(MinioClient client, StorageProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public void put(String objectKey, Path file, long size, String contentType) {
        try (InputStream in = Files.newInputStream(file)) {
            client.putObject(PutObjectArgs.builder()
                    .bucket(properties.getBucket())
                    .object(objectKey)
                    .stream(in, size, UNKNOWN_PART_SIZE)
                    // contentType 由服务端探测得到，不是客户端声明的那个。
                    // 这一步决定了浏览器从预签名 URL 下载时按什么类型处理。
                    .contentType(contentType)
                    .build());
            log.debug("object stored: bucket={}, key={}, size={}",
                    properties.getBucket(), objectKey, size);
        } catch (IOException e) {
            throw new StorageException("failed to read staged file: " + file, e);
        } catch (Exception e) {
            // PutObject 声明了 8 种受检异常（网络、签名、服务端错误等）。
            // 它们对上层没有区别，都是"存不进去"，统一收敛。
            throw new StorageException(
                    "failed to put object: bucket=" + properties.getBucket()
                            + ", key=" + objectKey, e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(properties.getBucket())
                    .object(objectKey)
                    .build());
            log.debug("object removed: key={}", objectKey);
        } catch (Exception e) {
            // 补偿删除失败不抛出：调用点通常在 catch 块里处理另一个异常，
            // 这里再抛会掩盖原始异常，从而丢失真正的故障原因。
            // 代价是可能留下一个孤儿对象，由第 8 周的对账任务清理。
            log.warn("failed to remove object (orphan may remain): key={}", objectKey, e);
        }
    }

    @Override
    public InputStream get(String objectKey) {
        try {
            // getObject 返回的流是惰性的：字节在真正 read 时才从 MinIO 拉取，
            // 所以这里只做一次请求发起，真正的 IO 发生在消费方（解析器）。
            return client.getObject(GetObjectArgs.builder()
                    .bucket(properties.getBucket())
                    .object(objectKey)
                    .build());
        } catch (Exception e) {
            throw new StorageException(
                    "failed to get object: bucket=" + properties.getBucket()
                            + ", key=" + objectKey, e);
        }
    }

    @Override
    public String presignedGetUrl(String objectKey, Duration ttl, String contentDisposition) {
        Duration effective = ttl == null || ttl.isNegative() || ttl.isZero()
                ? properties.getPresignTtl()
                : ttl;
        if (effective.compareTo(MAX_PRESIGN_TTL) > 0) {
            throw new IllegalArgumentException(
                    "presign ttl must not exceed " + MAX_PRESIGN_TTL + ": " + effective);
        }

        try {
            GetPresignedObjectUrlArgs.Builder builder = GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(properties.getBucket())
                    .object(objectKey)
                    .expiry((int) effective.toSeconds(), TimeUnit.SECONDS);

            if (contentDisposition != null && !contentDisposition.isBlank()) {
                // response-content-disposition 是 S3 的"响应头覆盖"参数：
                // 它作用在 MinIO 返回的响应上，而不是对象元数据上。
                // 好处是不需要为了改名重新上传对象；代价是这个参数会进签名，
                // 所以它不能在前端拼接（改了就签名不匹配），必须服务端生成。
                builder.extraQueryParams(Map.of(
                        "response-content-disposition", contentDisposition));
            }

            return client.getPresignedObjectUrl(builder.build());
        } catch (Exception e) {
            throw new StorageException(
                    "failed to presign url: bucket=" + properties.getBucket()
                            + ", key=" + objectKey, e);
        }
    }

    @Override
    public Duration defaultPresignTtl() {
        return properties.getPresignTtl();
    }
}
