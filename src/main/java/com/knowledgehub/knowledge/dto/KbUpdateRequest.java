package com.knowledgehub.knowledge.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 更新知识库请求体（PUT，语义是"整体替换可编辑字段"）。
 *
 * 为什么不用"字段为 null 表示不修改"的 PATCH 语义：
 *   PATCH 下无法区分"不传 description"和"把 description 清空"，
 *   要区分就得引入 Optional 包装或 JsonNullable，复杂度明显上升。
 *   本项目前端是表单整体提交，PUT 全量替换更直接。
 *
 * 为什么 ownerId 和 deleted 不可改：
 *   转移归属要单独设计（涉及 kb_members 里 OWNER 行的迁移和原 owner 降级），
 *   属于第 3 周之外的功能；软删除只能走 DELETE 接口，不能让客户端直接改标记绕过状态与级联。
 */
public record KbUpdateRequest(

        @NotBlank(message = "知识库名称不能为空")
        @Size(max = 128, message = "知识库名称长度不能超过 128")
        String name,

        @Size(max = 512, message = "知识库简介长度不能超过 512")
        String description) {
}
