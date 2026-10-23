package com.knowledgehub.common.api;

/**
 * "允许被排序的列"的统一契约，由各模块的枚举实现。
 *
 * 为什么需要这层接口，而不是让 SortResolver 直接吃一个 Map：
 *   枚举实现接口后，"哪些字段可排序"变成编译期就能枚举穷尽的清单，
 *   新增字段必须改枚举，Code Review 时一眼能看到；Map 则可能在任意地方被 new 出来。
 *
 * column() 返回的是**带表别名的物理列名**（例如 kb.created_at），原因有二：
 *   1) 列表查询是 JOIN，两张表都有 id / created_at，不带别名 MySQL 会报 ambiguous；
 *   2) 物理列名由本枚举提供，用户的输入永远不会进入 SQL 的这一段。
 */
public interface SortableColumn {

    /**
     * 可以直接拼进 ORDER BY 的列表达式，必须来自代码常量，绝不能包含用户输入。
     */
    String column();
}
