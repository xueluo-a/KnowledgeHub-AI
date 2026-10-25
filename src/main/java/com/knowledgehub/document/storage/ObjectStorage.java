package com.knowledgehub.document.storage;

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
 * 为什么只有三个方法：
 *   本周只需要"存原件、删原件（补偿用）、给一个短时下载链接"。
 *   不做 list/stat/copy —— 第 8 周做对账时再加，届时按需扩展，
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
