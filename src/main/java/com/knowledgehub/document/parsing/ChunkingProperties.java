package com.knowledgehub.document.parsing;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 文档切分参数。
 *
 * 为什么集中在 knowledgehub.chunking 前缀下，而不是塞进 application.yml 的散落键：
 *   切分参数是"检索质量"的核心旋钮（第 10 周评测就是调这几个值），
 *   集中一个前缀，评审时一眼能看到"chunk 大小策略"藏在这里；运维改基础设施
 *   配置（数据库、RabbitMQ）时也不会误碰它。
 *
 * 每个字段都给默认值：本地开发不写 knowledgehub.chunking 也能启动，切分走默认参数。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.chunking")
public class ChunkingProperties {

    /** 切分策略版本号。算法或参数变更时递增，旧 chunk 被第 8 周重建任务识别为过期。 */
    @NotBlank
    private String version = "v1";

    /** 期望的 chunk 大小（字符数）。合并相邻段落时尽量接近它，超长段落按此硬切。 */
    @Min(1)
    private int targetChars = 800;

    /** 单个 chunk 的硬上限。合并结果不得超过它，超过的单个段落按句子边界硬切。 */
    @Min(1)
    private int maxChars = 1200;

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public int getTargetChars() {
        return targetChars;
    }

    public void setTargetChars(int targetChars) {
        this.targetChars = targetChars;
    }

    public int getMaxChars() {
        return maxChars;
    }

    public void setMaxChars(int maxChars) {
        this.maxChars = maxChars;
    }
}
