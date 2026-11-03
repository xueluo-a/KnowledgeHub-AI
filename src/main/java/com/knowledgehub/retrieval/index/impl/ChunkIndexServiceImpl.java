package com.knowledgehub.retrieval.index.impl;

import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.chunk.service.ChunkService;
import com.knowledgehub.document.dto.DocumentView;
import com.knowledgehub.document.service.DocumentService;
import com.knowledgehub.retrieval.embedding.EmbeddingProvider;
import com.knowledgehub.retrieval.index.ChunkIndexService;
import com.knowledgehub.retrieval.index.ChunkIndexStore;
import com.knowledgehub.retrieval.index.IndexResult;
import com.knowledgehub.retrieval.index.IndexedChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 索引编排：判过期 → 读 chunk → 算向量 → 清旧版本 → 写新版本。
 *
 * 为什么"判过期"放在最前面，甚至在读 chunk 之前：
 *   向量化是按 token 计费的外部调用。一个 200 chunk 的文档白算一遍要几十秒、
 *   几百次 embedding 调用。而这个任务的全部产出会被丢弃——所以要在花任何钱之前判断。
 *   代价是先多一次 ES 聚合查询（毫秒级），收益是省掉整个过期的处理成本。
 *
 * 为什么要先算完向量再删旧索引，而不是"先删再算"：
 *   算向量要调外部 API，可能超时、可能 429。如果先删了旧索引再算向量，
 *   一旦向量化失败，索引就处于"空的"状态——原本能查到的内容突然查不到了，
 *   而文档状态还是 READY（因为失败发生在索引步骤之后的任务重试里）。
 *   先把向量算好放内存，再"清旧 + 写新"这最后一步，失败窗口被压到最小。
 *   代价是内存占用：1000 个 chunk × 1536 维 × 4 字节 ≈ 6MB，可以接受。
 *
 * 为什么本类没有 @Transactional：
 *   见接口注释。再补充一点：本方法会被 MQ 消费者在后台任务里调用，
 *   整个方法的耗时主要是 embedding API 的往返。包上事务会让一个数据库连接
 *   在整个网络等待期间被占住（Hikari 默认池 10 个连接，几个并发的慢 API 调用
 *   就能把池占满，导致前端接口全部超时）。这是第 4 周就定下的准则。
 */
@Service
public class ChunkIndexServiceImpl implements ChunkIndexService {

    private static final Logger log = LoggerFactory.getLogger(ChunkIndexServiceImpl.class);

    private final DocumentService documentService;

    private final ChunkService chunkService;

    private final EmbeddingProvider embeddingProvider;

    private final ChunkIndexStore chunkIndexStore;

    public ChunkIndexServiceImpl(
            DocumentService documentService,
            ChunkService chunkService,
            EmbeddingProvider embeddingProvider,
            ChunkIndexStore chunkIndexStore) {
        this.documentService = documentService;
        this.chunkService = chunkService;
        this.embeddingProvider = embeddingProvider;
        this.chunkIndexStore = chunkIndexStore;
    }

    @Override
    public IndexResult indexDocument(Long documentId, int documentVersion) {
        long start = System.currentTimeMillis();

        // getForIndexing 不做权限校验：这是后台任务，没有"当前用户"。
        // 权限在写入侧没有意义（能写索引的只有本系统自己的处理链路），
        // 只有检索侧才需要按 kbIds 过滤。
        DocumentView document = documentService.getForIndexing(documentId);

        int indexedVersion = chunkIndexStore.maxIndexedVersion(documentId);
        if (documentVersion < indexedVersion) {
            // DOC-010：旧版本任务晚于新版本完成，直接丢弃整个写入。
            // 这是"丢弃"而不是"覆盖"，也不是"报错"：
            //   - 报错会让任务重试，重试还是过期，最后进死信，制造无意义告警；
            //   - 覆盖会让索引内容倒退到旧版本，用户搜到的是已经修掉的错误内容。
            log.warn("stale index write discarded: documentId={}, taskVersion={}, indexedVersion={}",
                    documentId, documentVersion, indexedVersion);
            return IndexResult.stale();
        }

        List<DocumentChunk> chunks = chunkService.listByDocumentId(documentId);
        if (chunks.isEmpty()) {
            // 文档没有任何 chunk（空文档，或切分后只产出空白被过滤掉了）。
            // 此时仍要清一次旧索引：重解析可能把"有内容"变成"没内容"，
            // 不清就会留下指向已删 chunk 的僵尸索引记录。
            // 这里用"全删"而不是"删旧版本"：新版本内容为空，索引里不该留下任何属于它的东西。
            chunkIndexStore.deleteByDocumentId(documentId);
            log.info("no chunks to index, cleared index: documentId={}, version={}",
                    documentId, documentVersion);
            return IndexResult.indexed(0);
        }

        List<String> texts = new ArrayList<>(chunks.size());
        for (DocumentChunk chunk : chunks) {
            texts.add(chunk.getContent());
        }
        List<float[]> vectors = embeddingProvider.embedAll(texts);

        List<IndexedChunk> indexed = new ArrayList<>(chunks.size());
        for (DocumentChunk chunk : chunks) {
            indexed.add(new IndexedChunk(
                    chunk.getId(),
                    documentId,
                    document.kbId(),
                    documentVersion,
                    document.name(),
                    chunk.getChunkIndex(),
                    chunk.getContent(),
                    chunk.getPageStart(),
                    chunk.getPageEnd(),
                    chunk.getContentHash(),
                    chunk.getChunkingVersion(),
                    embeddingProvider.modelId()));
        }

        // 只清比自己旧的：并发场景下更新的版本可能已经写好了，全删会把它们一起删掉。
        chunkIndexStore.deleteByDocumentIdOlderThan(documentId, documentVersion);
        chunkIndexStore.saveAll(indexed, vectors);

        log.info("document indexed: documentId={}, version={}, chunks={}, embeddingModel={}, elapsedMs={}",
                documentId, documentVersion, indexed.size(), embeddingProvider.modelId(),
                System.currentTimeMillis() - start);
        return IndexResult.indexed(indexed.size());
    }

    @Override
    public void deleteByDocument(Long documentId) {
        chunkIndexStore.deleteByDocumentId(documentId);
    }
}
