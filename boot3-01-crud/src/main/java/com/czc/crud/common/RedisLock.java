package com.czc.crud.common;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 手写分布式锁。
 * 加锁：SET key token NX EX ttl，一条命令原子完成。
 * 解锁：Lua 脚本比对 token 再删除，避免误删别人的锁。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisLock {

    private static final String UNLOCK_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('del', KEYS[1]) "
                    + "else return 0 end";

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT =
            new DefaultRedisScript<>(UNLOCK_LUA, Long.class);

    private final StringRedisTemplate redisTemplate;

    /**
     * 尝试加锁。
     *
     * @return 成功返回持有者 token（解锁时必须带上），失败返回 null
     */
    public String tryLock(String key, long ttlSeconds) {
        String token = UUID.randomUUID().toString();
        Boolean ok = redisTemplate.opsForValue()
                .setIfAbsent(key, token, Duration.ofSeconds(ttlSeconds));
        if (Boolean.TRUE.equals(ok)) {
            log.info("加锁成功 key={} ttl={}s", key, ttlSeconds);
            return token;
        }
        return null;
    }

    /**
     * 解锁。token 对不上说明锁已过期并被别人持有，此时不动它。
     */
    public boolean unlock(String key, String token) {
        if (token == null) {
            return false;
        }
        Long r = redisTemplate.execute(UNLOCK_SCRIPT, List.of(key), token);
        boolean ok = r != null && r > 0L;
        if (!ok) {
            log.warn("解锁未生效，锁已不归自己 key={}", key);
        }
        return ok;
    }
}
