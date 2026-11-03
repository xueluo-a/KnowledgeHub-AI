package com.knowledgehub.retrieval.index;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.chunk.mapper.DocumentChunkMapper;
import com.knowledgehub.document.parsing.ContentHash;
import com.knowledgehub.retrieval.index.ChunkIndexStore;
import com.knowledgehub.support.ChunkIndexTestSupport;
import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchMode;
import com.knowledgehub.retrieval.search.SearchQuery;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 索引编排的集成测试：库里的 chunk → 索引里的文档。
 *
 * 重点验证四件事（它们都是"错了不报错"的类型）：
 *   1) 每条 chunk 都进了索引，且 kbId / documentName / chunkIndex 都带上了
 *      （漏了 kbId，权限过滤就永远匹配不上，检索恒为空）；
 *   2) 重解析后旧索引被清掉（不清就会残留指向已删 chunk 的僵尸记录）；
 *   3) 文档不存在时抛 404，而不是"静默跳过、把文档标成 READY"；
 *   4) 旧版本任务晚到时整体丢弃（DOC-010），且同版本重写（重试）仍然被接受。
 */
@SpringBootTest
@Transactional
@Import(FixedEmbeddingConfig.class)
class ChunkIndexServiceImplTest extends IntegrationTestSupport {

    @Autowired
    private ChunkIndexService chunkIndexService;

    @Autowired
    private ChunkIndexTestSupport store;

    /**
     * 直接注入存储实现来做检索断言。
     *
     * 为什么测试要能直接查索引，而不只依赖 ChunkIndexService：
     *   被测对象是"写入编排"，断言必须落在"ES 里现在到底有什么"上。
     *   通过 Service 查会绕回同一个类，出问题时无法区分"写错了"和"读错了"。
     */
    @Autowired
    private ChunkIndexStore chunkIndexStore;

    @Autowired
    private DocumentChunkMapper chunkMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetIndex() {
        store.clearIndex();
    }

    @Test
    @DisplayName("落库的每条 chunk 都写进索引，元数据完整")
    void indexesAllChunks() {
        long userId = seedUser();
        long kbId = seedKb(userId);
        long docId = seedDocument(kbId, "guide.md", "READY");
        seedChunk(kbId, docId, 0, "第一段：混合检索");
        seedChunk(kbId, docId, 1, "第二段：向量召回");

        int indexed = chunkIndexService.indexDocument(docId, 1).chunkCount();

        assertThat(indexed).isEqualTo(2);
        assertThat(store.countAll()).isEqualTo(2);

        List<SearchHit> hits = chunkIndexStore.keywordSearch(
                new SearchQuery(userId, List.of(kbId), "混合检索", SearchMode.KEYWORD, 10));
        assertThat(hits).hasSize(1);
        SearchHit hit = hits.get(0);
        assertThat(hit.documentId()).isEqualTo(docId);
        assertThat(hit.kbId()).isEqualTo(kbId);
        assertThat(hit.documentName()).isEqualTo("guide.md");
        assertThat(hit.chunkIndex()).isZero();
    }

    @Test
    @DisplayName("重解析后旧 chunk 的索引被清掉，只剩新的")
    void reindexReplacesOldEntries() {
        long userId = seedUser();
        long kbId = seedKb(userId);
        long docId = seedDocument(kbId, "guide.md", "READY");
        seedChunk(kbId, docId, 0, "旧内容：已经过时的说法");
        chunkIndexService.indexDocument(docId, 1);
        assertThat(store.countAll()).isEqualTo(1);

        // 模拟重解析：软删旧 chunk、插入新 chunk。
        // 注意必须走 mapper 而不是 jdbcTemplate —— 见 seedChunk 的注释（MyBatis 一级缓存）。
        chunkMapper.softDeleteByDocumentId(docId, LocalDateTime.now(ZoneOffset.UTC));
        seedChunk(kbId, docId, 0, "新内容：更新后的说法");
        chunkIndexService.indexDocument(docId, 1);

        assertThat(store.countAll()).isEqualTo(1);

        List<SearchHit> stale = chunkIndexStore.keywordSearch(
                new SearchQuery(userId, List.of(kbId), "过时", SearchMode.KEYWORD, 10));
        assertThat(stale).as("旧 chunk 的索引必须被清掉").isEmpty();

        List<SearchHit> fresh = chunkIndexStore.keywordSearch(
                new SearchQuery(userId, List.of(kbId), "更新", SearchMode.KEYWORD, 10));
        assertThat(fresh).hasSize(1);
    }

    @Test
    @DisplayName("文档没有 chunk 时清空索引并返回 0")
    void documentWithoutChunksClearsIndex() {
        long userId = seedUser();
        long kbId = seedKb(userId);
        long docId = seedDocument(kbId, "empty.md", "READY");

        int indexed = chunkIndexService.indexDocument(docId, 1).chunkCount();

        assertThat(indexed).isZero();
        assertThat(store.countAll()).isZero();
    }

    @Test
    @DisplayName("文档不存在（或已软删）时抛 404，不静默跳过")
    void missingDocumentFails() {
        assertThatThrownBy(() -> chunkIndexService.indexDocument(999_999_999L, 1))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("deleteByDocument 清掉该文档的全部索引项")
    void deleteByDocumentRemovesEntries() {
        long userId = seedUser();
        long kbId = seedKb(userId);
        long docId = seedDocument(kbId, "gone.md", "READY");
        seedChunk(kbId, docId, 0, "会被删掉的内容");
        chunkIndexService.indexDocument(docId, 1);
        assertThat(store.countAll()).isEqualTo(1);

        chunkIndexService.deleteByDocument(docId);

        assertThat(store.countAll()).isZero();
    }

    @Test
    @DisplayName("旧版本任务晚到：整体丢弃，索引内容与版本号都不变（DOC-010）")
    void staleVersionWriteIsDiscarded() {
        long userId = seedUser();
        long kbId = seedKb(userId);
        long docId = seedDocument(kbId, "guide.md", "READY");
        seedChunk(kbId, docId, 0, "第一版的内容");

        // 新版本（2）先跑完
        IndexResult fresh = chunkIndexService.indexDocument(docId, 2);
        assertThat(fresh.discarded()).isFalse();
        assertThat(store.countAll()).isEqualTo(1);

        // 旧版本任务（1）此时才跑完。它的版本号比索引里的低，必须整体丢弃、一条也不写。
        IndexResult stale = chunkIndexService.indexDocument(docId, 1);
        assertThat(stale.discarded()).as("旧版本必须被判为过期").isTrue();
        assertThat(stale.chunkCount()).isZero();
        assertThat(store.countAll()).isEqualTo(1);
        // 版本号不能因为旧任务而"降级"
        assertThat(chunkIndexStore.maxIndexedVersion(docId)).isEqualTo(2);

        // 同版本重写（重试场景）必须被接受 —— 这就是 ExternalGte 与 External 的区别：
        // 若误写成 External，重试会拿到 version_conflict，这里立刻红。
        IndexResult retry = chunkIndexService.indexDocument(docId, 2);
        assertThat(retry.discarded()).isFalse();
        assertThat(retry.chunkCount()).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 播种
    // ------------------------------------------------------------------

    private long seedUser() {
        String username = "u-" + UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status) "
                        + "VALUES (?, ?, 'hash', 'U', 1)",
                username, username + "@example.com");
        return jdbcTemplate.queryForObject(
                "SELECT id FROM users WHERE username = ?", Long.class, username);
    }

    private long seedKb(long ownerId) {
        String name = "kb-" + UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO knowledge_bases (owner_id, name, deleted) VALUES (?, ?, 0)",
                ownerId, name);
        long kbId = jdbcTemplate.queryForObject(
                "SELECT id FROM knowledge_bases WHERE owner_id = ? AND name = ?",
                Long.class, ownerId, name);
        jdbcTemplate.update(
                "INSERT INTO kb_members (kb_id, user_id, member_role) VALUES (?, ?, 'OWNER')",
                kbId, ownerId);
        return kbId;
    }

    private long seedDocument(long kbId, String name, String status) {
        jdbcTemplate.update(
                "INSERT INTO documents (kb_id, name, doc_type, status, doc_version, deleted) "
                        + "VALUES (?, ?, 'md', ?, 1, 0)",
                kbId, name, status);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM documents WHERE kb_id = ? AND name = ?", Long.class, kbId, name);
    }

    /**
     * 播种一个 chunk。
     *
     * 为什么用 mapper 而不是 jdbcTemplate（这个是踩过的坑，值得写下来）：
     *   MyBatis 的一级缓存是 SESSION 级、默认开启。@Transactional 的测试里整个方法
     *   共用一个 SqlSession，第一次 selectList 的结果会被缓存；jdbcTemplate 直接走 JDBC，
     *   MyBatis 不知道数据变了，第二次 selectList 会**直接命中缓存返回旧结果**，
     *   表现为"我明明改了库，代码却读到老数据"。走 mapper 的 insert/update 会自动清缓存。
     */
    private void seedChunk(long kbId, long docId, int index, String content) {
        DocumentChunk chunk = new DocumentChunk();
        chunk.setDocumentId(docId);
        chunk.setKbId(kbId);
        chunk.setChunkIndex(index);
        chunk.setContent(content);
        chunk.setContentHash(ContentHash.sha256Hex(content));
        chunk.setChunkingVersion("v1");
        chunkMapper.insert(chunk);
    }
}
