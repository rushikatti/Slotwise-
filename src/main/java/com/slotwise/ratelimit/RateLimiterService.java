package com.slotwise.ratelimit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class RateLimiterService {

    // Runs atomically inside Redis: refill the bucket for the elapsed time, then try to take 1 token.
    private static final String TOKEN_BUCKET_LUA = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local refillPerMs = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])
            local data = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(data[1])
            local ts = tonumber(data[2])
            if tokens == nil then
              tokens = capacity
              ts = now
            end
            local elapsed = math.max(0, now - ts)
            tokens = math.min(capacity, tokens + elapsed * refillPerMs)
            local allowed = 0
            if tokens >= 1 then
              tokens = tokens - 1
              allowed = 1
            end
            redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(now))
            redis.call('PEXPIRE', key, math.ceil(capacity / refillPerMs) + 1000)
            return allowed
            """;

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> script;
    private final int capacity;
    private final int refillPerMinute;

    public RateLimiterService(StringRedisTemplate redis,
                              @Value("${ratelimit.booking.capacity:5}") int capacity,
                              @Value("${ratelimit.booking.refill-per-minute:5}") int refillPerMinute) {
        this.redis = redis;
        this.capacity = capacity;
        this.refillPerMinute = refillPerMinute;
        this.script = new DefaultRedisScript<>();
        this.script.setScriptText(TOKEN_BUCKET_LUA);
        this.script.setResultType(Long.class);
    }

    // throws TooManyRequestsException when this user has no tokens left
    public void checkBooking(Long userId) {
        String key = "ratelimit:booking:" + userId;
        double refillPerMs = refillPerMinute / 60000.0;
        try {
            Long allowed = redis.execute(script, List.of(key),
                    String.valueOf(capacity),
                    String.valueOf(refillPerMs),
                    String.valueOf(System.currentTimeMillis()));
            if (allowed != null && allowed == 0L) {
                long retryAfter = (long) Math.ceil(60.0 / refillPerMinute);
                throw new TooManyRequestsException("Too many booking attempts, slow down", retryAfter);
            }
        } catch (TooManyRequestsException e) {
            throw e;
        } catch (RuntimeException e) {
            // fail open: a broken limiter must not take the booking feature down
            log.warn("Rate limiter unavailable, allowing request: {}", e.toString());
        }
    }
}