package com.knowledgehub.common.ratelimit;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条限流规则：哪些请求、按什么维度、给多少额度。
 *
 * 为什么用可变类而不是 record：
 *   @ConfigurationProperties 的列表绑定需要能 new 出实例再逐个 set
 *   （构造器绑定对嵌套列表也可以，但要求所有参数都有默认值或全部提供，
 *   配置里只写一半字段时会直接启动失败）。本项目其余配置类都是"类 + setter"，
 *   这里保持一致，避免同一个模块里两种绑定风格并存。
 *
 * capacity 与 refillPerSecond 为什么必须成对出现：
 *   capacity 单独存在 → 只限制突发，长期速率无限（把 cap 设成 10、
 *     用户在每分钟内分两次各打 10 次，全年都不受限）；
 *   refill 单独存在 → 无法表达"允许突发多少"，而"用户连点三次"是正常行为，
 *     不给突发空间等于每次点击都排队。
 *   两个值一起，才同时定义了"桶多大"和"多久漏完"。
 */
public class RateLimitRule {

    /** 规则名。会进 Redis key，所以只允许简单的英文标识，不能用中文。 */
    @NotBlank
    private String name;

    /**
     * 生效的 HTTP 方法（大写）。留空表示不限方法。
     * 实际配置里都显式写，因为"不限方法"几乎总是笔误。
     */
    private List<String> methods = new ArrayList<>();

    /**
     * Ant 风格的路径，* 匹配单层、** 匹配任意层。
     * 兜底规则允许为空（它在匹配不到任何规则时被显式使用）。
     */
    private List<String> paths = new ArrayList<>();

    @NotNull
    private RateLimitScope scope = RateLimitScope.USER;

    /** 桶容量：允许的最大突发次数。至少 1，否则任何请求都过不去。 */
    @Min(1)
    private int capacity = 60;

    /**
     * 每秒补充的令牌数，即长期速率上限。
     *
     * 为什么允许小数：本项目最贵的问答接口希望是"6 次/分钟"，
     * 用整数就只能写 0（不限）或 1（60 次/分钟，等于没限）。
     * 0.001 是下限而不是 0：refill=0 会让 Lua 里计算等待时间时除以零，
     * 脚本直接报错，而错误信息会指向 Lua 而不是配置。
     */
    @DecimalMin("0.001")
    private double refillPerSecond = 2.0;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<String> getMethods() {
        return methods;
    }

    public void setMethods(List<String> methods) {
        this.methods = methods;
    }

    public List<String> getPaths() {
        return paths;
    }

    public void setPaths(List<String> paths) {
        this.paths = paths;
    }

    public RateLimitScope getScope() {
        return scope;
    }

    public void setScope(RateLimitScope scope) {
        this.scope = scope;
    }

    public int getCapacity() {
        return capacity;
    }

    public void setCapacity(int capacity) {
        this.capacity = capacity;
    }

    public double getRefillPerSecond() {
        return refillPerSecond;
    }

    public void setRefillPerSecond(double refillPerSecond) {
        this.refillPerSecond = refillPerSecond;
    }
}
