package com.knowledgehub.conversation.citation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 引用标记解析的单元测试。
 *
 * 纯逻辑，不起 Spring 上下文——解析规则本身与容器无关，
 * 起一次容器（三个 Testcontainers）只为跑几条字符串断言是浪费。
 *
 * 这些用例覆盖的每一个"不该被识别"的情况，都对应一个真实的误判方向：
 *   [2024] 会被当年份、［1］ 会被当格式宽容、重复标号会撞唯一索引。
 */
class CitationExtractorTest {

    private final CitationExtractor extractor = new CitationExtractor();

    @Test
    @DisplayName("没有引用标记时返回空列表")
    void noMarkerReturnsEmpty() {
        assertThat(extractor.extract("这个问题在资料里没有提到，无法回答。")).isEmpty();
    }

    @Test
    @DisplayName("null 与空串都返回空列表，不抛异常")
    void nullAndBlankReturnEmpty() {
        assertThat(extractor.extract(null)).isEmpty();
        assertThat(extractor.extract("")).isEmpty();
    }

    @Test
    @DisplayName("单个引用")
    void singleMarker() {
        assertThat(extractor.extract("解析器支持 PDF [1]。")).containsExactly(1);
    }

    @Test
    @DisplayName("多个引用按出现顺序返回")
    void multipleMarkersKeepOrder() {
        assertThat(extractor.extract("支持 PDF [1] 与 Word [3]，不支持 Excel [2]。"))
                .containsExactly(1, 3, 2);
    }

    @Test
    @DisplayName("相邻引用标记（[1][3] 这种并列写法）")
    void adjacentMarkers() {
        assertThat(extractor.extract("结论如此 [1][3]。")).containsExactly(1, 3);
    }

    @Test
    @DisplayName("重复编号去重，但保留首次出现的位置")
    void duplicateMarkersAreDeduplicated() {
        // 顺序必须是 [2, 1] 而不是 [1, 2]：落库顺序与阅读顺序一致，
        // 否则排查"引用顺序和正文不一样"时要多花时间确认这不是 bug。
        assertThat(extractor.extract("先说 [2]，再说 [1]，最后又回到 [2]。"))
                .containsExactly(2, 1);
    }

    @Test
    @DisplayName("四位数字的方括号不当引用（避免把年份误剥）")
    void fourDigitBracketsAreNotCitations() {
        assertThat(extractor.extract("该规范发布于 [2024] 年，见 [1]。")).containsExactly(1);
    }

    @Test
    @DisplayName("全角方括号不识别")
    void fullWidthBracketsAreNotCitations() {
        // 模型被要求用半角 [n]。它输出全角说明没遵循格式，此时应当表现为
        // "没有引用"（走 NO_CITATION 拒答），而不是被宽容地接受——我们靠这个
        // 格式约定判断它是否在依据资料作答。
        assertThat(extractor.extract("支持 PDF ［1］。")).isEmpty();
    }

    @Test
    @DisplayName("方括号里不是数字时忽略")
    void nonNumericBracketsAreIgnored() {
        assertThat(extractor.extract("见 [附录A] 与 [1]。")).containsExactly(1);
    }

    @Test
    @DisplayName("三位编号可以识别（越界由 Binder 判定，不由解析器判定）")
    void threeDigitMarkerIsParsed() {
        // 解析器只负责"这是不是一个引用编号"，合法性归 CitationBinder。
        // 两件事混在一起，失败时就无法判断是正则问题还是业务规则问题。
        assertThat(extractor.extract("见 [999]。")).containsExactly(999);
    }

    @Test
    @DisplayName("整段回答只有引用标记时也能解析")
    void onlyMarkers() {
        assertThat(extractor.extract("[1][2][3]")).containsExactly(1, 2, 3);
        assertThat(extractor.extract("[1][2][3]")).isEqualTo(List.of(1, 2, 3));
    }
}
