package com.knowledgehub.document.parsing;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TextChunker 的纯单元测试。
 *
 * 不连数据库、不连对象存储，只验证"文本 → chunk"的切分规则本身，
 * 这样切分逻辑的边界可以被穷举式钉死，而不必每个场景都走一遍完整链路。
 */
class TextChunkerTest {

    /** 构造自定义参数的切分器，测试用小值更容易制造"合并 / 超长"场景。 */
    private TextChunker chunker(int target, int max) {
        ChunkingProperties props = new ChunkingProperties();
        props.setTargetChars(target);
        props.setMaxChars(max);
        return new TextChunker(props);
    }

    @Test
    void shortTextIsSingleChunk() {
        TextChunker chunker = chunker(800, 1200);
        ExtractedText extracted = new ExtractedText(
                List.of(new ExtractedPage(1, "第一段内容。")), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        assertEquals(1, chunks.size());
        assertEquals("第一段内容。", chunks.get(0).content());
    }

    @Test
    void shortParagraphsMergeIntoSingleChunk() {
        TextChunker chunker = chunker(100, 200);
        String text = "段落一。\n\n段落二。\n\n段落三。";
        ExtractedText extracted = new ExtractedText(List.of(new ExtractedPage(1, text)), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        // 三个短段落总量远小于 max，应合并成一个 chunk
        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).content().contains("段落一"));
        assertTrue(chunks.get(0).content().contains("段落三"));
    }

    @Test
    void headingIsStrongBoundary() {
        TextChunker chunker = chunker(100, 200);
        String text = "# 标题一\n\n标题一下的内容。\n\n# 标题二\n\n标题二下的内容。";
        ExtractedText extracted = new ExtractedText(List.of(new ExtractedPage(1, text)), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        // 两个标题把文本分成两段，至少两个 chunk
        assertTrue(chunks.size() >= 2, "标题是强边界，应至少切出两个 chunk");
        // 第一个 chunk 以第一个标题开头（标题与后续段落合并，不孤立）
        assertTrue(chunks.get(0).content().startsWith("# 标题一"));
        assertTrue(chunks.get(0).content().contains("标题一下的内容"));
    }

    @Test
    void longBlockIsHardSplit() {
        TextChunker chunker = chunker(10, 50);
        // 100 个无标点、无空行的连续字符：远超 max，只能按长度硬切
        String longText = "a".repeat(100);
        ExtractedText extracted = new ExtractedText(List.of(new ExtractedPage(1, longText)), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        assertTrue(chunks.size() >= 2, "超长块应被硬切成多个 chunk");
    }

    @Test
    void longBlockSplitsAtSentenceBoundary() {
        TextChunker chunker = chunker(20, 50);
        // 10 个以句号结尾的句子，共 90 字符，超 max，触发硬切
        String text = "这是一个很长的句子。".repeat(10);
        ExtractedText extracted = new ExtractedText(List.of(new ExtractedPage(1, text)), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        assertTrue(chunks.size() >= 2);
        // 除最后一个 chunk 外，都应在句末标点处收尾（不把句子拦腰截断）
        for (int i = 0; i < chunks.size() - 1; i++) {
            assertTrue(chunks.get(i).content().endsWith("。"),
                    "chunk 应在句子边界切分: " + chunks.get(i).content());
        }
    }

    @Test
    void pdfChunkRecordsPageNumbers() {
        TextChunker chunker = chunker(100, 200);
        ExtractedText extracted = new ExtractedText(
                List.of(new ExtractedPage(1, "第一页内容。"),
                        new ExtractedPage(2, "第二页内容。")),
                true);

        List<TextChunk> chunks = chunker.chunk(extracted);

        assertEquals(1, chunks.size());
        // 跨页合并时，pageStart 取首块所在页，pageEnd 取末块所在页
        assertEquals(1, chunks.get(0).pageStart());
        assertEquals(2, chunks.get(0).pageEnd());
        assertNotNull(chunks.get(0).pageStart());
    }

    @Test
    void plainTextChunkHasNullPage() {
        TextChunker chunker = chunker(100, 200);
        ExtractedText extracted = new ExtractedText(
                List.of(new ExtractedPage(1, "纯文本内容。")), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        // MD/TXT 无页码语义，page 信息应清成 null（落库时 page_start/page_end 为 NULL）
        assertNull(chunks.get(0).pageStart());
        assertNull(chunks.get(0).pageEnd());
    }

    @Test
    void emptyTextYieldsNoChunk() {
        TextChunker chunker = chunker(100, 200);
        ExtractedText extracted = new ExtractedText(List.of(new ExtractedPage(1, "   \n\n  ")), false);

        List<TextChunk> chunks = chunker.chunk(extracted);

        assertTrue(chunks.isEmpty());
    }
}
