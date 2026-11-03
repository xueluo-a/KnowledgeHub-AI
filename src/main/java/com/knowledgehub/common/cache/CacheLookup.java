package com.knowledgehub.common.cache;

/**
 * 一次缓存查询的结果。
 *
 * 为什么要三态而不是直接用 Optional：
 *   Optional.empty() 无法区分"缓存里没有这个 key"（未命中，要回源）与
 *   "缓存里明确记着这个对象不存在"（命中空值，不能回源，否则空值缓存白做）。
 *   这两件事的处理方式正好相反：
 *     未命中 → 查数据库、回填；
 *     命中空值 → 直接返回 404，一次数据库都不碰。
 *   用 Optional 把两者合并，要么丢掉了防穿透的能力，要么把"确实不存在"
 *   当成"未命中"从而每次都穿透——后者的表现是"空值缓存看起来完全没生效"。
 *
 * 为什么用 record 而不是枚举 + 包装类：这里的三个状态天然由两个正交的布尔位
 * 表达（是否命中 × 值是否为空），用 record 直接暴露这两个事实，
 * 调用方一眼能看出自己要处理哪几种情况。枚举（MISS/HIT_NULL/HIT）
 * 读起来更"整齐"，但强迫调用方去查枚举定义才知道 HIT_NULL 该不该回源。
 */
public record CacheLookup<T>(boolean hit, T value) {

    /** 缓存里没有这条记录，调用方应当回源。 */
    public static <T> CacheLookup<T> miss() {
        return new CacheLookup<>(false, null);
    }

    /** 命中且拿到了值。 */
    public static <T> CacheLookup<T> found(T value) {
        return new CacheLookup<>(true, value);
    }

    /** 命中，但缓存里明确记录的是"这个对象不存在"。 */
    public static <T> CacheLookup<T> foundMissing() {
        return new CacheLookup<>(true, null);
    }
}
