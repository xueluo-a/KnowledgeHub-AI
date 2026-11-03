package com.knowledgehub.document.parsing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 文本片段（chunk content）的 SHA-256。
 *
 * 为什么不复用第 4 周的 ContentDigest：
 *   ContentDigest 算的是"文件"摘要（读 InputStream / Path），而 chunk 的
 *   content_hash 算的是内存里的"字符串"摘要，输入形态完全不同。硬塞进同一个类
 *   会让它承担两种职责，且将来 chunk 若改用 xxHash 这类更快算法，改文件类会被牵连。
 *   两者各自独立、各管一段，代价只是重复 10 行 MessageDigest 初始化（可接受）。
 *
 * 为什么 content_hash 用 SHA-256 而不是更快的 MurmurHash：
 *   content_hash 的用途是第 8 周判断"重解析后 chunk 是否变化，没变的跳过 ES 写入"。
 *   它需要的是"碰撞概率低到可忽略"，而不是"快"。MurmurHash 快，但 32/128 位版本
 *   碰撞率在大量 chunk 下不再可忽略，且不是 JDK 内置。SHA-256 内置、足够安全，
 *   算一个几百字符的字符串成本可忽略，没有理由换。
 */
public final class ContentHash {

    private ContentHash() {
    }

    /**
     * 计算字符串的 SHA-256，返回 64 位小写十六进制。
     *
     * 固定用 UTF-8 编码：同一个字符串在不同 JVM 默认编码下若编码不同，摘要会不同，
     * 导致"内容没变却被判为变了"。UTF-8 是显式声明，杜绝这种隐式漂移。
     */
    public static String sha256Hex(String text) {
        MessageDigest digest = newSha256();
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(digest.digest(bytes));
    }

    /**
     * SHA-256 是 JDK 规范强制实现的算法，拿不到只可能是运行环境被裁剪过，
     * 属于不可恢复的部署错误，包成 IllegalStateException 而不是受检异常。
     */
    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available in this JVM", e);
        }
    }
}
