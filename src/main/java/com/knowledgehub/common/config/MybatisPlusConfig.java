package com.knowledgehub.common.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 全局配置。
 *
 * 为什么分页必须显式注册拦截器：MP 的 selectPage 不是自己拼 LIMIT，
 * 而是把原始 SQL 交给 SQL 解析器改写。没有这个 Bean，selectPage 会静默返回全表数据，
 * 不报错、只是"分页没生效"——这是最容易被忽略的一类线上事故。
 *
 * 为什么 DbType 写死 MYSQL：分页方言要按数据库生成不同 SQL。
 * 本项目只有一种数据库（第 8 周起测试也用 Testcontainers 起真实 MySQL 8），
 * 所以不需要按环境切换方言——切换只会在"测试与生产方言不同"时掩盖问题。
 *
 * 为什么不在这里写 @MapperScan：三个 Mapper 接口都标了 @Mapper，
 * MP 的自动配置会扫描到它们。少一个注解，就少一处"包路径写错导致 Mapper 全没注册"的坑。
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
