package com.knowledgehub.document.parsing;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 文本切分器：把抽取出的文本切成适合 RAG 检索的 chunk。
 *
 * 为什么分成"结构切分 + 长度合并"两个阶段，而不是一步到位：
 *   切分的目标是"每个 chunk 语义完整 + 大小可控"。语义完整靠结构边界
 *   （标题、段落、页），大小可控靠长度上限。两者是正交的约束，
 *   拆成两阶段后各自独立、各自可测：结构切分可以断言"标题被识别"，
 *   长度合并可以断言"超长段被硬切、短段被合并"。
 *
 * 切分优先级（从强到弱）：
 *   ① 标题（Markdown 的 # 开头）——强边界，标题前必定切一刀，标题与后续段落合并；
 *   ② 段落（空行分隔）——默认的合并单位；
 *   ③ 页界——不作为强边界（跨页段落不该被拦腰截断），只用于给 chunk 标注页码；
 *   ④ 长度上限——超长单段按句子边界硬切，兜住所有极端情况。
 *
 * 为什么标题是"标题 + 后续段落"而不是"标题独立成 chunk"：
 *   一个孤零零的标题 chunk（比如"三、部署步骤"）在检索时几乎无意义，
 *   召回了也不知道它下面讲什么。标题天然该和它统领的第一段内容绑定，
 *   所以标题只触发"在此处切一刀"，本身并入下一个 chunk。
 */
@Component
public class TextChunker {

    /** 空行分隔段落：跨平台换行 + 可选的空白行。 */
    private static final Pattern BLANK_LINE = Pattern.compile("\\r?\\n\\s*\\r?\\n");

    private final ChunkingProperties properties;

    public TextChunker(ChunkingProperties properties) {
        this.properties = properties;
    }

    /**
     * 切分入口。
     *
     * @param extracted 抽取结果（含页码信息）
     * @return 切分后的 chunk 列表，顺序与原文一致
     */
    public List<TextChunk> chunk(ExtractedText extracted) {
        List<Block> blocks = splitBlocks(extracted);
        List<TextChunk> chunks = merge(blocks);

        if (!extracted.paged()) {
            // 无页码语义（MD/TXT）：清掉占位的页码，让 page_start/page_end 落 NULL
            return chunks.stream()
                    .map(c -> new TextChunk(c.content(), null, null))
                    .toList();
        }
        return chunks;
    }

    /**
     * 阶段一：按页 + 空行切成"块"，每个块记录所在页、是否为标题。
     */
    private List<Block> splitBlocks(ExtractedText extracted) {
        List<Block> blocks = new ArrayList<>();
        for (ExtractedPage page : extracted.pages()) {
            // 统一换行符，避免 Windows/Unix 混用导致空行切分漏判
            String normalized = page.text().replace("\r\n", "\n").replace('\r', '\n');
            for (String segment : BLANK_LINE.split(normalized)) {
                String text = segment.trim();
                if (text.isEmpty()) {
                    continue;
                }
                blocks.add(new Block(text, page.pageNumber(), isHeading(text)));
            }
        }
        return blocks;
    }

    /**
     * 是否为 Markdown 标题。只有 MD 有 # 语法；PDF 抽取出的文本没有标题标记，
     * 它的"标题"需要版式信息（字号）才能识别，超出纯文本抽取的能力范围，
     * 所以 PDF 退化为"按段落 + 长度"切分，这点在文档第 5 节说明。
     */
    private boolean isHeading(String text) {
        return text.startsWith("#");
    }

    /**
     * 阶段二：合并块成 chunk。标题是强边界，超长块硬切。
     */
    private List<TextChunk> merge(List<Block> blocks) {
        List<TextChunk> chunks = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        int pageStart = 0;
        int pageEnd = 0;
        boolean hasBuffered = false;

        for (Block block : blocks) {
            // 标题：先把当前 buffer 收口，标题并入下一个 chunk
            if (block.heading() && hasBuffered) {
                appendChunk(chunks, buffer, pageStart, pageEnd);
                hasBuffered = false;
            }

            // 超长单块（超过硬上限）：flush 后按句子边界硬切
            if (block.text().length() >= properties.getMaxChars()) {
                if (hasBuffered) {
                    appendChunk(chunks, buffer, pageStart, pageEnd);
                    hasBuffered = false;
                }
                chunks.addAll(splitLongBlock(block.text(), block.pageNumber()));
                continue;
            }

            if (!hasBuffered) {
                // 新 buffer 的开头
                buffer.append(block.text());
                pageStart = block.pageNumber();
                pageEnd = block.pageNumber();
                hasBuffered = true;
            } else if (buffer.length() + 2 + block.text().length() <= properties.getMaxChars()) {
                // 还能合并：块之间用空行还原段落分隔
                buffer.append("\n\n").append(block.text());
                pageEnd = block.pageNumber();
            } else {
                // 合并会超上限：收口当前，这个块成为下一个 chunk 的开头
                appendChunk(chunks, buffer, pageStart, pageEnd);
                buffer.append(block.text());
                pageStart = block.pageNumber();
                pageEnd = block.pageNumber();
                hasBuffered = true;
            }
        }

        appendChunk(chunks, buffer, pageStart, pageEnd);
        return chunks;
    }

    /**
     * 把当前 buffer 的内容作为一个 chunk 收口（为空则跳过）。
     */
    private void appendChunk(List<TextChunk> chunks, StringBuilder buffer, int pageStart, int pageEnd) {
        String content = buffer.toString().trim();
        if (!content.isEmpty()) {
            chunks.add(new TextChunk(content, pageStart, pageEnd));
        }
        buffer.setLength(0);
    }

    /**
     * 硬切超长块：尽量在句子边界（句末标点或换行）切，避免把词拦腰截断。
     *
     * 为什么"尽量"而不是"必须"在句子边界切：
     *   极端情况（一整个超长段落没有标点）不存在句子边界，如果强制找边界，
     *   就会切不出任何 chunk。策略是"在 targetChars 附近往前找最近的边界，
     *   找不到或太靠前就硬切在 targetChars"，保证任何输入都能切完。
     */
    private List<TextChunk> splitLongBlock(String text, int pageNumber) {
        List<TextChunk> chunks = new ArrayList<>();
        int target = properties.getTargetChars();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + target, text.length());
            if (end < text.length()) {
                int boundary = findLastSentenceBoundary(text, start, end);
                // 边界要落在后半段才采纳：太靠前的"边界"等于几乎没切，会造成超小 chunk
                if (boundary > start + target / 2) {
                    end = boundary + 1;
                }
            }
            chunks.add(new TextChunk(text.substring(start, end).trim(), pageNumber, pageNumber));
            start = end;
        }
        return chunks;
    }

    /**
     * 在 [start, end) 内找最后一个句子边界字符的位置，找不到返回 -1。
     */
    private int findLastSentenceBoundary(String text, int start, int end) {
        for (int i = end - 1; i > start; i--) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '!'
                    || c == '?' || c == '；' || c == ';' || c == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 切分中间态：一个结构块（段落/标题）。
     *
     * @param heading true 表示这是 Markdown 标题，作为强边界
     */
    private record Block(String text, int pageNumber, boolean heading) {
    }
}
