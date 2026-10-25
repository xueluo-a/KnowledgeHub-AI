package com.knowledgehub.document.storage;

import com.knowledgehub.document.enums.DocumentType;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对象 key 生成的单元测试。
 *
 * 这几条断言看起来琐碎，但每一条都对应一个真实事故：
 * key 里带原始文件名 → 同名覆盖；key 可预测 → 越权枚举；key 带 `..` → 路径穿越。
 */
class ObjectKeyGeneratorTest {

    private final ObjectKeyGenerator generator = new ObjectKeyGenerator();

    @Test
    void shouldBuildKeyWithKbPrefixAndExtension() {
        String key = generator.generate(42L, DocumentType.PDF);
        assertTrue(key.startsWith("kb/42/"), "必须带知识库前缀，删除知识库时靠它批量清理: " + key);
        assertTrue(key.endsWith(".pdf"), "扩展名要保留，方便运维直接看出文件类型: " + key);
    }

    @Test
    void shouldNotContainOriginalFilename() {
        // 生成器根本不接收文件名，这条断言守的是"将来有人为了可读性把文件名拼进 key"
        String key = generator.generate(7L, DocumentType.MD);
        assertFalse(key.contains(" "), "key 里不应出现空格: " + key);
        assertFalse(key.contains(".."), "key 里绝不能出现 ..: " + key);
        // kb/{kbId}/{file} 一共三段，不能多出"把原始文件名也塞进来"的层级
        assertEquals(3, key.split("/").length, "层级固定为 kb/{id}/file: " + key);
    }

    @Test
    void shouldGenerateUniqueKeysEvenForSameKbAndType() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            keys.add(generator.generate(1L, DocumentType.TXT));
        }
        // 1000 次生成必须 1000 个不同 key：随机性不足会让后上传的文件覆盖前一个
        assertEquals(1000, keys.size());
    }

    @Test
    void shouldUseCorrectExtensionPerType() {
        assertEquals("pdf", extensionOf(generator.generate(1L, DocumentType.PDF)));
        assertEquals("md", extensionOf(generator.generate(1L, DocumentType.MD)));
        assertEquals("txt", extensionOf(generator.generate(1L, DocumentType.TXT)));
    }

    @Test
    void shouldDifferAcrossKbs() {
        String a = generator.generate(1L, DocumentType.PDF);
        String b = generator.generate(2L, DocumentType.PDF);
        assertNotEquals(a.substring("kb/".length(), a.indexOf('/', 3)),
                b.substring("kb/".length(), b.indexOf('/', 3)));
    }

    private static String extensionOf(String key) {
        return DocumentType.extensionOf(key);
    }
}
