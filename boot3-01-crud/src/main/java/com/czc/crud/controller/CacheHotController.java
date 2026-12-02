package com.czc.crud.controller;

import com.czc.crud.common.RedisLock;
import com.czc.crud.common.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;

/**
 * 缓存击穿实验田。
 * /hot       无锁版：命中返回，未命中直接回源（击穿现场）
 * /hot-safe  互斥重建版：未命中先抢分布式锁，抢到的回源，没抢到的等一等再读缓存
 *
 * 为了把窗口放大到肉眼可见，回源方法故意睡 200ms。
 */
@Slf4j
@RestController
@RequestMapping("/api/cache")
@RequiredArgsConstructor
public class CacheHotController {

    private static final String KEY_PREFIX = "cache:hot:";
    private static final String LOCK_PREFIX = "lock:hot:";
    private static final long TTL_SECONDS = 30;
    private static final long SLOW_MS = 200;

    private final StringRedisTemplate redisTemplate;
    private final RedisLock redisLock;

    @GetMapping("/hot")
    public Result<Map<String, Object>> hot(@RequestParam(defaultValue = "1") long id) {
        String key = KEY_PREFIX + id;

        String cached = redisTemplate.opsForValue().get(key);
        if (cached != null) {
            return Result.ok(Map.<String, Object>of("source", "cache", "value", cached));
        }

        String value = queryFromDb(id);
        redisTemplate.opsForValue().set(key, value, Duration.ofSeconds(TTL_SECONDS));
        return Result.ok(Map.<String, Object>of("source", "db", "value", value));
    }

    @GetMapping("/hot-safe")
    public Result<Map<String, Object>> hotSafe(@RequestParam(defaultValue = "1") long id)
            throws InterruptedException {
        String key = KEY_PREFIX + id;

        String cached = redisTemplate.opsForValue().get(key);
        if (cached != null) {
            return Result.ok(Map.<String, Object>of("source", "cache", "value", cached));
        }

        String token = redisLock.tryLock(LOCK_PREFIX + id, 20);
        if (token == null) {
            for (int i = 0; i < 10; i++) {
                Thread.sleep(50);
                String v = redisTemplate.opsForValue().get(key);
                if (v != null) {
                    return Result.ok(Map.<String, Object>of("source", "cache-after-wait", "value", v));
                }
            }
            String value = queryFromDb(id);
            return Result.ok(Map.<String, Object>of("source", "db-fallback", "value", value));
        }

        try {
            String again = redisTemplate.opsForValue().get(key);
            if (again != null) {
                return Result.ok(Map.<String, Object>of("source", "cache-double-check", "value", again));
            }
            String value = queryFromDb(id);
            redisTemplate.opsForValue().set(key, value, Duration.ofSeconds(TTL_SECONDS));
            return Result.ok(Map.<String, Object>of("source", "db", "value", value));
        } finally {
            redisLock.unlock(LOCK_PREFIX + id, token);
        }
    }

    private String queryFromDb(long id) {
        try {
            Thread.sleep(SLOW_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.info("[回源] id={} thread={}", id, Thread.currentThread().getName());
        return "course-" + id + "-" + System.currentTimeMillis();
    }
}
