package com.knowledgehub.common.api;

/**
 * 已解析、已校验的排序指令。
 *
 * 为什么要单独造一个类型，而不是让 SortResolver 直接返回一个 String：
 *   返回 String 的话，调用方拿到的是一段"看起来像 SQL"的字符串，谁都可以往里面
 *   拼点别的；返回 SortSpec 后，列名只能来自枚举、方向只能是布尔，
 *   拼接动作收敛在 toSqlClause() 这一个方法里，注入面被压到最小。
 *
 * @param column    物理列名，来自 SortableColumn 实现
 * @param ascending true 升序，false 降序
 */
public record SortSpec(String column, boolean ascending) {

    /**
     * 生成 ORDER BY 片段。
     *
     * 注意这里只产出**主排序**部分，不含兜底列：
     *   兜底列（例如 kb.id）由 XML 显式写在 ${orderByClause} 之后，
     *   因为不同查询的兜底列名不同（kb.id / d.id），放在这里会绑死调用方。
     *
     * 为什么必须有兜底列：
     *   当多行主排序值相同时（例如同一秒创建的三个知识库），MySQL 不保证返回顺序，
     *   翻页时会出现"第 1 页第 20 条"和"第 2 页第 1 条"是同一行的情况——
     *   用户会看到重复数据或漏数据。加上唯一列兜底后排序才是全序，分页才稳定。
     */
    public String toSqlClause() {
        return column + (ascending ? " ASC" : " DESC");
    }
}
