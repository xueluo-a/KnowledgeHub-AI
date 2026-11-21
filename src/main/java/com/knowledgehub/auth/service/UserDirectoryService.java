package com.knowledgehub.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.knowledgehub.auth.dto.UserBriefView;
import com.knowledgehub.auth.entity.User;
import com.knowledgehub.auth.mapper.UserMapper;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 用户目录：按关键字找人的只读查询。
 *
 * 为什么单独一个 Service，而不是塞进 AuthService：
 *   AuthService 负责"证明你是谁"（注册、登录、刷新、登出），
 *   这里负责"把别人找出来"。两者的调用者与失败语义完全不同——
 *   登录失败要 401，找不到人只是"搜索结果为空"。混在一起会让
 *   认证路径上的每个判断都要多考虑一种与认证无关的失败。
 *
 * 为什么返回精简视图而不是分页对象：
 *   UI 上它是一个"输入框联想下拉"，一屏最多看十条，没有翻页这个概念。
 *   返回 PageResult 会诱导调用方去做分页控件，而联想下拉翻页没有意义。
 *   上限在服务端硬截断（MAX_LIMIT），调用方传多大都不越界。
 */
@Service
public class UserDirectoryService {

    /**
     * 单次搜索最多返回 20 条。
     *
     * 为什么必须要有上限：这是一个"任何登录用户都能调"的接口，
     * 没有上限就等于提供了一次"导出全组织用户名"的能力。
     * 20 条足够覆盖联想下拉的可视范围，同时让批量枚举变得没有意义。
     */
    private static final int MAX_LIMIT = 20;

    /** 不传 limit 时给 10：一屏能看完，又不会因为太多而失去"精确搜索"的引导。 */
    private static final int DEFAULT_LIMIT = 10;

    /** users.status：1-正常 0-禁用，与 V2 建表脚本和 User 实体注释一致。 */
    private static final int STATUS_ACTIVE = 1;

    private final UserMapper userMapper;

    public UserDirectoryService(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /**
     * 按关键字模糊匹配用户名与显示名，只返回启用状态的用户。
     *
     * 关键字为空时返回前 N 个启用用户，而不是空列表：
     *   前端下拉框第一次展开时用户还没输入任何字，返回空会让人以为"系统里没人"。
     *   单组织场景下用户目录本就不是敏感资源，给一小批候选反而更好用；
     *   真正的批量导出能力仍被 MAX_LIMIT 挡着。
     *
     * 为什么不返回 status 为禁用的用户：
     *   加进来的人登录不了，等于给知识库挂了一个永远不会工作的成员。
     *   这比"搜不到某个同事"更让人困惑。
     */
    public List<UserBriefView> search(String keyword, Integer limit) {
        Page<User> page = new Page<>(1, normalizeLimit(limit));
        // 联想下拉不需要总数：多一次 COUNT(*) 只是白花一次全表统计
        page.setSearchCount(false);

        LambdaQueryWrapper<User> wrapper = Wrappers.<User>lambdaQuery()
                .eq(User::getStatus, STATUS_ACTIVE);

        String trimmed = keyword == null ? "" : keyword.trim();
        if (!trimmed.isEmpty()) {
            // 用 and(...) 包一层，保证是 "status = 1 AND (username LIKE ... OR display_name LIKE ...)"。
            // 直接链式 or() 而不包一层，会变成 "status = 1 AND username LIKE ... OR display_name LIKE ..."，
            // 由于 AND 优先级高于 OR，后半段的 OR 会把 status 条件整个短路掉，
            // 于是已禁用用户也会出现在结果里——这是 MyBatis-Plus 最常见的括号陷阱。
            wrapper.and(w -> w.like(User::getUsername, trimmed)
                    .or()
                    .like(User::getDisplayName, trimmed));
        }
        wrapper.orderByAsc(User::getId);

        return userMapper.selectPage(page, wrapper).getRecords().stream()
                .map(UserBriefView::from)
                .toList();
    }

    /**
     * limit 归一化：null / 0 / 负数回落默认值，超过上限截断。
     *
     * 与 PageQuery 的 size 一样选择"静默截断"而不是报错：
     * 这是无害参数，截断后功能仍正确（少几条候选），报错只会让联想框整个不可用。
     */
    private static int normalizeLimit(Integer limit) {
        if (limit == null || limit < 1) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
