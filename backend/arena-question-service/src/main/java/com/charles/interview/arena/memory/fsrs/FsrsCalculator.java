package com.charles.interview.arena.memory.fsrs;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 确定性 FSRS-5 算法引擎（纯数学，0 LLM）
 * <p>
 * 职责：
 * 1. review()：单次复习后计算最新卡片状态与下次复习时间（遗忘曲线唯一驱动源）
 * 2. retrievability()：R(t,S) = (1 + FACTOR*t/S)^DECAY，任意时刻留存率
 * 3. generateCurvePoints()：给前端 ECharts 生成未来 N 天平滑遗忘曲线坐标
 * <p>
 * 评级约定：1-Again(忘了) 2-Hard(模糊) 3-Good(掌握) 4-Easy(秒答)
 * 目标留存率 0.90：S 的定义即"留存率降到 90% 所需天数"。
 */
public final class FsrsCalculator {

    /** FSRS-5 开源默认 19 维权重参数 */
    private static final double[] W = {
        0.40255, 1.18385, 3.173, 15.69105, 7.1949,
        0.5345, 1.4604, 0.0046, 1.54575, 0.1192,
        1.01925, 1.9395, 0.11, 0.29605, 2.2698,
        0.2315, 2.9898, 0.51655, 0.6621
    };

    private static final double DECAY = -0.5;
    private static final double FACTOR = 19.0 / 81.0;
    private static final double TARGET_RETENTION = 0.90;

    public record CardState(int state, double stability, double difficulty,
                            int reps, int lapses, LocalDateTime lastReviewAt) {}

    public record ScheduleResult(int state, double stability, double difficulty,
                                 int reps, int lapses, long intervalDays, LocalDateTime nextReviewAt) {}

    public record CurvePoint(int dayOffset, double retentionPercent) {}

    private FsrsCalculator() {
    }

    /**
     * 计算单次复习后的最新 FSRS 状态与下次复习时间
     *
     * @param current 当前卡片状态（首次建卡传 state=0、lastReviewAt=null）
     * @param rating  1:Again 2:Hard 3:Good 4:Easy
     * @param now     本次复习时间
     */
    public static ScheduleResult review(CardState current, int rating, LocalDateTime now) {
        if (rating < 1 || rating > 4) {
            throw new IllegalArgumentException("Rating must be between 1 and 4");
        }

        double newS;
        double newD;
        int newReps = current.reps() + 1;
        int newLapses = current.lapses();
        int newState;

        if (current.state() == 0 || current.lastReviewAt() == null) {
            // 首次进入记忆系统：S 取评级对应初始权重，D 由初始难度公式给出
            newS = Math.max(0.1, W[rating - 1]);
            newD = clampDifficulty(W[4] - Math.exp(W[5] * (rating - 1)) + 1.0);
            newState = (rating == 1) ? 1 : 2;
        } else {
            double elapsedDays = Math.max(0.0,
                    Duration.between(current.lastReviewAt(), now).toMinutes() / 1440.0);
            double r = retrievability(elapsedDays, current.stability());
            newD = nextDifficulty(current.difficulty(), rating);

            if (rating == 1) {
                // 遗忘回退：S 用遗忘公式重算，且不超过原 S（忘了只会更不熟）
                newLapses++;
                newState = 3;
                newS = W[11] * Math.pow(newD, -W[12])
                     * (Math.pow(current.stability() + 1.0, W[13]) - 1.0)
                     * Math.exp(W[14] * (1.0 - r));
                newS = Math.min(newS, current.stability());
            } else {
                // 成功回忆：S 按难度/旧稳定性/当前留存率放大，Hard 打折 Easy 加成
                newState = 2;
                double hardPenalty = (rating == 2) ? W[15] : 1.0;
                double easyBonus = (rating == 4) ? W[16] : 1.0;
                double inc = Math.exp(W[8]) * (11.0 - newD) * Math.pow(current.stability(), -W[9])
                           * (Math.exp(W[10] * (1.0 - r)) - 1.0) * hardPenalty * easyBonus;
                newS = current.stability() * (1.0 + inc);
            }
        }

        newS = Math.max(0.1, newS);
        long intervalDays = Math.max(1L, Math.round(nextInterval(newS, TARGET_RETENTION)));
        // Again 不进长间隔：6 小时后重测（当天再给一次机会）
        LocalDateTime nextReviewAt = (rating == 1) ? now.plusHours(6) : now.plusDays(intervalDays);

        return new ScheduleResult(newState, newS, newD, newReps, newLapses, intervalDays, nextReviewAt);
    }

    /** 计算经过 t 天后的记忆留存率 R(t, S) */
    public static double retrievability(double elapsedDays, double stability) {
        if (stability <= 0) return 0.0;
        return Math.pow(1.0 + FACTOR * elapsedDays / stability, DECAY);
    }

    /** 给前端 ECharts 生成未来 N 天的平滑遗忘曲线坐标（百分比，1 位小数） */
    public static List<CurvePoint> generateCurvePoints(double stability, int forecastDays) {
        List<CurvePoint> points = new ArrayList<>(forecastDays + 1);
        for (int day = 0; day <= forecastDays; day++) {
            double r = Math.round(retrievability(day, stability) * 1000.0) / 10.0;
            points.add(new CurvePoint(day, r));
        }
        return points;
    }

    /** 难度更新：线性阻尼 + 向 Easy 初始难度均值回归，防锁死极值 */
    private static double nextDifficulty(double d, int rating) {
        double d0Easy = clampDifficulty(W[4] - Math.exp(W[5] * 3.0) + 1.0);
        double deltaD = -W[6] * (rating - 3.0);
        double nextD = d + deltaD * (10.0 - d) / 9.0;
        return clampDifficulty(W[7] * d0Easy + (1.0 - W[7]) * nextD);
    }

    /** 由目标留存率反推间隔天数：I = S/FACTOR * (r^(1/DECAY) - 1) */
    private static double nextInterval(double stability, double targetRetention) {
        return (stability / FACTOR) * (Math.pow(targetRetention, 1.0 / DECAY) - 1.0);
    }

    private static double clampDifficulty(double d) {
        return Math.max(1.0, Math.min(10.0, d));
    }
}
