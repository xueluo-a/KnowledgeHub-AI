package com.knowledgehub.document.entity;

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
 * documents 表映射。
 *
 * status 为什么用 String 而不是直接映射成 DocumentStatus 枚举：
 *   直接映射枚举需要 MyBatis 的 TypeHandler，且库中出现未知值时会在读取阶段
 *   抛底层异常（信息是"没有枚举常量 XXX"，对排查没帮助）。
 *   存 String + 在校验点显式调用 DocumentStatus.parse() 的好处是：
 *   错误被翻译成业务语义（INTERNAL_ERROR），日志里能打全上下文，
 *   而且 MyBatis-Plus 的 Wrapper 里能直接用字符串做等值比较，不必绕 TypeHandler。
 *   代价是写代码时要记得做一次 parse，这一处由 DocumentStateService 统一承担。
 *
 * docVersion 为什么现在就有：状态机从 INDEXING 到 READY 必须绑定"第几版"，
 * 第 8 周靠它丢弃过期写入。本周只写默认值 1，不参与任何判断。
 */
@Getter
@Setter
@TableName("documents")
public class Document {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long kbId;

    private String name;

    /** 小写扩展名：pdf / md / txt */
    private String docType;

    /**
     * 对象存储中的 key。第 3 周只建元数据的文档此列为 null，
     * 所以下载接口必须先判空再签名，否则会签出一个指向不存在对象的 URL。
     */
    private String fileKey;

    /** 文件字节数。上传时以落盘后的实际大小为准，不用客户端声明的 Content-Length。 */
    private Long fileSize;

    /** 服务端探测出的真实 MIME，与浏览器声明的 Content-Type 无关。 */
    private String contentType;

    /**
     * 文件内容 SHA-256（小写十六进制）。
     *
     * 为什么不放在 MinIO 的 metadata 里而是入库：
     *   重复上传检测要在"写对象存储之前"完成，此时还查不到对象元数据；
     *   而且查重是 (kb_id, sha256) 的等值查询，走的是数据库唯一索引，
     *   放到对象存储里就得逐个 list 比对，成本完全不同。
     */
    private String sha256;

    /** 取值必须属于 DocumentStatus，由 DocumentStateService 保证 */
    private String status;

    private Integer docVersion;

    private String errorCode;

    private String errorMessage;

    @TableLogic(value = "0", delval = "id")
    private Long deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
