package com.knowledgehub.document.upload;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.enums.DocumentType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 四重校验中的前三重：文件名合法性、体积、类型（扩展名 + 真实内容）。
 * 第四重"数量"需要查库，留在 DocumentServiceImpl 里做 —— 本类是纯函数式的，
 * 不依赖任何 Mapper，因此可以用普通 JUnit 测试覆盖全部分支，不需要起 Spring。
 *
 * 校验顺序是刻意安排的（从便宜到昂贵）：
 *   ① 文件名（纯内存）→ ② 体积（纯内存）→ ③ 扩展名（纯内存）→ ④ 文件头（需要已落盘）
 * 便宜的先做，能在不读一个字节内容的情况下拒掉大量脏请求；
 * 反过来先读文件头再判扩展名，等于为一个 `virus.exe` 白读 512 字节。
 */
@Component
public class UploadValidator {

    private static final Logger log = LoggerFactory.getLogger(UploadValidator.class);

    /**
     * 文件名长度上限，与 documents.name 的 VARCHAR(255) 对齐。
     * 在入口就拦住，而不是等 INSERT 时报 Data too long：
     * 那时错误发生在几百行之外，日志里只有一条 SQL 异常，排查成本完全不同。
     */
    private static final int MAX_FILENAME_LENGTH = 255;

    private final UploadProperties uploadProperties;

    public UploadValidator(UploadProperties uploadProperties) {
        this.uploadProperties = uploadProperties;
    }

    /**
     * 执行前三重校验，返回归一化后的结果。
     *
     * @param originalFilename 客户端提供的原始文件名，可能是全路径、可能为 null
     * @param size             实际落盘的字节数（不是 Content-Length）
     * @param head             文件前 512 字节
     * @throws BusinessException VALIDATION_ERROR(400) 文件名为空/非法/文件为空；
     *                           PAYLOAD_TOO_LARGE(413) 超过体积上限；
     *                           UNSUPPORTED_MEDIA_TYPE(415) 扩展名不在白名单，或内容与扩展名不符
     */
    public ValidatedUpload validate(String originalFilename, long size, byte[] head) {
        // ① 文件名：先归一化，后面所有判断都用归一化后的值
        String filename = sanitizeFilename(originalFilename);

        // ② 体积：0 字节在业务上一定是错的（空 PDF 解析出来没有任何文本）
        if (size <= 0) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "uploaded file is empty: name=" + filename);
        }
        long maxBytes = uploadProperties.getMaxFileSize().toBytes();
        if (size > maxBytes) {
            // 注意这里不把具体大小写进对外 message（走的是 ErrorCode 的固定文案），
            // 只进日志：上限是部署配置，对外暴露得太细没有意义。
            log.warn("upload rejected by size: name={}, size={}, max={}", filename, size, maxBytes);
            throw new BusinessException(
                    ErrorCode.PAYLOAD_TOO_LARGE,
                    "file too large: name=" + filename + ", size=" + size + ", max=" + maxBytes);
        }

        // ③ 扩展名：白名单之外的直接拒，不做"猜测它到底是什么"的尝试
        DocumentType type = DocumentType.fromExtension(DocumentType.extensionOf(filename));
        if (type == null) {
            throw new BusinessException(
                    ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "unsupported extension: name=" + filename
                            + ", allowed=" + allowedExtensions());
        }

        // ④ 真实内容：这一步才是"防伪造"的核心
        verifyContentMatchesType(type, filename, head);

        return new ValidatedUpload(filename, type, size);
    }

    /**
     * 内容与声明类型的一致性校验。
     *
     * 两类策略，方向相反：
     *   二进制（PDF）：必须有正确的魔数 —— 白名单式，"不匹配就拒"；
     *   文本（MD/TXT）：不能有二进制特征 —— 黑名单式，"命中就拒"。
     *
     * 为什么文本不能反向要求"必须像文本"：中文 txt 常见 GBK 编码，
     * 一旦要求 UTF-8 合法就会大面积误伤；而黑名单已经能挡住
     * "docx/exe 改名成 txt"这类真正的攻击。
     */
    private void verifyContentMatchesType(DocumentType type, String filename, byte[] head) {
        if (type == DocumentType.PDF) {
            if (!FileTypeSniffer.isPdf(head)) {
                String actual = FileTypeSniffer.detectBinarySignature(head);
                log.warn("pdf magic mismatch: name={}, detected={}", filename,
                        actual == null ? "unknown" : actual);
                throw new BusinessException(
                        ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                        "file content is not a pdf: name=" + filename
                                + ", detected=" + (actual == null ? "unknown" : actual));
            }
            return;
        }

        // 文本类：先看是不是已知的二进制格式（docx、图片、压缩包……）
        String binarySignature = FileTypeSniffer.detectBinarySignature(head);
        if (binarySignature != null) {
            log.warn("text file disguised as binary: name={}, detected={}",
                    filename, binarySignature);
            throw new BusinessException(
                    ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "file content is binary, not text: name=" + filename
                            + ", detected=" + binarySignature);
        }
        // 再兜一层：未登记的二进制格式（比如某些自定义容器）不一定命中签名表，但一定含 NUL
        if (FileTypeSniffer.containsNulByte(head)) {
            log.warn("text file contains NUL byte: name={}", filename);
            throw new BusinessException(
                    ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "file content is binary (contains NUL byte): name=" + filename);
        }
    }

    /**
     * 文件名归一化。
     *
     * 三件事：
     *   1) 只取最后一段：浏览器（尤其是旧版 IE）会传 `C:\Users\x\需求.pdf`，
     *      直接入库会让"同一知识库内名称唯一"的判断失效（同文件不同路径算两个名字）。
     *   2) 去掉控制字符：换行、制表符这类字符进日志会造成日志注入
     *      （一条日志被拆成两行，伪造出另一条看似合法的日志）。
     *   3) 长度截断到 255，与列定义对齐。
     *
     * 这里不做字符白名单（比如只允许中英文数字）：
     *   文件名是给人看的展示字段，禁掉括号、空格、`-` 会让用户很难受；
     *   而它从来不会被拼进 SQL（参数化）或文件路径（对象 key 是随机生成的），
     *   所以没有必要收紧到白名单。
     */
    static String sanitizeFilename(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "uploaded file has no filename");
        }

        String name = originalFilename;
        // Windows 与 Unix 的分隔符都要处理：客户端可能来自任意平台
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }

        StringBuilder cleaned = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            // 0x00-0x1F 控制字符 + 0x7F DEL；保留正常空白（文件名里的空格是合法的）
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            cleaned.append(c);
        }
        name = cleaned.toString().trim();

        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "uploaded file has an invalid filename");
        }
        if (name.length() > MAX_FILENAME_LENGTH) {
            // 保留扩展名：直接从尾部截断会把 ".pdf" 切掉，导致类型判断失效
            String extension = DocumentType.extensionOf(name);
            int keep = MAX_FILENAME_LENGTH - (extension == null ? 0 : extension.length() + 1);
            name = name.substring(0, keep) + (extension == null ? "" : "." + extension);
        }
        return name;
    }

    private static String allowedExtensions() {
        StringBuilder sb = new StringBuilder();
        for (DocumentType type : DocumentType.values()) {
            if (!sb.isEmpty()) {
                sb.append('/');
            }
            sb.append(type.extension());
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }
}
