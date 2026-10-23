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
