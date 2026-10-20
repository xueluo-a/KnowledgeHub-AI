package com.knowledgehub.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.auth.entity.UserRefreshToken;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface UserRefreshTokenMapper extends BaseMapper<UserRefreshToken> {

    /**
     * 撤销令牌：把 revoked 从 0 改成 1。
     *
     * 这个方法是「刷新令牌轮换」的并发安全闸门，所以 WHERE 里必须带 revoked = 0：
     * 两个请求同时拿同一个 refresh token 来换新令牌时，数据库只会让其中一个 UPDATE 影响 1 行，
     * 另一个影响 0 行。调用方据此判断"这个令牌已经被用掉了"，从而拒绝重放。
     *
     * 如果改成先 select 再 update（两步），两个线程都能读到 revoked=0，
     * 就会同时换出两套新令牌——这是典型的 check-then-act 竞态。
     *
     * @return 受影响行数，1 表示撤销成功，0 表示令牌不存在或已被撤销
     */
    int revokeByHash(
            @Param("tokenHash") String tokenHash,
            @Param("revokedAt") LocalDateTime revokedAt);
}
