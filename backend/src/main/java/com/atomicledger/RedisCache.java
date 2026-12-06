package com.atomicledger;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
class RedisCache {
    private static final Logger log = LoggerFactory.getLogger(RedisCache.class);
    private final StringRedisTemplate redis;

    RedisCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    String get(String key) {
        return redis.opsForValue().get(key);
    }

    void put(String key, String value, Duration ttl) {
        redis.opsForValue().set(key, value, ttl);
    }

    String getIfAvailable(String key) {
        try {
            return get(key);
        } catch (DataAccessException exception) {
            log.debug("Redis read unavailable", exception);
            return null;
        }
    }

    void putIfAvailable(String key, String value, Duration ttl) {
        try {
            put(key, value, ttl);
        } catch (DataAccessException exception) {
            log.debug("Redis write unavailable", exception);
        }
    }

    String cacheSnapshot(String key, String value, Duration ttl) {
        try {
            if (Boolean.FALSE.equals(redis.opsForValue().setIfAbsent(key, value, ttl))) {
                String existing = get(key);
                if (existing != null) {
                    return existing;
                }
            }
        } catch (DataAccessException exception) {
            log.debug("Redis snapshot unavailable", exception);
        }
        return value;
    }
}
