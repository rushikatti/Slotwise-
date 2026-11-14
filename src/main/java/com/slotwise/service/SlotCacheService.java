package com.slotwise.service;

import com.slotwise.dto.SlotResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;


import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;

@Slf4j
@Service
@RequiredArgsConstructor
public class SlotCacheService {

    private static final Duration TTL = Duration.ofSeconds(60);

    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;

    // e.g. slots:1:1:2026-11-03  (tenant : resource : date)
    public static String key(Long tenantId, Long resourceId, LocalDate date) {
        return "slots:" + tenantId + ":" + resourceId + ":" + date;
    }

    public Optional<List<SlotResponse>> get(String key) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null) {
                return Optional.empty();          // cache miss
            }
            return Optional.of(List.of(jsonMapper.readValue(json, SlotResponse[].class)));
        } catch (RuntimeException e) {
            log.warn("Slot cache read failed for {}: {}", key, e.toString());
            return Optional.empty();              // treat any problem as a miss
        }
    }

    public void put(String key, List<SlotResponse> slots) {
        try {
            redis.opsForValue().set(key, jsonMapper.writeValueAsString(slots), TTL);
        } catch (RuntimeException e) {
            log.warn("Slot cache write failed for {}: {}", key, e.toString());
        }
    }

    // used in the next step (eviction)
    public void evict(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException e) {
            log.warn("Slot cache evict failed for {}: {}", key, e.toString());
        }
    }

        // deletes the keys only after the surrounding transaction commits;
    // if there is no transaction, deletes immediately
    public void evictAfterCommit(Collection<String> keys) {
        List<String> copy = List.copyOf(keys);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    copy.forEach(SlotCacheService.this::evict);
                }
            });
        } else {
            copy.forEach(this::evict);
        }
    }
}