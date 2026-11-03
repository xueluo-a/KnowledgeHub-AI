package com.knowledgehub.common.redis;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

/**
 * Redis 相关的横切配置。
 *
 * 本类刻意只做一件事：把 Lua 脚本装成 bean。没有 RedisTemplate 的自定义配置，
 * 原因如下——
 *
 * 为什么用 Boot 自动配置的 StringRedisTemplate，而不是自己 new 一个
 * RedisTemplate<Object, Object>：
 *   默认的 JDK 序列化会往 Redis 里写二进制块（\xac\xed\x00\x05t\x00...），
 *   用 redis-cli 完全读不出来，排查"缓存里到底是旧值还是新值"时只能写代码去 dump。
 *   更麻烦的是 JDK 序列化绑定类名与 serialVersionUID：改一个字段名，
 *   旧值反序列化直接失败，缓存变毒药（读一次抛一次异常，直到 TTL 到期）。
 *   String 序列化 + 上层自己 JSON 化，换来的是"redis-cli 里直接看得懂"和
 *   "字段增删只需处理 JSON 兼容"，代价是每次读写多一次序列化开销（微秒级）。
 *
 * 为什么用 Hash 存令牌桶而不是两个独立的 key：
 *   令牌数与时间戳必须一起读、一起写。分成两个 key 就出现"读到了新的令牌数、
 *   却是旧的时间戳"这种半更新状态，而 Lua 脚本里多一次 HGET 只是省了一个 key。
 *   更重要的是：一个 key 只有一次 PEXPIRE，两个 key 要维护两份 TTL，
 *   漏设一个就是永远不过期的脏数据。
 */
@Configuration
public class RedisConfig {

    /**
     * 令牌桶脚本。返回 {allowed, remaining, retryAfterMillis} 三个整数。
     *
     * 为什么必须是 Lua（而不是 Java 里先 HGET 再 HSET）：
     *   "读令牌数 → 计算补充 → 判断是否够 → 扣减 → 写回"这五步如果在应用层做，
     *   两个并发请求会读到同一个令牌数、各自判断"够"、各自扣减，
     *   结果是超发（限流形同虚设）。Redis 执行 Lua 期间是单线程原子的，
     *   整段逻辑要么全部发生、要么全不发生。
     *   替代方案是 WATCH/MULTI 乐观锁：并发冲突时要应用层重试，
     *   在高并发下限流本身变成新的失败来源——用一个会失败的保护机制去保护请求，方向反了。
     *
     * 泛型写成 RedisScript<List> 而不是 RedisScript<Long>：
     *   Lua 返回的是数组，Spring 用 List 承接，元素是 Long。
     *   声明成 Long 会在运行时抛类型转换异常（序列化器按声明类型做转换）。
     */
    @Bean
    public RedisScript<List> tokenBucketScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/token_bucket.lua"));
        script.setResultType(List.class);
        return script;
    }
}
