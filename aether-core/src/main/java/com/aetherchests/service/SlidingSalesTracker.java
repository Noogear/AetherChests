package com.aetherchests.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

/**
 * Zero-GC fixed-size ring buffer tracking recent sales revenue and sold item counts
 * for a single backing chest over a configurable sliding time window (default 10 minutes).
 */
public final class SlidingSalesTracker {

    public static final int BUCKET_COUNT = 60;
    public static final long REVENUE_SCALE = 10_000L;
    private static final BigDecimal SCALE_DECIMAL = BigDecimal.valueOf(REVENUE_SCALE);
    private static final BigDecimal MAX_SAFE_DECIMAL = BigDecimal.valueOf(Long.MAX_VALUE / (BUCKET_COUNT * 2L));

    private final long[] epochs = new long[BUCKET_COUNT];
    private final long[] revenueScaled = new long[BUCKET_COUNT];
    private final long[] itemCounts = new long[BUCKET_COUNT];

    private long bucketDurationMs = -1L;

    public synchronized void record(long nowMs, long windowMillis, int soldItems, BigDecimal revenue) {
        if (soldItems <= 0 || revenue == null || revenue.signum() <= 0) {
            return;
        }
        long bucketMs = computeBucketDurationMs(windowMillis);
        if (this.bucketDurationMs != bucketMs) {
            Arrays.fill(epochs, 0L);
            Arrays.fill(revenueScaled, 0L);
            Arrays.fill(itemCounts, 0L);
            this.bucketDurationMs = bucketMs;
        }

        long epoch = Math.floorDiv(nowMs, bucketMs);
        int idx = (int) Math.floorMod(epoch, BUCKET_COUNT);
        if (epochs[idx] != epoch) {
            epochs[idx] = epoch;
            revenueScaled[idx] = 0L;
            itemCounts[idx] = 0L;
        }
        revenueScaled[idx] = saturatingAdd(revenueScaled[idx], toScaledRevenue(revenue));
        itemCounts[idx] = saturatingAdd(itemCounts[idx], soldItems);
    }

    /**
     * Queries the active sliding window into {@code out[0] = scaledRevenue}, {@code out[1] = itemCount}
     * without allocating any result objects.
     */
    public synchronized void queryWindow(long nowMs, long windowMillis, long[] out) {
        long bucketMs = computeBucketDurationMs(windowMillis);
        if (this.bucketDurationMs <= 0L || this.bucketDurationMs != bucketMs) {
            out[0] = 0L;
            out[1] = 0L;
            return;
        }
        long currentEpoch = Math.floorDiv(nowMs, bucketMs);
        long minEpoch = currentEpoch - BUCKET_COUNT + 1L;
        long totalRevenue = 0L;
        long totalItems = 0L;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            long e = epochs[i];
            if (e >= minEpoch && e <= currentEpoch) {
                totalRevenue = saturatingAdd(totalRevenue, revenueScaled[i]);
                totalItems = saturatingAdd(totalItems, itemCounts[i]);
            }
        }
        out[0] = totalRevenue;
        out[1] = totalItems;
    }

    public static BigDecimal fromScaledRevenue(long scaled) {
        if (scaled <= 0L) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(scaled, 4);
    }

    public static long toScaledRevenue(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            return 0L;
        }
        BigDecimal scaled = value.multiply(SCALE_DECIMAL).setScale(0, RoundingMode.HALF_UP);
        if (scaled.compareTo(MAX_SAFE_DECIMAL) >= 0) {
            return Long.MAX_VALUE / (BUCKET_COUNT * 2L);
        }
        return Math.max(0L, scaled.longValue());
    }

    private static long computeBucketDurationMs(long windowMillis) {
        return Math.max(1_000L, windowMillis / BUCKET_COUNT);
    }

    private static long saturatingAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0L) {
            return Long.MAX_VALUE;
        }
        return r;
    }
}
