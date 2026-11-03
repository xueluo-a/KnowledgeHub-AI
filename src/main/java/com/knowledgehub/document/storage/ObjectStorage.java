package com.knowledgehub.document.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 对象存储端口（port）。
 *
 * 为什么定义一个接口而不是让 Service 直接依赖 MinioClient：
 *   1) 可测试：单元测试与集成测试都不需要真的跑一个 MinIO，
 *      换成内存实现就能断言"到底写进去了什么、key 长什么样"。
 *   2) 可替换：将来换 OSS/S3/Ceph，改一个实现类即可，业务代码零改动。
 *      这不是"过度设计"，因为第 8 周要做对象与索引的对账、删除级联，
 *      这些逻辑只关心"写/删/签名"三个动作，不应该知道 S3 的 API 长什么样。
 *   3) 依赖收敛：只有本包的两个实现类会 import io.minio.*，
 *      minio SDK 的异常类型不会泄漏到业务层。
 *
 * 方法按需增长，不一次性铺开：
 *   第 4 周只有"存原件、删原件、给下载链接"，第 6 周解析要"读原件"所以加了 get。
 *   list/stat/copy 这些第 8 周对账才需要的能力，届时再加，
 *   而不是现在先按想象写一堆用不上的方法。
 */
public interface ObjectStorage {

    /**
     * 上传文件。
     *
     * @param objectKey  对象 key（由 ObjectKeyGenerator 生成，不含用户输入）
     * @param file       本地临时文件
     * @param size       字节数，必须与文件实际大小一致
     * @param contentType 服务端探测出的 MIME
     * @throws StorageException 存储不可用或写入失败
     */
    void put(String objectKey, Path file, long size, String contentType);

    /**
     * 删除对象。对象不存在时视为成功（幂等）。
     *
     * 幂等很重要：补偿删除的调用点是 catch 块，那里已经在处理另一个异常，
     * 如果删除本身再抛"不存在"，原始异常就会被掩盖，日志里只剩一句无关的 no such key。
     */
    void delete(String objectKey);

    /**
     * 读取对象内容（第 6 周解析文档用）。
     *
     * 为什么返回 InputStream 而不是 byte[] 或 Path：
     *   文档上限 20MB，读进 byte[] 会让每个并发解析任务都占一份堆内存。
     *   流式返回让"抽取器"按需消费，MinIO 的 getObject 本身就是流式的，
     *   不需要在中间多一次整体拷贝。调用方负责关闭流（try-with-resources）。
     *
     * @param objectKey 对象 key
     * @return 对象内容的输入流，由调用方关闭
     * @throws StorageException 对象不存在或读取失败
     */
    InputStream get(String objectKey);

    /**
     * 生成短时下载链接。
     *
     * @param objectKey         对象 key
     * @param ttl               有效期
     * @param contentDisposition 期望浏览器使用的文件名与展示方式（见 DownloadDisposition）
     */
    String presignedGetUrl(String objectKey, Duration ttl, String contentDisposition);

    /**
     * 本存储实现签发链接时使用的默认有效期。
     *
     * 为什么由端口提供而不是让业务层去读 StorageProperties：
     *   有效期是"存储策略"的一部分（不同实现可能不同，比如本地文件实现根本不需要有效期）。
     *   业务层要的只是"链接什么时候过期"这个信息，不应该知道它配置在哪个前缀下。
     *   这样把存储换成别家时，业务代码一行不用改。
     */
    Duration defaultPresignTtl();
}
