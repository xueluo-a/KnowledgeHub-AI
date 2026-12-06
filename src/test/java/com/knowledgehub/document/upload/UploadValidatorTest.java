package com.knowledgehub.document.upload;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.enums.DocumentType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四重校验中前三重的单元测试（第四重"数量"要查库，在 Service 层测）。
 *
 * 重点不是"能不能通过"，而是"该拒的必须拒、并且用正确的错误码拒"：
 * 错误码选错会让前端无法区分"换个文件"和"改个参数"。
 */
class UploadValidatorTest {

    private UploadValidator validator;

    private UploadProperties properties;

    @BeforeEach
    void setUp() {
        properties = new UploadProperties();
        // 把上限压到 1KB，测试里就不用造 20MB 的数组了
        properties.setMaxFileSize(DataSize.ofBytes(1024));
        properties.setMaxDocumentsPerKb(3);
        validator = new UploadValidator(properties);
    }

    @Test
    void shouldAcceptValidPdf() {
        byte[] head = "%PDF-1.7\n...".getBytes(StandardCharsets.US_ASCII);

        ValidatedUpload result = validator.validate("需求说明.pdf", 512, head);

        assertEquals("需求说明.pdf", result.filename());
        assertEquals(DocumentType.PDF, result.type());
        assertEquals(512, result.size());
    }

    @Test
    void shouldAcceptMarkdownAndPlainText() {
        byte[] head = "# 标题\n正文".getBytes(StandardCharsets.UTF_8);
        assertEquals(DocumentType.MD, validator.validate("a.md", 20, head).type());
        assertEquals(DocumentType.TXT, validator.validate("a.txt", 20, head).type());
    }

    @Test
    void shouldAcceptUppercaseExtension() {
        // 用户上传的文件十有八九是大写扩展名；归一化在 Validator 里完成，
        // 所以校验阶段就要接受，不能要求客户端先转小写
        byte[] head = "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
        assertEquals(DocumentType.PDF, validator.validate("README.PDF", 100, head).type());
    }

    @Test
    void shouldStripClientPathFromFilename() {
        // 旧版浏览器会传全路径；不剥掉会让"同库同名"判断失效
        byte[] head = "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
        assertEquals("需求.pdf",
                validator.validate("C:\\Users\\demo\\Desktop\\需求.pdf", 100, head).filename());
        assertEquals("需求.pdf",
                validator.validate("/home/demo/docs/需求.pdf", 100, head).filename());
    }

    @Test
    void shouldStripControlCharsFromFilename() {
        byte[] head = "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
        // 换行进日志会造成日志注入（一条日志被伪造成两条），必须在入口去掉
        String filename = validator.validate("a\nb\tc.pdf", 100, head).filename();
        assertEquals("abc.pdf", filename);
    }

    @Test
    void shouldTruncateLongFilenameButKeepExtension() {
        byte[] head = "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
        String longName = "a".repeat(300) + ".pdf";

        String filename = validator.validate(longName, 100, head).filename();

        assertEquals(255, filename.length(), "必须与 documents.name 的 VARCHAR(255) 对齐");
        assertTrue(filename.endsWith(".pdf"), "截断不能把扩展名切掉: " + filename);
    }

    @Test
    void shouldRejectEmptyFile() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validate("a.pdf", 0, new byte[0]));
        assertEquals(ErrorCode.VALIDATION_ERROR, e.getErrorCode());
    }

    @Test
    void shouldRejectOversizeFileWith413() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validate("a.pdf", 1025, "%PDF-1.4".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, e.getErrorCode(),
                "超限必须回 413，前端据此提示'换个小文件'而不是'参数错误'");
    }

    @Test
    void shouldRejectUnknownExtensionWith415() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validate("report.docx", 100, new byte[]{0x50, 0x4B, 0x03, 0x04}));
        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE, e.getErrorCode());
    }

    @Test
    void shouldRejectFilenameWithoutExtension() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validate("README", 100, "hello".getBytes(StandardCharsets.UTF_8)));
        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE, e.getErrorCode());
    }

    @Test
    void shouldRejectMissingFilename() {
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class,
                        () -> validator.validate(null, 100, new byte[0])).getErrorCode());
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class,
                        () -> validator.validate("   ", 100, new byte[0])).getErrorCode());
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class,
                        () -> validator.validate("..", 100, new byte[0])).getErrorCode());
    }

    @Test
    void shouldRejectFakePdfWithoutMagic() {
        // 这是四重校验真正防住的攻击：exe 改名为 pdf
        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validate("invoice.pdf", 100,
                        "MZ\u0000\u0000".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE, e.getErrorCode());
    }

    @Test
    void shouldRejectBinaryContentDisguisedAsText() {
        // docx 的魔数（zip）改成 .txt 上传
        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                assertThrows(BusinessException.class,
                        () -> validator.validate("notes.txt", 100,
                                new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00})).getErrorCode());

        // 未登记签名的自定义容器：靠 NUL 字节兜底
        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                assertThrows(BusinessException.class,
                        () -> validator.validate("notes.md", 100,
                                new byte[]{0x01, 0x00, 0x02})).getErrorCode());
    }

    @Test
    void shouldAcceptUtf8ChineseTextWithoutBom() {
        byte[] head = "中文正文，含标点。".getBytes(StandardCharsets.UTF_8);
        assertEquals(DocumentType.TXT, validator.validate("说明.txt", 30, head).type());
    }
}
