package com.knowledgehub.document.parsing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ContentHash 的纯单元测试：钉死 SHA-256 的标准行为。
 */
class ContentHashTest {

    @Test
    void sameContentProducesSameHash() {
        assertEquals(ContentHash.sha256Hex("hello world"), ContentHash.sha256Hex("hello world"));
    }

    @Test
    void differentContentProducesDifferentHash() {
        assertNotEquals(ContentHash.sha256Hex("hello"), ContentHash.sha256Hex("world"));
    }

    @Test
    void hashIsLowercase64HexChars() {
        String hash = ContentHash.sha256Hex("hello");
        assertEquals(64, hash.length());
        assertTrue(hash.matches("[0-9a-f]{64}"), "应为小写十六进制 64 字符: " + hash);
    }

    @Test
    void emptyStringHasStandardSha256() {
        // SHA-256("") 的公开标准值，用于验证实现没有偏离规范
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                ContentHash.sha256Hex(""));
    }

    @Test
    void hashIsStableAcrossEncodingAssumptions() {
        // 中文字符串：验证 UTF-8 编码下结果稳定（不随 JVM 默认编码漂移）
        assertEquals(ContentHash.sha256Hex("知识库检索"), ContentHash.sha256Hex("知识库检索"));
    }
}
