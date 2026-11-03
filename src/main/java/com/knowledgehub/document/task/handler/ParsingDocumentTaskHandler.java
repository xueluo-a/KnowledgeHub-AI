package com.knowledgehub.document.task.handler;

import com.knowledgehub.document.chunk.service.ChunkService;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.enums.DocumentType;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.parsing.DocumentParseException;
import com.knowledgehub.document.parsing.DocumentTextExtractor;
import com.knowledgehub.document.parsing.ExtractedPage;
import com.knowledgehub.document.parsing.ExtractedText;
import com.knowledgehub.document.parsing.TextChunk;
import com.knowledgehub.document.parsing.TextChunker;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.storage.ObjectStorage;
import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.enums.TaskType;
import com.knowledgehub.retrieval.index.ChunkIndexService;
import com.knowledgehub.retrieval.index.IndexResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 解析与切分的处理器：第 6 周替换了第 5 周的 NoopDocumentTaskHandler，第 7 周在其上追加索引步骤。
 *
 * 处理链路：读文档 → 取原件 → 按类型抽取文本 → 空文本检测 → 切分 → 落 chunk
 *          → 写检索索引（第 7 周新增）→ 推进状态到 READY。
 *
 * 类名为什么还叫 Parsing（明明现在也做索引）：
 *   改名会波及第 6 周的文档、测试类名和已有的调试脚本，收益只是"名字更准"。
 *   职责本身没有混淆——解析的具体实现分散在 parsing 包的抽取器与切分器里，
 *   索引的具体实现分散在 retrieval 包的 ChunkIndexService 里，
 *   本类只做编排。真要改名，等第 8 周 reindex 让编排逻辑再长一截时一起改，
 *   那时改名才是有收益的重构，现在只是制造 diff 噪声。
 *
 * 为什么不把这些步骤直接写在 DocumentTaskProcessor 里：
 *   处理器是"具体做什么"的扩展点（第 5 周占位、第 6 周解析、第 7 周追加索引），
 *   调度框架（领取、幂等、重试、死信）是稳定的。把解析细节隔离在 handler 里，
 *   第 7 周加索引步骤时只改 handler，调度框架一行不用动。
 *
 * 为什么 handler 内部抛异常而不是自己吞掉重试：
 *   重试、退避、死信是调度框架的职责，handler 一旦自己 try-catch 重试，
 *   就等于在业务层复制了一份调度逻辑，两处退避参数迟早漂移。
 *   handler 只管"抛清楚为什么失败"，剩下的交给 DocumentTaskProcessor。
 */
@Component
public class ParsingDocumentTaskHandler implements DocumentTaskHandler {

    private static final Logger log = LoggerFactory.getLogger(ParsingDocumentTaskHandler.class);

    private final DocumentMapper documentMapper;

    private final ObjectStorage objectStorage;

    private final List<DocumentTextExtractor> extractors;

    private final TextChunker textChunker;

    private final ChunkService chunkService;

    private final ChunkIndexService chunkIndexService;

    private final DocumentStateService documentStateService;

    public ParsingDocumentTaskHandler(
            DocumentMapper documentMapper,
            ObjectStorage objectStorage,
            List<DocumentTextExtractor> extractors,
            TextChunker textChunker,
            ChunkService chunkService,
            ChunkIndexService chunkIndexService,
            DocumentStateService documentStateService) {
        this.documentMapper = documentMapper;
        this.objectStorage = objectStorage;
        this.extractors = extractors;
        this.textChunker = textChunker;
        this.chunkService = chunkService;
        this.chunkIndexService = chunkIndexService;
        this.documentStateService = documentStateService;
    }

    @Override
    public boolean supports(TaskType type) {
        return type == TaskType.PARSE;
    }

    @Override
    public void handle(DocumentTaskContext context) {
        long start = System.currentTimeMillis();
        Long documentId = context.documentId();

        Document document = documentMapper.selectById(documentId);
        if (document == null) {
            // selectById 带 @TableLogic，软删除的文档查不到。走到这里说明文档在
            // 领取后被并发删除，属正常竞争，任务应放弃（重试也救不回）。
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED, "document not found: docId=" + documentId);
        }

        String fileKey = document.getFileKey();
        if (fileKey == null || fileKey.isBlank()) {
            // 第 3 周只建元数据的文档没有文件，本不该入队；走到这里说明数据被绕过应用层改坏
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED, "document has no file key: docId=" + documentId);
        }

        DocumentType type = DocumentType.fromExtension(document.getDocType());
        if (type == null) {
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED,
                    "unsupported document type: docId=" + documentId + ", type=" + document.getDocType());
        }

        DocumentTextExtractor extractor = extractors.stream()
                .filter(e -> e.supports(type))
                .findFirst()
                .orElseThrow(() -> new DocumentParseException(
                        DocumentParseException.PARSE_FAILED, "no extractor for type: " + type));

        ExtractedText extracted = extract(objectStorage, extractor, fileKey);

        // 空文本检测：扫描件 PDF（只有图片、无文本层）抽取结果为空，这是"永久失败"——
        // 重试多少次都不会出文本。明确抛 EMPTY_TEXT 让任务快速失败，而不是反复重试。
        String allText = extracted.pages().stream()
                .map(ExtractedPage::text)
                .collect(Collectors.joining());
        if (allText.isBlank()) {
            throw new DocumentParseException(
                    DocumentParseException.EMPTY_TEXT,
                    "no extractable text (PDF may be a scanned image without a text layer): docId="
                            + documentId);
        }

        List<TextChunk> chunks = textChunker.chunk(extracted);
        chunkService.replaceChunks(documentId, document.getKbId(), chunks);

        // 第 7 周：写检索索引（ES）。这一步刻意留在 PROCESSING 状态内完成，
        // 而不是像第 6 周文档预告的那样"先推进 INDEXING 再写 ES、写完再 READY"。
        //
        // 为什么改了（这是实现阶段的修正，不是推翻状态机设计）：
        //   状态链 UPLOADED→QUEUED→PROCESSING→INDEXING→READY 没有变，但"谁在哪个状态里做什么"变了。
        //   如果在 transition(INDEXING) 之后写 ES 失败，文档会停在 INDEXING；
        //   而 DocumentTaskProcessor 重试时会执行 transitionIfNotAlready(PROCESSING)，
        //   INDEXING→PROCESSING 是非法迁移（状态机不允许回退），任务会被直接放弃，
        //   于是"ES 抖动一次 → 文档永久卡在 INDEXING → 用户永远等不到 READY"。
        //   把索引放进 PROCESSING，失败时文档仍停在 PROCESSING，重试路径完好无损，
        //   重试会重新走一遍"解析 → 落 chunk → 索引"（全量重做，天然幂等）。
        //   INDEXING 仍然是状态链上真实存在的一环，只是本周是同步写入，它转瞬即逝。
        //
        // 第 8 周：写入带版本号，因此可能拿到"本次任务已过期"的结果（DOC-010）。
        // 此时必须**原样返回、不碰文档状态**：更新的那条任务正在处理同一篇文档，
        // 状态归它管。若这里继续 transition(INDEXING)/transition(READY)，
        // 会把文档提前标成 READY（用户以为能查了，但索引里还是旧内容），
        // 甚至与正在跑的新任务争抢状态迁移，让它撞上非法迁移而白白重试一次。
        IndexResult indexResult = chunkIndexService.indexDocument(
                documentId, context.docVersion());
        if (indexResult.discarded()) {
            log.warn("stale index write discarded, document left to newer task: docId={}, taskVersion={}",
                    documentId, context.docVersion());
            return;
        }

        documentStateService.transition(documentId, DocumentStatus.INDEXING);
        documentStateService.transition(documentId, DocumentStatus.READY);

        log.info("document parsed and indexed: docId={}, type={}, version={}, chunks={}, indexed={}, elapsedMs={}",
                documentId, type, context.docVersion(), chunks.size(), indexResult.chunkCount(),
                System.currentTimeMillis() - start);
    }

    /**
     * 从对象存储读原件并抽取文本，流在抽取后立即关闭。
     */
    private ExtractedText extract(ObjectStorage storage, DocumentTextExtractor extractor, String fileKey) {
        try (InputStream in = storage.get(fileKey)) {
            return extractor.extract(in);
        } catch (IOException e) {
            // 关闭流的 IOException 或读取失败都归为解析失败，不吞掉
            throw new DocumentParseException(
                    DocumentParseException.PARSE_FAILED, "failed to read object: key=" + fileKey, e);
        }
    }
}
