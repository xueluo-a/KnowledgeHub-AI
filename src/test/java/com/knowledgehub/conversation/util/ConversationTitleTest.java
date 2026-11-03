package com.knowledgehub.conversation.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 会话标题规则的单元测试。
 *
 * 重点在 summarize 的两个边界：多行问题（列表项会被撑变形）
 * 与含 emoji 的问题（按 length 截断会劈开代理对，得到乱码方块）。
 */
class ConversationTitleTest {

    @Test
    @DisplayName("空白标题回落到占位标题")
    void blankFallsBackToPlaceholder() {
        assertThat(ConversationTitle.normalize(null)).isEqualTo("新会话");
        assertThat(ConversationTitle.normalize("")).isEqualTo("新会话");
        assertThat(ConversationTitle.normalize("   ")).isEqualTo("新会话");
    }

    @Test
    @DisplayName("正常标题去首尾空白后保留")
    void normalTitleIsTrimmed() {
        assertThat(ConversationTitle.normalize("  报销流程  ")).isEqualTo("报销流程");
    }

    @Test
    @DisplayName("标题等于占位值等价于没起标题")
    void placeholderIsRecognized() {
        assertThat(ConversationTitle.isPlaceholder(null)).isTrue();
        assertThat(ConversationTitle.isPlaceholder("新会话")).isTrue();
        assertThat(ConversationTitle.isPlaceholder("报销流程")).isFalse();
    }

    @Test
    @DisplayName("短问题原样作为标题")
    void shortQuestionIsUsedAsIs() {
        assertThat(ConversationTitle.summarize("解析器支持哪些格式？"))
                .isEqualTo("解析器支持哪些格式？");
    }

    @Test
    @DisplayName("长问题截断到 30 个字符并补省略号")
    void longQuestionIsTruncated() {
        String question = "一".repeat(50);

        String title = ConversationTitle.summarize(question);

        // 30 个正文 + 1 个省略号
        assertThat(title).hasSize(31);
        assertThat(title).endsWith("…");
    }

    @Test
    @DisplayName("多行问题收敛成单行")
    void multilineQuestionIsFlattened() {
        // 标题是单行展示的。保留换行会让列表项高度不固定，
        // 而且换行在 HTML 里通常被折叠成空格，看起来像"文字丢了一段"。
        String title = ConversationTitle.summarize("第一行\n\n第二行\t第三行");

        assertThat(title).isEqualTo("第一行 第二行 第三行");
        assertThat(title).doesNotContain("\n", "\t");
    }

    @Test
    @DisplayName("含 emoji 的问题按码点截断，不劈开代理对")
    void emojiIsNotSplit() {
        // 按 String.length() 截断到 30 时，第 30 个 code unit 可能正好是
        // 某个 emoji 的高位代理，截出来的 String 渲染成方块且无法还原。
        // 用 codePointCount 校验：结果里不该出现"孤立的代理项"。
        String question = "🚀".repeat(40);

        String title = ConversationTitle.summarize(question);

        assertThat(title).endsWith("…");
        String body = title.substring(0, title.length() - 1);
        assertThat(body.codePointCount(0, body.length())).isEqualTo(30);
        // 每个字符都是完整的码点：转换回 char 数应当等于码点数乘 2（emoji 是代理对）
        assertThat(body.length()).isEqualTo(60);
        for (int i = 0; i < body.length(); i++) {
            assertThat(Character.isHighSurrogate(body.charAt(i))
                    || Character.isLowSurrogate(body.charAt(i))).isTrue();
        }
    }

    @Test
    @DisplayName("空白问题回落到占位标题")
    void blankQuestionFallsBack() {
        assertThat(ConversationTitle.summarize("   \n  ")).isEqualTo("新会话");
        assertThat(ConversationTitle.summarize(null)).isEqualTo("新会话");
    }
}
