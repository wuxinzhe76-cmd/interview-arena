package com.charles.interview.arena.memory.schedule;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 每日复习提醒调度（第一期不做 WebSocket 强制跳转，站内红点提醒）
 * <p>
 * 用户设定每日复习时间 → Redis ZSet mem:review:schedule（score=下次提醒时间戳）。
 * 每分钟扫描到期用户 → 置位站内提醒标记（TTL 24h）→ 重排明天同一时刻。
 */
@Slf4j
@Configuration
@EnableScheduling
@RequiredArgsConstructor
public class ReviewReminderScheduler {

    private final StringRedisTemplate redis;

    public static final String SCHEDULE_ZSET = "mem:review:schedule";
    public static final String CONFIG_KEY = "mem:schedule:config:%d";
    public static final String REMINDER_KEY = "mem:reminder:%d";

    /** 用户配置每日复习时间（HH:mm），写入配置 + ZSet 排期 */
    public void configure(Long userId, String dailyTime) {
        LocalTime time = LocalTime.parse(dailyTime);
        redis.opsForHash().put(CONFIG_KEY.formatted(userId), "dailyTime", dailyTime);
        redis.opsForZSet().add(SCHEDULE_ZSET, userId.toString(), nextOccurrenceEpochMilli(time));
        log.info("复习提醒配置: userId={}, dailyTime={}", userId, dailyTime);
    }

    /** 每分钟扫描到期用户，置位提醒标记并重排下一天 */
    @Scheduled(fixedDelay = 60_000)
    public void scanDueSchedules() {
        long now = System.currentTimeMillis();
        Set<String> dueUsers = redis.opsForZSet().rangeByScore(SCHEDULE_ZSET, 0, now);
        if (dueUsers == null || dueUsers.isEmpty()) {
            return;
        }
        for (String member : dueUsers) {
            Long userId = Long.parseLong(member);
            Object dailyTime = redis.opsForHash().get(CONFIG_KEY.formatted(userId), "dailyTime");
            if (dailyTime == null) {
                redis.opsForZSet().remove(SCHEDULE_ZSET, member);
                continue;
            }
            redis.opsForValue().set(REMINDER_KEY.formatted(userId), "1", Duration.ofHours(24));
            long next = nextOccurrenceEpochMilli(LocalTime.parse(dailyTime.toString()));
            redis.opsForZSet().add(SCHEDULE_ZSET, member, next);
            log.info("复习提醒已置位: userId={}, 下次={}", userId, dailyTime);
        }
    }

    /** 下一个 HH:mm 时刻的毫秒时间戳（今天已过则排明天） */
    static long nextOccurrenceEpochMilli(LocalTime time) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime next = now.toLocalDate().atTime(time);
        if (!next.isAfter(now)) {
            next = next.plusDays(1);
        }
        return next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
