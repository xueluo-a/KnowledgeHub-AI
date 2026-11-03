package com.knowledgehub.document.chunk.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.document.chunk.entity.DocumentChunk;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * document_chunks 表数据访问。
 *
 * 与 DocumentMapper 同一套约定：手写 SQL 显式带 deleted = 0、显式写 updated_at，
 * 因为 @TableLogic 和 MetaObjectHandler 在 XML 里都不生效。
 */
@Mapper
public interface DocumentChunkMapper extends BaseMapper<DocumentChunk> {

    /**
     * 批量插入 chunk（一次 INSERT 多 VALUES）。
     *
     * 为什么不用 MyBatis-Plus 的循环 insert：
     *   一份文档切成几十到几百个 chunk，逐个 insert 就是同样多次网络往返，
     *   在"上传后异步解析"的链路里，几百次往返的延迟会让文档迟迟不进 READY。
     *   foreach 批量插入把 N 次往返压成 1 次，是 chunk 落库最直接的成本优化。
     *   内容用 #{...} 参数化，MyBatis 负责转义，不拼接用户文本，无注入风险。
     */
    int batchInsert(@Param("chunks") List<DocumentChunk> chunks);

    /**
     * 级联软删某文档的全部 chunk（deleted = 行 id）。
     *
     * 重解析是"先删旧、后插新"：本方法与 batchInsert 在同一个事务里，
     * 插入失败回滚时，旧 chunk 的软删也一并回滚，文档不会处于"chunk 缺失"状态。
     */
    int softDeleteByDocumentId(
            @Param("documentId") Long documentId,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 级联软删某知识库的全部 chunk（第 8 周删除知识库时异步清理用）。
     */
    int softDeleteByKbId(
            @Param("kbId") Long kbId,
            @Param("updatedAt") LocalDateTime updatedAt);
}
