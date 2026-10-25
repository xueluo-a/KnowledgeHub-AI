package com.knowledgehub.document.upload;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文件头探测：靠魔数判断文件真实类型，不信扩展名、不信 Content-Type。
 *
 * 为什么必须做这一步（四重校验里唯一真正防住攻击的一环）：
 *   扩展名和 Content-Type 都是客户端给的，改一个字母就能骗过。
 *   把一个 .exe 改名成 .pdf 上传，只查扩展名的实现会照单全收；
 *   而第 6 周的 PDFBox 打开它时会抛一堆底层异常，最终表现为"文档处理失败"，
 *   排查时完全看不出是上传环节放进来的脏文件。
 *
 * 为什么不用 Apache Tika：
 *   Tika 能识别上千种格式，准确率更高，但它不在本项目锁定的技术栈内，
 *   且 tika-core + tika-parsers-standard-package 会引入约 60MB 依赖
 *   （含 POI、PDFBox、jackcess 等），与第 6 周"按需引入 PDFBox"的规划重叠。
 *   本项目只支持三种类型，魔数表手写不过几十行，代价对比非常明确。
 *   如果将来要支持十种以上格式，再引入 Tika，那时它带来的收益才抵得上依赖成本。
 *
 * 为什么文本类型用"排除二进制"而不是"必须能按 UTF-8 解码"：
 *   中文用户的 .txt 有大量 GBK 编码文件，强制 UTF-8 会把它们全部拒掉；
 *   而真正要防的是"把 docx/exe 改名成 txt"，这类文件一定含 NUL 字节或已知魔数，
 *   排除法既挡住了攻击，又不误伤 GBK 文件。
 *   代价是"GBK 的 txt 能通过校验，但第 6 周按 UTF-8 读会乱码"，
 *   这一项留给第 6 周做编码探测（用 ICU4J 或逐编码试解码），本周不引入额外依赖。
 */
public final class FileTypeSniffer {

    /** 只读前 512 字节：所有已知魔数都在前 16 字节内，512 足够且不会带来额外 I/O。 */
    public static final int HEAD_LENGTH = 512;

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};

    /**
     * 已知的二进制签名表。顺序即匹配顺序，短的放后面避免前缀互相覆盖。
     * 值是对人可读的格式名，只用于日志与错误定位，不参与业务判断。
     */
    private static final Map<String, byte[]> BINARY_SIGNATURES = new LinkedHashMap<>();

    static {
        // Office 2007+ / jar / apk / epub 都是 zip 容器，docx 改名为 txt 最常见
        BINARY_SIGNATURES.put("zip/docx/xlsx/pptx", new byte[]{0x50, 0x4B, 0x03, 0x04});
        // Office 97-2003 的复合文档格式（.doc/.xls/.ppt）
        BINARY_SIGNATURES.put("ole2/doc/xls/ppt",
                new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
                        (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1});
        BINARY_SIGNATURES.put("png", new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        BINARY_SIGNATURES.put("jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
        BINARY_SIGNATURES.put("gif", new byte[]{0x47, 0x49, 0x46, 0x38});
        BINARY_SIGNATURES.put("rar", new byte[]{0x52, 0x61, 0x72, 0x21, 0x1A, 0x07});
        BINARY_SIGNATURES.put("7z", new byte[]{0x37, 0x7A, (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C});
        BINARY_SIGNATURES.put("gzip", new byte[]{0x1F, (byte) 0x8B});
        BINARY_SIGNATURES.put("elf/so", new byte[]{0x7F, 0x45, 0x4C, 0x46});
        // Windows PE（.exe/.dll）的 MZ 头，最短的签名放最后，避免与上面冲突
        BINARY_SIGNATURES.put("exe/dll", new byte[]{0x4D, 0x5A});
    }

    private FileTypeSniffer() {
    }

    /**
     * 读文件头。文件比 maxBytes 短时返回实际长度（空文件返回空数组）。
     *
     * 用 readNBytes 而不是循环 read：后者在文件比缓冲区小时会退化成多次系统调用，
     * 而 readNBytes 一次就够，且它保证"要么读满、要么到 EOF"，语义更直接。
     */
    public static byte[] readHead(Path file, int maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(maxBytes);
        }
    }

    /**
     * 是否以 PDF 魔数开头。
     */
    public static boolean isPdf(byte[] head) {
        return startsWith(head, PDF_MAGIC);
    }

    /**
     * 返回识别出的二进制格式名（如 "zip/docx/xlsx/pptx"），未识别返回 null。
     *
     * 注意 PDF 也算二进制，但它单独用 isPdf 判断：PDF 是本项目唯一允许的二进制类型，
     * 直接扔进"二进制就拒绝"的列表里会把合法文件也拦掉。
     */
    public static String detectBinarySignature(byte[] head) {
        for (Map.Entry<String, byte[]> entry : BINARY_SIGNATURES.entrySet()) {
            if (startsWith(head, entry.getValue())) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * 头部是否含 NUL 字节。
     *
     * 纯文本永远不会有 0x00，而几乎所有的二进制容器在头部就会出现 0x00
     * （zip 的 local file header 里全是长度字段、PE 头、PNG 的 IHDR 等）。
     * 这是"排除法"里最便宜也最有效的一条判据。
     */
    public static boolean containsNulByte(byte[] head) {
        if (head == null) {
            return false;
        }
        for (byte b : head) {
            if (b == 0x00) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWith(byte[] head, byte[] prefix) {
        if (head == null || head.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (head[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
