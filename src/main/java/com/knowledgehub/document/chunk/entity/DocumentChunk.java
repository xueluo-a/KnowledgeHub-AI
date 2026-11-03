package com.knowledgehub.document.chunk.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * document_chunks 表映射。
 *
 * deleted 沿用第 3 周的软删除方案（deleted = 行 id）：chunk 是文档的派生数据，
 * 文档删除时级联软删、重解析时"先软删后插"，都与 documents 的软删除语义一致，
 * 所以实体同样用 @TableLogic(value="0", delval="id")。
 */
@Getter
@Setter
@TableName("document_chunks")
public class DocumentChunk {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long documentId;

    /** 冗余自 documents.kb_id，加速"按知识库扫 chunk"（第 7 周建索引、第 8 周对账）。 */
    private Long kbId;

    /** chunk 在文档内的顺序（从 0 开始），保持原文顺序，供引用展示。 */
    private Integer chunkIndex;

    private String content;

    /** content 的 SHA-256（小写十六进制），第 8 周判断切分结果是否变化。 */
    private String contentHash;

    /** 切分策略版本号，策略变更后旧 chunk 被识别为过期。 */
    private String chunkingVersion;

    /** 起始页码（从 1 开始，仅 PDF）；MD/TXT 为 NULL。 */
    private Integer pageStart;

    /** 结束页码（含）。 */
    private Integer pageEnd;

    @TableLogic(value = "0", delval = "id")
    private Long deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
