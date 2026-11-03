package com.knowledgehub.conversation.util;

/**
 * 会话标题的规则（占位值、自动命名、长度归一化）。
 *
 * 为什么单独一个类，而不是各自在 Service 里写：
 *   这套规则有两个使用者：ConversationService（新建时决定占位标题）
 *   与 ChatService（首轮提问时判断"要不要自动命名"）。
 *   如果两处各写一份，DEFAULT_TITLE 的字符串只要有一边改了，
 *   自动命名就永远不触发——表现为"所有会话都叫占位标题"，
 *   而这是个完全没有报错、只能靠人看出来的故障。
 *
 * 为什么不用数据库中文字面量比较来做判断（WHERE title = '新会话'）：
 *   那会把"某个用户真的给会话起名叫新会话"和"系统占位标题"混为一谈。
 *   这里用"读出来再比较"（在 Java 里比较同一个常量），
 *   虽然也是值比较，但至少常量只有一个来源，
 *   将来改成"title 为 null 表示未命名"时只需要改这个类。
 */
public final class ConversationTitle {

    /**
     * 占位标题。
     *
     * 为什么必须有占位值而不是允许 title 为 null：
     *   conversations.title 是 NOT NULL，列表页也需要一个可渲染的值。
     *   而且"标题等于占位值"本身就是"还没起标题"的信号——
     *   首轮提问时据此决定要不要自动命名。如果用 null 表示，
     *   就要在列表页和自动命名两处都写 null 判断，且 null 还会污染排序与统计。
     */
    public static final String DEFAULT_TITLE = "新会话";

    /**
     * 自动标题的最大长度。
     * 30 个字大约是一行列表项的宽度，也与 VARCHAR(128) 留足余量。
     */
    private static final int AUTO_TITLE_MAX = 30;

    /** 截断标记。用单字符省略号，避免出现 "..." 这种在半角字体下显得很长的写法。 */
    private static final String ELLIPSIS = "…";

    private ConversationTitle() {
    }

    /**
     * 归一化用户传入的标题：空白/全空格回落到占位标题，其余去首尾空白。
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TITLE;
        }
        String trimmed = raw.trim();
        // 用户直接把占位标题当标题传进来（前端回填的场景），等价于没起标题。
        return DEFAULT_TITLE.equals(trimmed) ? DEFAULT_TITLE : trimmed;
    }

    /** 当前标题是否仍是占位值（即"从未被命名"）。 */
    public static boolean isPlaceholder(String title) {
        return title == null || DEFAULT_TITLE.equals(title);
    }

    /**
     * 从首轮问题生成标题。
     *
     * 为什么只取问题而不是调模型生成一个摘要：
     *   一次模型调用既慢又花钱，而首轮问题本身就是最好的标题
     *   （用户描述问题的方式通常就是他想找的东西）。
     *   把"AI 自动起标题"留给 V2：它属于锦上添花，不属于"能不能用"。
     *
     * 为什么按 codePoint 而不是 String.length() 截断：
     *   含 emoji 的问题（"这个报错 🚀 怎么解决"）里，一个 emoji 占 2 个
     *   UTF-16 code unit。按 length 截断可能把一个代理对劈成两半，
     *   得到的是合法的 String 但渲染出来是乱码方块，而且无法还原。
     */
    public static String summarize(String question) {
        if (question == null) {
            return DEFAULT_TITLE;
        }
        // 换行与连续空白先收敛：标题是单行展示的，多行问题会把列表项撑变形。
        String oneLine = question.replaceAll("\\s+", " ").trim();
        if (oneLine.isEmpty()) {
            return DEFAULT_TITLE;
        }
        int codePoints = oneLine.codePointCount(0, oneLine.length());
        if (codePoints <= AUTO_TITLE_MAX) {
            return oneLine;
        }
        int endIndex = oneLine.offsetByCodePoints(0, AUTO_TITLE_MAX);
        return oneLine.substring(0, endIndex) + ELLIPSIS;
    }
}
