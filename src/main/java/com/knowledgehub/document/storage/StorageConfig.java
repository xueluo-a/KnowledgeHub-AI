package com.knowledgehub.document.storage;

import io.minio.MinioClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 对象存储装配。
 *
 * 为什么 MinioClient 作为独立 Bean 暴露，而不是在 MinioObjectStorage 里自己 new：
 *   MinioClient 内部持有 OkHttp 的连接池与线程池，是"有状态、有资源"的对象。
 *   交给 Spring 管理生命周期，容器关闭时会跟着关闭连接池；
 *   每 new 一个客户端就多一套连接池，在压测时会表现为连接数莫名翻倍。
 *
 * 为什么不在启动时检查 bucket 是否存在、不存在就建：
 *   1) 应用是否就绪不该依赖基础设施的写权限（很多生产环境只给对象级读写权限，
 *      不给 CreateBucket，启动检查会让应用直接起不来）；
 *   2) 每个副本启动都调一次 makeBucket，等于把幂等操作做了 N 次；
 *   3) 建桶是部署步骤，交给 docker-compose 里的 minio-init 一次性完成，
 *      职责边界清晰：基础设施自己准备自己，应用只假设它已就绪。
 *   代价是"桶不存在"要到第一次上传才暴露（表现为 500 + NoSuchBucket），
 *   这一点写进验收清单：先跑 docker compose up，再启动应用。
 */
@Configuration
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfig {

    @Bean
    public MinioClient minioClient(StorageProperties properties) {
        return MinioClient.builder()
                .endpoint(properties.getEndpoint())
                .credentials(properties.getAccessKey(), properties.getSecretKey())
                .build();
    }

    @Bean
    public ObjectStorage objectStorage(MinioClient minioClient, StorageProperties properties) {
        return new MinioObjectStorage(minioClient, properties);
    }
}
