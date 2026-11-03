package com.knowledgehub.evaluation.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 发起一次评测的请求。
 *
 * 为什么 viewerUserId 是可选的、默认取知识库的拥有者：
 *   评测问的是"以某个真实用户的视角，这套检索/问答好不好"。
 *   绝大多数场景下就是知识库拥有者本人。把它做成必填，等于每次评测都要
 *   先查一遍 owner_id；做成可选、缺省取 owner，是让常见路径少一步。
 *   但必须显式校验"这个人确实是成员"——见 EvaluationServiceImpl。
 *
 * 为什么 mode 是字符串而不是枚举：
 *   枚举做请求字段时，非法值的默认报错是 Jackson 反序列化失败，
 *   用户拿到的是"请求格式不正确"，看不到有哪些合法值。
 *   用字符串 + Service 里调 SearchMode.parse()，错误信息能直接列出
 *   KEYWORD/VECTOR/HYBRID（第 7 周的 parse 已经这么做了）。
 *
 * 为什么没有 dataset 字段：
 *   V2 只有一个题集（配置项指定）。多题集是"换一份文件重启"就能做到的事，
 *   为此在请求里加一个参数，反而要额外处理"这个 name 对应哪个文件"的映射
 *   与安全校验（路径穿越）。等真的有第二份题集再说。
 *
 * @param kbId          被评测的知识库
 * @param viewerUserId  以谁的身份跑题；为空则用该知识库的 owner
 * @param outsiderUserId 越权题专用的非成员身份；为空则跳过越权题
 * @param mode          检索模式，缺省 HYBRID
 * @param topK          检索条数，缺省 10。必须覆盖所有 cutoff，否则 K 曲线上大于它的点没有意义
 * @param mainCutoffK   主指标用哪个 K，缺省 5
 * @param withGeneration 是否跑生成阶段（调付费模型）。缺省 false
 */
public record StartEvaluationRequest(
        @NotNull(message = "kbId must not be null")
        Long kbId,

        Long viewerUserId,

        Long outsiderUserId,

        @Size(max = 16, message = "mode must not exceed 16 characters")
        String mode,

        @Min(value = 1, message = "topK must be at least 1")
        @Max(value = 50, message = "topK must not exceed 50")
        Integer topK,

        @Min(value = 1, message = "mainCutoffK must be at least 1")
        @Max(value = 50, message = "mainCutoffK must not exceed 50")
        Integer mainCutoffK,

        Boolean withGeneration) {
}
