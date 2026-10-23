package com.knowledgehub.common.api;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * 排序字段白名单解析器。
 *
 * 为什么必须白名单：
 *   排序字段和分页参数不同。LIMIT 的数值走 #{} 是参数绑定，安全；
 *   但 ORDER BY 后面跟的是**标识符**，JDBC 没有"把标识符当参数"的能力，
 *   只能拼字符串。所以只要字段名来自用户输入，就存在 SQL 注入面：
 *   sortBy=name;DROP TABLE users-- 这类输入会把一整条语句带进去。
 *   白名单的做法是：用户输入只用于"在枚举里查表"，真正进 SQL 的是枚举里的常量。
 *
 * 为什么不把非法字段悄悄回落到默认排序：
 *   前端写错字段名（比如把 created_at 写成 createAt）时，如果静默回落，
 *   表现是"排序没生效"，没有人会去查；报 400 才能让错误在联调阶段就暴露。
 *
 * 为什么用 Class<E> 传枚举类型而不是运行时反射扫包：
 *   反射扫包会把"哪些字段可排序"变成隐式约定，改个包名就可能失效；
 *   显式传枚举类型，调用方一眼能看出这个接口支持哪些排序字段。
 */
public final class SortResolver {

    private static final String ASC = "asc";

    private static final String DESC = "desc";

    private SortResolver() {
    }

    /**
     * 解析排序参数。
     *
     * @param sortBy   用户传入的字段名，可为空（用 fallback）
     * @param order    用户传入的方向，asc / desc，可为空（默认 desc）
     * @param enumType 该模块允许排序的字段枚举
     * @param fallback sortBy 为空时使用的默认字段
     * @throws BusinessException VALIDATION_ERROR（400）当字段不在白名单、或方向非法
     */
    public static <E extends Enum<E> & SortableColumn> SortSpec resolve(
            String sortBy,
            String order,
            Class<E> enumType,
            E fallback) {

        E field = resolveField(sortBy, enumType, fallback);
        boolean ascending = resolveDirection(order, enumType);
        return new SortSpec(field.column(), ascending);
    }

    private static <E extends Enum<E> & SortableColumn> E resolveField(
            String sortBy,
            Class<E> enumType,
            E fallback) {

        if (sortBy == null || sortBy.isBlank()) {
            if (fallback == null) {
                throw new BusinessException(
                        ErrorCode.INTERNAL_ERROR,
                        "no default sort field configured for " + enumType.getSimpleName());
            }
            return fallback;
        }

        String normalized = sortBy.trim();
        for (E candidate : enumType.getEnumConstants()) {
            // 大小写不敏感：前端习惯传 created_at，也常有人传 createdAt 之外的写法，
            // 统一按枚举名比较后仍然是"命中白名单里的某一项"，不会放宽安全性。
            if (candidate.name().equalsIgnoreCase(normalized)) {
                return candidate;
            }
        }

        throw new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                "unsupported sortBy: " + sortBy + ", allowed: " + allowedFields(enumType));
    }

    private static <E extends Enum<E> & SortableColumn> boolean resolveDirection(
            String order,
            Class<E> enumType) {

        if (order == null || order.isBlank()) {
            // 默认降序：列表页的默认诉求永远是"最新/最新的在前"
            return false;
        }
        String normalized = order.trim().toLowerCase();
        if (ASC.equals(normalized)) {
            return true;
        }
        if (DESC.equals(normalized)) {
            return false;
        }
        throw new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                "unsupported order: " + order + ", allowed: asc, desc");
    }

    private static <E extends Enum<E>> String allowedFields(Class<E> enumType) {
        return Arrays.stream(enumType.getEnumConstants())
                .map(Enum::name)
                .collect(Collectors.joining(", "));
    }
}
