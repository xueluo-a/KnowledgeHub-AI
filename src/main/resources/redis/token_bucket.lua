-- 令牌桶（token bucket）原子实现。
--
-- 为什么是令牌桶而不是固定窗口计数：
--   固定窗口的实现是 INCR + EXPIRE，两行就够，但它有两个真实缺陷：
--     1) 临界点双倍突发：窗口 1 分钟、上限 60 时，用户可以在 12:00:59 打 60 次、
--        12:01:00 再打 60 次，两秒内 120 次全部通过。
--     2) 无法表达"允许多大突发"。本项目问答接口的瓶颈是模型延迟（秒级），
--        用户连点三次是正常行为（改了个字重问），固定窗口会把他拦在第二次。
--   令牌桶用两个数字（当前令牌数、上次补充时间）同时表达"容量"与"速率"，
--   内存是 O(1)，允许不超过 capacity 的突发。这也是 Nginx limit_req、
--   Guava RateLimiter 用的模型。
--   另外两种常见方案及其代价：
--     滑动窗口日志：每个请求存一条时间戳，精确但内存 O(请求数)，
--       单用户刷 10 万次就是 10 万条 zset 成员，Redis 内存会先于业务崩。
--     漏桶：强制恒定输出速率，会平滑掉突发——适合"下游只接受固定 QPS"的场景
--       （比如调第三方 API），用在面向用户的接口上会让用户莫名排队等待。
--
-- KEYS[1] 桶的 key
-- ARGV[1] capacity         桶容量（允许的最大突发次数）
-- ARGV[2] refillPerSecond  每秒补充的令牌数（长期速率上限）
-- ARGV[3] cost             本次要消耗的令牌数（本项目固定 1）
-- ARGV[4] ttlMillis        key 过期时间
--
-- 返回 {allowed, remaining, retryAfterMillis}
--   allowed           1 放行 / 0 拒绝
--   remaining         扣减后的剩余令牌（向下取整，用于响应头，不是精确值）
--   retryAfterMillis  被拒绝时"再等多久能过"的毫秒数，放行时为 0

local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local refillPerSecond = tonumber(ARGV[2])
local cost = tonumber(ARGV[3])
local ttlMillis = tonumber(ARGV[4])

-- 用 Redis 服务端的 TIME 而不是应用传入的毫秒时间戳：
--   多实例部署时各机器时钟必然有偏差（NTP 同步也只在几十毫秒内收敛）。
--   如果每台机器都用自己的本地时间补充令牌，同一个桶会被"每台机器各补一次"，
--   实际放行速率变成 N 倍（N = 实例数）——限流在扩容后自动失效，
--   而且这种失效只在多实例时才出现，单机测试完全测不出来。
local now = redis.call('TIME')
local nowMillis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)

local bucket = redis.call('HMGET', key, 'tokens', 'ts')
local tokens = tonumber(bucket[1])
local lastMillis = tonumber(bucket[2])

if tokens == nil or lastMillis == nil then
  -- 首次访问（或 key 刚过期）：满桶开始，让新用户的第一个请求永远不会被拦。
  tokens = capacity
  lastMillis = nowMillis
end

local elapsed = nowMillis - lastMillis
if elapsed > 0 then
  -- 按流逝时间线性补充，但不超过容量上限——这正是"桶会漏满但不会溢出"的含义。
  tokens = math.min(capacity, tokens + elapsed * refillPerSecond / 1000)
end

local allowed = 0
local retryAfterMillis = 0

if tokens >= cost then
  tokens = tokens - cost
  allowed = 1
else
  -- 差多少令牌、按补充速率要等多久。用 math.ceil 向上取整：
  -- 向下取整会让客户端"按提示重试"时仍然差一点点，连续撞两次限流。
  local missing = cost - tokens
  retryAfterMillis = math.ceil(missing / refillPerSecond * 1000)
end

-- 必须 tostring：Lua 数字直接作为 HSET 的值写进 Redis 时会被截断成整数，
-- 令牌的小数部分（每秒 0.1 个令牌时它长期是小数）会在每次读写中丢掉，
-- 结果长期速率显著低于配置值——表现为"限流比配置的更严"，很难联想到截断。
redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(nowMillis))

-- 每次访问都重置 TTL：桶的生命周期是"最后一次请求 + ttl"，
-- 空闲用户的 key 会自动消失，限流状态的内存占用与活跃用户数成正比，
-- 而不是与注册用户总数成正比。ts 字段只记录上次请求时间，TTL 由 Redis 自己管，
-- 所以不需要在脚本里判断"现在该不该过期"。
redis.call('PEXPIRE', key, ttlMillis)

-- 返回值的每个元素都必须是整数或字符串：Redis 会把 Lua 表中的浮点数
-- 截断成 64 位整数，混着小数返回会让 Java 侧拿到与预期不同的数字。
return {allowed, math.floor(tokens), math.ceil(retryAfterMillis)}
