package com.knowledgehub.document.support;

import com.knowledgehub.document.storage.ObjectStorage;
import com.knowledgehub.document.storage.StorageProperties;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.messages.Item;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 集成测试用的存储断言工具（第 8 周新增）。
 *
 * 为什么需要它：第 4~7 周的测试用 InMemoryObjectStorage 观察"到底写了什么"，
 * 但它是一份与生产无关的存储实现——它的 presignedGetUrl 返回假 URL、
 * delete 不幂等、key 规则也不校验。第 8 周把存储换成 Testcontainers 起的真实 MinIO 后，
 * 断言仍然需要"看对象内容"，但必须通过真实客户端去取，于是有了这个工具。
 *
 * 为什么它是 @Component 而不是静态工具类：
 *   它需要 MinioClient 与 StorageProperties（连接地址由 Testcontainers 动态注入），
 *   这些都是运行期才知道的。做成 bean 由容器注入，比在每个测试里手工 new 更不容易错。
 *   放在 src/test 下意味着它不会进入生产包。
 *
 * 它只做"读与清理"，不做业务写入：业务写入必须走被测代码（ObjectStorage.put），
 * 否则测试就绕过了真正要验证的那条路径。putBytes 是给"预置一份原始文档"用的
 * （模拟历史数据），这一点在方法注释里也写明了。
 */
@Component
public class StorageTestSupport {

    private final MinioClient client;

    private final ObjectStorage storage;

    private final StorageProperties properties;

    public StorageTestSupport(MinioClient client, ObjectStorage storage, StorageProperties properties) {
        this.client = client;
        this.storage = storage;
        this.properties = properties;
    }

    /**
     * 清空桶里的全部对象。
     *
     * 为什么必须手工清：@Transactional 能回滚数据库，但对象存储不参与事务。
     * 不清的话上一个用例留下的对象会让"存储里应该只有 1 个对象"这类断言随机失败。
     */
    public void clear() {
        for (String key : keys()) {
            try {
                client.removeObject(RemoveObjectArgs.builder()
                        .bucket(properties.getBucket())
                        .object(key)
                        .build());
            } catch (Exception e) {
                throw new IllegalStateException("failed to clear object: " + key, e);
            }
        }
    }

    public int count() {
        return keys().size();
    }

    public List<String> keys() {
        List<String> keys = new ArrayList<>();
        try {
            Iterable<Result<Item>> items = client.listObjects(ListObjectsArgs.builder()
                    .bucket(properties.getBucket())
                    .recursive(true)
                    .build());
            for (Result<Item> item : items) {
                keys.add(item.get().objectName());
            }
        } catch (Exception e) {
            throw new IllegalStateException("failed to list objects", e);
        }
        return keys;
    }

    public byte[] bytes(String key) {
        try (InputStream in = storage.get(key)) {
            return in.readAllBytes();
        } catch (Exception e) {
            throw new IllegalStateException("failed to read object: " + key, e);
        }
    }

    public String contentType(String key) {
        try {
            return client.statObject(StatObjectArgs.builder()
                    .bucket(properties.getBucket())
                    .object(key)
                    .build()).contentType();
        } catch (Exception e) {
            throw new IllegalStateException("failed to stat object: " + key, e);
        }
    }

    /**
     * 预置一份原始对象（模拟"历史已存在的文件"，或给解析测试准备输入）。
     *
     * 为什么这里可以绕过 ObjectStorage：ObjectStorage.put 的入参是本地临时文件，
     * 而测试手里是内存里的字节。写临时文件再调 put 会更"真实"，但那段代码
     * 会把测试写得更绕且没有额外收益——被测代码里的 put 路径由上传用例覆盖。
     */
    public void putBytes(String key, byte[] bytes, String contentType) {
        Path temp = null;
        try {
            temp = Files.createTempFile("kh-test-", ".bin");
            Files.write(temp, bytes);
            storage.put(key, temp, bytes.length, contentType);
        } catch (Exception e) {
            throw new IllegalStateException("failed to seed object: " + key, e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignored) {
                    // 临时文件删不掉不影响测试结论
                }
            }
        }
    }

    /**
     * 从预签名 URL 里取出 content-disposition 参数并解码。
     *
     * 为什么不再由存储实现提供 getter：
     *   真实实现只在"签 URL"这一刻把 contentDisposition 放进查询参数，
     *   它本身不保存这个值。断言必须回到"用户真正拿到的那个 URL"上，
     *   这才是第 4 周那条规则的验证方式——文案在链接里，而不是在某个内存字段里。
     */
    public String dispositionOf(String presignedUrl) {
        int idx = presignedUrl.indexOf("response-content-disposition=");
        if (idx < 0) {
            throw new AssertionError("presigned url carries no content-disposition: " + presignedUrl);
        }
        String raw = presignedUrl.substring(idx + "response-content-disposition=".length());
        int amp = raw.indexOf('&');
        if (amp >= 0) {
            raw = raw.substring(0, amp);
        }
        // 查询参数本身是 URL 编码的，解码一次得到签名的原始值
        // （原始值里仍然保留 RFC 5987 的百分号编码，这是我们要断言的形态）
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    /** 读取一个字节数组作为流（少数用例需要 InputStream 形态）。 */
    public InputStream stream(String key) {
        return new ByteArrayInputStream(bytes(key));
    }
}
