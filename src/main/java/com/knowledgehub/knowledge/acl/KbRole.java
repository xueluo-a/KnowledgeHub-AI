package com.knowledgehub.knowledge.acl;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

/**
 * 第二层 ACL：用户在某个知识库内的角色。
 *
 * 用枚举 + level 比较，而不是用字符串互相比对：
 *   - 字符串比较要写一堆 if ("OWNER".equals(role) || "EDITOR".equals(role))，加一个角色就要改一片；
 *   - 枚举带序号，"至少需要 EDITOR" 就是一个 >= 判断，新增角色只改一处。
 *
 * level 数值故意留出间隔（1/2/3），将来插入新角色（比如 READER/AUDITOR）不影响既有比较。
 */
public enum KbRole {

    VIEWER(1),
    EDITOR(2),
    OWNER(3);

    private final int level;

    KbRole(int level) {
        this.level = level;
    }

    /**
     * 当前角色是否至少达到 required 的权限。
     */
    public boolean atLeast(KbRole required) {
        return this.level >= required.level;
    }

    /**
     * 从数据库里的字符串转枚举。
     *
     * 库里出现未知值说明数据被绕过应用层写坏了，属于系统内部错误，
     * 因此抛 INTERNAL_ERROR（对外只说"服务器内部错误"），真实原因只进日志。
     */
    public static KbRole fromValue(String value) {
        for (KbRole role : values()) {
            if (role.name().equals(value)) {
                return role;
            }
        }
        throw new BusinessException(
                ErrorCode.INTERNAL_ERROR,
                "unknown kb member_role in database: " + value);
    }
}
