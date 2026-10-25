package com.knowledgehub.document.support;

import com.knowledgehub.document.storage.ObjectStorage;
import com.knowledgehub.document.storage.StorageException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 内存版对象存储，用于测试。
 *
 * 为什么不用 Mockito mock 掉 ObjectStorage：
 *   mock 只能验证"调用了几次、参数是什么"，验证不了"存进去的字节到底对不对"。
 *   而上传链路最核心的正确性恰好在字节上：临时文件有没有写完、
 *   key 是不是随机、大小是不是对的。一个几十行的内存实现能把这些都断言掉，
 *   复杂度比 mock 的 verify 链还低。
 *
 * 为什么不放在 src/main 里（比如加个 local profile）：
 *   生产代码里多一个"假实现"，就多一条被误用的路径（比如某次配置写错，
 *   线上真的用了内存存储，重启即丢文件）。测试专用代码就该只在测试 classpath 上。
 */
public class InMemoryObjectStorage implements ObjectStorage {

    private final Map<String, byte[]> objects = new LinkedHashMap<>();

    private final Map<String, String> contentTypes = new LinkedHashMap<>();

    private final Map<String, String> dispositions = new LinkedHashMap<>();

    private final Map<String, String> presignedUrls = new LinkedHashMap<>();

    private final List<String> deletedKeys = new CopyOnWriteArrayList<>();

    /** 让 put 抛异常，用于测试"存储故障时不能落库"。 */
    private RuntimeException failPutWith;

    @Override
    public void put(String objectKey, Path file, long size, String contentType) {
        if (failPutWith != null) {
            throw failPutWith;
        }
        try {
            byte[] content = Files.readAllBytes(file);
            if (content.length != size) {
                // 真实实现里 size 与流长度不一致会让 S3 直接报错，这里提前断言，
                // 免得测试里悄悄放过一个"声明 10 字节实际 20 字节"的 bug
                throw new StorageException(
                        "declared size mismatch: declared=" + size + ", actual=" + content.length);
            }
            objects.put(objectKey, content);
            contentTypes.put(objectKey, contentType);
        } catch (IOException e) {
            throw new StorageException("failed to read staged file", e);
        }
    }

    @Override
    public void delete(String objectKey) {
        objects.remove(objectKey);
        contentTypes.remove(objectKey);
        deletedKeys.add(objectKey);
    }

    @Override
    public String presignedGetUrl(String objectKey, Duration ttl, String contentDisposition) {
        String url = "memory://bucket/" + objectKey
                + "?X-Amz-Signature=test-signature&X-Amz-Expires=" + ttl.toSeconds();
        presignedUrls.put(objectKey, url);
        dispositions.put(objectKey, contentDisposition);
        return url;
    }

    @Override
    public Duration defaultPresignTtl() {
        return Duration.ofMinutes(5);
    }

    public void failPutWith(RuntimeException exception) {
        this.failPutWith = exception;
    }

    public boolean contains(String objectKey) {
        return objects.containsKey(objectKey);
    }

    public byte[] bytesOf(String objectKey) {
        return objects.get(objectKey);
    }

    public String contentTypeOf(String objectKey) {
        return contentTypes.get(objectKey);
    }

    public String dispositionOf(String objectKey) {
        return dispositions.get(objectKey);
    }

    public String presignedUrlOf(String objectKey) {
        return presignedUrls.get(objectKey);
    }

    public int size() {
        return objects.size();
    }

    public List<String> deletedKeys() {
        return deletedKeys;
    }

    public void clear() {
        objects.clear();
        contentTypes.clear();
        dispositions.clear();
        presignedUrls.clear();
        deletedKeys.clear();
        failPutWith = null;
    }
}
