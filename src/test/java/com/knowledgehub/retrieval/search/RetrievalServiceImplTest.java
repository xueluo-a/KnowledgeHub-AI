package com.knowledgehub.retrieval.search;

import com.knowledgehub.document.parsing.ContentHash;
import com.knowledgehub.retrieval.dto.RetrievalQuery;
import com.knowledgehub.retrieval.index.ChunkIndexService;
import com.knowledgehub.support.ChunkIndexTestSupport;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 检索编排的集成测试：真实 MySQL 容器 + 真实 chunk 表 + 真实 ES 容器。
 *
 * 这个测试类覆盖的是**业务规则**，不是 ES 的行为：
 *   - 三种模式各自的返回形状；
 *   - 权限过滤是否真的生效（最重要的一个）；
 *   - topK 归一化。
 *
 * 为什么用真实 ES 而不是 mock ChunkIndexStore：
 *   mock 只能验证"调了哪个方法、传了什么参数"，验证不了"过滤条件有没有真的把越权结果挡掉"。
 *   内存替身会真实执行过滤逻辑，所以 `userCannotSeeOtherUsersKb` 这个用例是有意义的
 *   ——它证明的是"Service 传给索引层的 kbIds 是对的"，这是本周最容易写错的地方。
 */
@SpringBootTest
@Transactional
@Import(FixedEmbeddingConfig.class)
class RetrievalServiceImplTest extends IntegrationTestSupport {

    @Autowired
    private RetrievalService retrievalService;

    @Autowired
    private ChunkIndexService chunkIndexService;

    @Autowired
    private ChunkIndexTestSupport chunkIndexStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetIndex() {
        // ES 不受 @Transactional 回滚，必须手动清，否则上一个用例的数据会漏进来
        chunkIndexStore.clearIndex();
    }

    @Test
    @DisplayName("KEYWORD 模式：召回包含查询词的 chunk，keywordCandidates 非空、vectorCandidates 为 0")
    void keywordMode() {
        Fixture f = seedCorpus();

        SearchResult result = retrievalService.search(
                f.userId(), new RetrievalQuery("混合检索", "KEYWORD", 10));

        assertThat(result.mode()).isEqualTo(SearchMode.KEYWORD);
        assertThat(result.hits()).isNotEmpty();
        assertThat(result.hits().get(0).content()).contains("混合检索");
        assertThat(result.keywordCandidateCount()).isPositive();
        assertThat(result.vectorCandidateCount()).isZero();
    }

    @Test
    @DisplayName("VECTOR 模式：向量路能召回，keywordCandidates 为 0")
    void vectorMode() {
        Fixture f = seedCorpus();

        SearchResult result = retrievalService.search(
                f.userId(), new RetrievalQuery("混合检索", "VECTOR", 10));

        assertThat(result.mode()).isEqualTo(SearchMode.VECTOR);
        assertThat(result.hits()).isNotEmpty();
        assertThat(result.vectorCandidateCount()).isPositive();
        assertThat(result.keywordCandidateCount()).isZero();
    }

    @Test
    @DisplayName("HYBRID 模式：两路都跑到，返回 RRF 融合后的结果")
    void hybridMode() {
        Fixture f = seedCorpus();

        SearchResult result = retrievalService.search(
                f.userId(), new RetrievalQuery("混合检索", "HYBRID", 10));

        assertThat(result.mode()).isEqualTo(SearchMode.HYBRID);
        assertThat(result.hits()).isNotEmpty();
        assertThat(result.keywordCandidateCount()).isPositive();
        assertThat(result.vectorCandidateCount()).isPositive();
        // RRF 分一定小于 2/(k+1)，k=60 时约 0.0328
        assertThat(result.hits().get(0).score()).isLessThan(0.05);
    }

    @Test
    @DisplayName("模式缺省时走 HYBRID")
    void defaultModeIsHybrid() {
        Fixture f = seedCorpus();

        SearchResult result = retrievalService.search(
                f.userId(), new RetrievalQuery("混合检索", null, null));

        assertThat(result.mode()).isEqualTo(SearchMode.HYBRID);
    }

    @Test
    @DisplayName("越权隔离：只能检索到自己有权访问的知识库")
    void cannotSeeOtherUsersKb() {
        long ownerId = seedUser();
        long otherUserId = seedUser();

        long myKb = seedKb(ownerId, "my-kb");
        long foreignKb = seedKb(otherUserId, "foreign-kb");

        seedIndexedDocument(myKb, "mine.md", "混合检索的权限说明");
        seedIndexedDocument(foreignKb, "foreign.md", "混合检索的机密内容");

        // owner 只是 myKb 的成员，不是 foreignKb 的成员
        List<SearchHit> hits = retrievalService
                .search(ownerId, new RetrievalQuery("混合检索", "HYBRID", 20))
                .hits();

        assertThat(hits).isNotEmpty();
        assertThat(hits).allSatisfy(hit -> assertThat(hit.kbId()).isEqualTo(myKb));
        assertThat(hits).extracting(SearchHit::content)
                .noneMatch(content -> content.contains("机密内容"));
    }

    @Test
    @DisplayName("没有任何可访问知识库：返回空结果，不抛异常")
    void userWithoutKbGetsEmptyResult() {
        long lonelyUserId = seedUser();

        SearchResult result = retrievalService.search(
                lonelyUserId, new RetrievalQuery("任意查询", "HYBRID", 10));

        assertThat(result.hits()).isEmpty();
        assertThat(result.keywordCandidateCount()).isZero();
        assertThat(result.vectorCandidateCount()).isZero();
    }

    @Test
    @DisplayName("知识库被软删除后，其内容不再出现在检索结果里")
    void deletedKbIsNotSearchable() {
        long userId = seedUser();
        long kbId = seedKb(userId, "kb-to-delete");
        seedIndexedDocument(kbId, "doc.md", "混合检索内容");

        // 索引写完之后再删库：模拟"库被删了但索引还没来得及清理"
        jdbcTemplate.update(
                "UPDATE knowledge_bases SET deleted = id WHERE id = ?", kbId);

        SearchResult result = retrievalService.search(
                userId, new RetrievalQuery("混合检索", "HYBRID", 10));

        assertThat(result.hits()).isEmpty();
    }

    @Test
    @DisplayName("topK 超过上限时被截断到 max-top-k（测试配置 50）")
    void topKIsTruncated() {
        Fixture f = seedCorpus();

        SearchResult result = retrievalService.search(
                f.userId(), new RetrievalQuery("混合检索", "KEYWORD", 999));

        assertThat(result.hits()).hasSizeLessThanOrEqualTo(50);
    }

    // ------------------------------------------------------------------
    // 播种
    // ------------------------------------------------------------------

    /** 一个用户 + 一个知识库 + 两份已索引文档的常用组合。 */
    private Fixture seedCorpus() {
        long userId = seedUser();
        long kbId = seedKb(userId, "corpus-kb");
        seedIndexedDocument(kbId, "retrieval.md", "混合检索使用 RRF 融合 BM25 与向量两路结果");
        seedIndexedDocument(kbId, "storage.md", "文档原件存放在 MinIO 对象存储里");
        return new Fixture(userId, kbId);
    }

    private record Fixture(long userId, long kbId) {
    }

    private long seedUser() {
        String username = "u-" + UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status) "
                        + "VALUES (?, ?, 'hash', 'U', 1)",
                username, username + "@example.com");
        return jdbcTemplate.queryForObject(
                "SELECT id FROM users WHERE username = ?", Long.class, username);
    }

    private long seedKb(long ownerId, String name) {
        // OWNER 也是成员：权限判定只看 kb_members，不看 owner_id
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

    /**
     * 播种一份 READY 文档 + 一个 chunk，并把它写进真实索引。
     *
     * 为什么先插库再走 ChunkIndexService：
     *   走真实入口才能验证"读库 → 算向量 → 写索引"这条链路，
     *   直接往 store 里塞 IndexedChunk 会让测试与实现脱钩（实现改了测试还是绿的）。
     */
    private long seedIndexedDocument(long kbId, String name, String content) {
        jdbcTemplate.update(
                "INSERT INTO documents (kb_id, name, doc_type, status, doc_version, deleted) "
                        + "VALUES (?, ?, 'md', 'READY', 1, 0)",
                kbId, name);
        long docId = jdbcTemplate.queryForObject(
                "SELECT id FROM documents WHERE kb_id = ? AND name = ?",
                Long.class, kbId, name);

        jdbcTemplate.update(
                "INSERT INTO document_chunks "
                        + "(document_id, kb_id, chunk_index, content, content_hash, chunking_version, deleted) "
                        + "VALUES (?, ?, 0, ?, ?, 'v1', 0)",
                docId, kbId, content, ContentHash.sha256Hex(content));

        chunkIndexService.indexDocument(docId, 1);
        return docId;
    }
}
