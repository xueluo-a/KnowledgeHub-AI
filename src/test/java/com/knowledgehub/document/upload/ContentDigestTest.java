package com.knowledgehub.document.upload;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SHA-256 摘要的单元测试。
 *
 * 用公开的测试向量做断言（NIST 的标准例子），而不是"跑一遍记下结果再写成期望值"——
 * 后者只能证明实现没变，不能证明实现是对的。
 */
class ContentDigestTest {

    /** "abc" 的 SHA-256，NIST FIPS 180-2 附录 B.1 的标准向量。 */
    private static final String ABC_SHA256 =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    /** 空串的 SHA-256，同样是公开标准向量。 */
    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @Test
    void shouldMatchKnownVectorForAbc(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("abc.txt");
        Files.writeString(file, "abc", StandardCharsets.UTF_8);
        assertEquals(ABC_SHA256, ContentDigest.sha256Hex(file));
    }

    @Test
    void shouldMatchKnownVectorForEmptyFile(@TempDir Path dir) throws IOException {
        Path file = Files.createFile(dir.resolve("empty.txt"));
        assertEquals(EMPTY_SHA256, ContentDigest.sha256Hex(file));
    }

    @Test
    void shouldAlwaysReturnLowercaseHex(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("a.md");
        Files.writeString(file, "# 标题", StandardCharsets.UTF_8);

        String digest = ContentDigest.sha256Hex(file);
        assertEquals(64, digest.length(), "SHA-256 的十六进制表示固定 64 位");
        assertEquals(digest.toLowerCase(), digest, "必须是全小写，否则与入库值比较会不一致");
        // 只含 0-9a-f，没有其他字符
        assertTrue(digest.matches("[0-9a-f]{64}"));
    }

    @Test
    void shouldBeStableAcrossCallsAndDifferOnContentChange(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("doc.txt");
        Files.writeString(file, "第一版内容", StandardCharsets.UTF_8);
        String first = ContentDigest.sha256Hex(file);
        assertEquals(first, ContentDigest.sha256Hex(file), "同内容必须同摘要");

        Files.writeString(file, "第二版内容", StandardCharsets.UTF_8);
        assertNotEquals(first, ContentDigest.sha256Hex(file), "内容变了摘要必须变");
    }

    @Test
    void shouldHashLargeFileInChunks(@TempDir Path dir) throws IOException {
        // 跨过 8192 字节的缓冲区边界，确保分块循环没有漏读最后一段
        Path file = dir.resolve("large.bin");
        byte[] content = new byte[20_000];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i % 251);
        }
        Files.write(file, content);

        String digest = ContentDigest.sha256Hex(file);
        assertTrue(digest.matches("[0-9a-f]{64}"));
        // 与"整体算一次"的结果对比：用 MessageDigest 直接算全量作为对照
        assertEquals(referenceSha256(content), digest);
    }

    private static String referenceSha256(byte[] content) {
        try {
            byte[] raw = java.security.MessageDigest.getInstance("SHA-256").digest(content);
            return java.util.HexFormat.of().formatHex(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
