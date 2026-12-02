package com.czc.crud.controller;

import com.czc.crud.common.ErrorCode;
import com.czc.crud.common.RedisLock;
import com.czc.crud.common.Result;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

/**
 * 分布式锁对比实验田。
 * add       无锁，制造丢失更新
 * add-safe  手写 SETNX 锁 + 自旋等待
 * add-redisson  Redisson RLock
 */
@RestController
@RequestMapping("/api/lock")
@RequiredArgsConstructor
public class LockDemoController {

    private static final String COUNTER_KEY = "demo:counter";
    private static final String LOCK_KEY = "demo:lock:counter";
    private static final long LOCK_TTL_SECONDS = 10;
    private static final long WAIT_SECONDS = 5;
    private static final long WAIT_MILLIS = WAIT_SECONDS * 1000;

    private final StringRedisTemplate redisTemplate;
    private final RedisLock redisLock;
    private final RedissonClient redissonClient;

    @PostMapping("/counter/reset")
    public Result<Void> reset() {
        redisTemplate.opsForValue().set(COUNTER_KEY, "0");
        return Result.ok(null);
    }

    @GetMapping("/counter")
    public Result<String> current() {
        return Result.ok(redisTemplate.opsForValue().get(COUNTER_KEY));
    }

    @PostMapping("/counter/add")
    public Result<String> addUnsafe() throws InterruptedException {
        return Result.ok(incrCounter());
    }

    @PostMapping("/counter/add-safe")
    public Result<String> addSafe() throws InterruptedException {
        long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        String token = null;
        while (System.currentTimeMillis() < deadline) {
            token = redisLock.tryLock(LOCK_KEY, LOCK_TTL_SECONDS);
            if (token != null) {
                break;
            }
            Thread.sleep(20);
        }
        if (token == null) {
            return Result.fail(ErrorCode.SYSTEM_ERROR);
        }
        try {
            return Result.ok(incrCounter());
        } finally {
            redisLock.unlock(LOCK_KEY, token);
        }
    }

    @PostMapping("/counter/add-redisson")
    public Result<String> addRedisson() throws InterruptedException {
        RLock lock = redissonClient.getLock(LOCK_KEY);
        boolean got = lock.tryLock(WAIT_SECONDS, LOCK_TTL_SECONDS, TimeUnit.SECONDS);
        if (!got) {
            return Result.fail(ErrorCode.SYSTEM_ERROR);
        }
        try {
            return Result.ok(incrCounter());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 故意暴露读写窗口：先读、睡 50ms、再写。
     * 并发下多个线程读到同一个旧值，写回时互相覆盖，就是丢失更新。
     */
    private String incrCounter() throws InterruptedException {
        String v = redisTemplate.opsForValue().get(COUNTER_KEY);
        int n = (v == null) ? 0 : Integer.parseInt(v);
        Thread.sleep(50);
        int next = n + 1;
        redisTemplate.opsForValue().set(COUNTER_KEY, String.valueOf(next));
        return String.valueOf(next);
    }
}
