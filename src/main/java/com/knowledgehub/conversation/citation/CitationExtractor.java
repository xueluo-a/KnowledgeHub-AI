package com.knowledgehub.conversation.citation;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从模型回答里抽出引用编号。
 *
 * 只做一件事：把 "[1][3]" 变成 [1, 3]。不判断编号是否有效、不碰上下文——
 * 那是 CitationBinder 的事。分开的理由是这两个关注点错在完全不同的地方：
 * 抽错了是**解析**问题（正则漏了全角方括号、把 [2024] 当年份），
 * 判错了是**业务**问题（合法编号集合算错）。混在一个类里，
 * 出问题时无法从测试失败的位置判断属于哪一类。
 *
 * 为什么返回去重后的列表且保留首次出现顺序：
 *   去重是必须的——同一编号在一段回答里被引用三次非常正常，
 *   不去重会生成三条指向同一 chunk 的 message_sources，
 *   而 (message_id, citation_no) 上的唯一索引会直接抛 Duplicate entry。
 *   保留首次出现顺序是为了让落库顺序与阅读顺序一致，
 *   排查"引用顺序为什么和正文不一样"这类问题时不需要额外猜测。
 *
 * 为什么上限 3 位数字（\d{1,3}）：
 *   上下文最多 8 条，任何 [1000] 都只能是幻觉或正文里的其他方括号。
 *   限位后 "[2024]" 这种四位年份不会被误剥，也就不会把一个正常数字变成
 *   "看起来像引用但越界"的编号，避免污染 INVALID_CITATION 的统计。
 */
@Component
public class CitationExtractor {

    /**
     * 只认半角方括号 + 数字。
     *
     * 不把全角方括号 ［1］ 也算进来：模型被要求"格式为 [1]"，输出的就是半角。
     * 若某次它输出了全角，那说明它没有严格遵循格式，此时更应该表现为
     * "没有引用"（NO_CITATION 拒答），而不是被我们宽容地接受——
     * 因为宽容的代价是"格式约定失效"，而我们靠这个约定来判断它是否在
     * 依据资料作答。宁可拒答，也不要一个来源不可靠的回答。
     */
    private static final Pattern MARKER = Pattern.compile("\\[(\\d{1,3})]");

    /**
     * @param answer 模型回答全文，允许为 null（返回空列表）
     * @return 去重后的编号，按首次出现顺序；没有引用时为空列表
     */
    public List<Integer> extract(String answer) {
        if (answer == null || answer.isEmpty()) {
            return List.of();
        }

        // LinkedHashSet 同时提供去重和首次出现顺序，一个结构解决两件事。
        Set<Integer> numbers = new LinkedHashSet<>();
        Matcher matcher = MARKER.matcher(answer);
        while (matcher.find()) {
            numbers.add(Integer.valueOf(matcher.group(1)));
        }
        return new ArrayList<>(numbers);
    }
}
