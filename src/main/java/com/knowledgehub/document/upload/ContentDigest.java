package com.knowledgehub.document.upload;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 文件内容摘要（SHA-256）。
 *
 * 为什么用 SHA-256 而不是 MD5：
 *   MD5 早已能在秒级构造出碰撞，用它做"内容相同"的判据等于把去重变成可伪造的：
 *   攻击者构造两个 MD5 相同、内容不同的文件，就能用其中一份替换另一份。
 *   SHA-256 目前没有实用碰撞，且 Java 内置、无需额外依赖，没有理由不用。
 *   替代方案 SHA-1 同样已被证伪（SHAttered），直接排除。
 *
 * 为什么按流式分块读，而不是 Files.readAllBytes：
 *   上限虽然是 20MB，但"上限"是校验之后才知道的结论，读取本身发生在校验之前。
 *   一次性读进内存意味着一个 2GB 的文件能直接打爆堆（在 multipart 上限被绕过、
 *   或将来上限调大的情况下）。分块读恒定占用 8KB。
 *
 * 为什么摘要要在"落盘到临时文件之后"算，而不是边上传边算：
 *   校验顺序是 ①扩展名 ②真实类型 ③大小 ④重复检测，其中 ④需要摘要。
 *   如果边接收边算摘要，就必须先收完整个请求才能判断类型，
 *   等于把一个明显非法的文件（比如 500MB 的 exe 改名成 pdf）完整收下来才拒绝。
 *   先落盘、先读头部判类型、再算摘要，能在最早的时间点用最少的 I/O 拒绝。
 */
public final class ContentDigest {

    private static final int BUFFER_SIZE = 8192;

    private ContentDigest() {
    }

    /**
     * 计算文件的 SHA-256，返回 64 位小写十六进制字符串。
     *
     * 返回小写：数据库里存小写、比较时也用小写，避免"十六进制大小写不同导致查不到"，
     * 这是做文件去重最常见的一个数据不一致来源。
     */
    public static String sha256Hex(Path file) throws IOException {
        MessageDigest digest = newSha256();
        byte[] buffer = new byte[BUFFER_SIZE];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * SHA-256 是 JDK 规范强制实现的算法（见 MessageDigest 文档"Every implementation
     * of the Java platform is required to support ... SHA-256"），
     * 拿不到只可能是运行环境被裁剪过，属于不可恢复的部署错误，
     * 所以包成 IllegalStateException 而不是让每个调用方都声明一个永远不可能发生的受检异常。
     */
    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available in this JVM", e);
        }
    }
}
