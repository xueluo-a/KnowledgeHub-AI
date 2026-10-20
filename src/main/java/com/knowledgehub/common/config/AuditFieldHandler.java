package com.knowledgehub.common.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * created_at / updated_at 的自动填充。
 *
 * 为什么用 MetaObjectHandler 而不是数据库的 DEFAULT / ON UPDATE：
 *   1) 数据库默认值只能覆盖"没写这个字段"的情况，业务里一旦手滑显式传了 null 就绕过去了；
 *   2) ON UPDATE CURRENT_TIMESTAMP 用的是数据库服务器时区，而 V1 约定时间字段一律存 UTC，
 *      一旦服务器时区不是 UTC，created_at 与 updated_at 就会是两个时区的值混在一列里；
 *   3) 填充逻辑收敛在一处，实体只要标 @TableField(fill = ...) 就自动生效。
 *
 * 为什么用 LocalDateTime.now(ZoneOffset.UTC) 而不是 LocalDateTime.now()：
 *   后者取 JVM 默认时区（你机器上是 +08:00），写进库的"UTC 列"其实是北京时间，
 *   等到别的时区读出来就整体偏移 8 小时。这类 bug 本地测不出来，上线跨时区才炸。
 *
 * strictInsertFill / strictUpdateFill 的 strict 含义：
 *   只对声明了对应 fill 策略的字段生效，实体里没标的字段不会被误填。
 */
@Component
public class AuditFieldHandler implements MetaObjectHandler {

    @Override
    public void insertFill(MetaObject metaObject) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        strictInsertFill(metaObject, "createdAt", LocalDateTime.class, now);
        strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, now);
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        strictUpdateFill(metaObject, "updatedAt", LocalDateTime.class,
                LocalDateTime.now(ZoneOffset.UTC));
    }
}
