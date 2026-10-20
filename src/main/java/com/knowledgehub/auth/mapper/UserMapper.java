package com.knowledgehub.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.auth.entity.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * users 表数据访问。
 *
 * 一半用 BaseMapper 自带方法（selectById / insert / updateById），
 * 一半用 XML 手写 SQL（selectByUsername）——两者可以混用，
 * 目的是让"复杂 SQL 完全可控"这件事在项目里有真实落点，而不是全靠框架生成。
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {

    /**
     * 按用户名精确查询。
     *
     * 为什么不用 LambdaQueryWrapper 拼：登录是最高频的路径，
     * 这条 SQL 会长期长在慢查询监控里，手写在 XML 里改动最小、也方便 DBA 直接读。
     *
     * 为什么入参必须是"已经小写化"的用户名：库里的 username 统一小写，
     * MySQL 默认排序规则不区分大小写、H2 区分——不归一化就会出现
     * "生产能登录、测试登不上"这种最难查的环境差异。
     */
    User selectByUsername(@Param("username") String username);
}
