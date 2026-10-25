package com.knowledgehub.document.upload;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件头探测的单元测试。
 *
 * 全是不依赖 Spring 的纯函数测试：这类"安全相关的判断逻辑"最应该这样测——
 * 用真实字节构造用例，跑得比集成测试快两个数量级，覆盖的分支却更全。
 */
class FileTypeSnifferTest {

    @Test
    void shouldRecognizePdfMagic() {
        assertTrue(FileTypeSniffer.isPdf("%PDF-1.7\n%âãÏÓ\n".getBytes(StandardCharsets.ISO_8859_1)));
        assertTrue(FileTypeSniffer.isPdf("%PDF-".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void shouldRejectNonPdf() {
        assertFalse(FileTypeSniffer.isPdf("hello world".getBytes(StandardCharsets.UTF_8)));
        // 只差一个字符也不算，避免"包含 %PDF 字样但其实是文本"的文件被放行
        assertFalse(FileTypeSniffer.isPdf(" %PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void shouldTolerateShortOrEmptyHead() {
        assertFalse(FileTypeSniffer.isPdf(new byte[0]));
        assertFalse(FileTypeSniffer.isPdf(null));
        assertNull(FileTypeSniffer.detectBinarySignature(new byte[]{0x50}));
        assertFalse(FileTypeSniffer.containsNulByte(new byte[0]));
        assertFalse(FileTypeSniffer.containsNulByte(null));
    }

    @Test
    void shouldDetectKnownBinarySignatures() {
        assertEquals("zip/docx/xlsx/pptx",
                FileTypeSniffer.detectBinarySignature(new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00}));
        assertEquals("png", FileTypeSniffer.detectBinarySignature(
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}));
        assertEquals("jpeg", FileTypeSniffer.detectBinarySignature(
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}));
        assertEquals("exe/dll", FileTypeSniffer.detectBinarySignature(
                "MZ\u0000\u0000".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    void shouldNotFlagPlainTextAsBinary() {
        assertNull(FileTypeSniffer.detectBinarySignature(
                "# 标题\n正文内容".getBytes(StandardCharsets.UTF_8)));
        assertFalse(FileTypeSniffer.containsNulByte(
                "纯文本没有 NUL".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldDetectNulByteInBinaryContent() {
        // 一个没有登记签名表、但含 NUL 的自定义容器：靠 NUL 兜底拦下来
        byte[] head = {0x01, 0x02, 0x00, 0x03};
        assertTrue(FileTypeSniffer.containsNulByte(head));
    }

    @Test
    void shouldReadOnlyHeadBytes(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("big.txt");
        byte[] content = new byte[2000];
        content[0] = 'A';
        content[1999] = 'Z';
        Files.write(file, content);

        byte[] head = FileTypeSniffer.readHead(file, FileTypeSniffer.HEAD_LENGTH);
        assertEquals(FileTypeSniffer.HEAD_LENGTH, head.length);
        assertEquals('A', head[0]);
    }

    @Test
    void shouldReturnWholeContentWhenFileShorterThanHead(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("small.txt");
        byte[] content = "hi".getBytes(StandardCharsets.UTF_8);
        Files.write(file, content);

        assertArrayEquals(content, FileTypeSniffer.readHead(file, FileTypeSniffer.HEAD_LENGTH));
        assertArrayEquals(new byte[0], FileTypeSniffer.readHead(
                Files.createFile(dir.resolve("empty.txt")), FileTypeSniffer.HEAD_LENGTH));
    }
}
