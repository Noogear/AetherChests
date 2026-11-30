package com.aether.chests.platform;

/**
 * Pure Bukkit/Paper axis-aligned suction bounds, decoupled from NMS {@code AABB}.
 */
public record SuctionBounds(
        boolean chunkMode,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
) {
    public boolean isNormalSpan(double maxHorizontalSpan) {
        return (maxX - minX) <= maxHorizontalSpan && (maxZ - minZ) <= maxHorizontalSpan;
    }

    public boolean isNormalSpan(double maxHorizontalSpan, double maxVerticalSpan) {
        return (maxX - minX) <= maxHorizontalSpan
                && (maxZ - minZ) <= maxHorizontalSpan
                && (maxY - minY) <= maxVerticalSpan;
    }

    public static boolean canMergeVertically(
            double bandMinY,
            double bandMaxY,
            SuctionBounds next,
            double maxBandSpan,
            double maxBandGap
    ) {
        if ((next.minY - bandMaxY) > maxBandGap) {
            return false;
        }
        double mergedMinY = Math.min(bandMinY, next.minY);
        double mergedMaxY = Math.max(bandMaxY, next.maxY);
        return (mergedMaxY - mergedMinY) <= maxBandSpan;
    }

    public static double distanceSquaredToBlockCenter(
            double itemX,
            double itemY,
            double itemZ,
            double centerX,
            double centerY,
            double centerZ
    ) {
        double dx = itemX - centerX;
        double dy = itemY - centerY;
        double dz = itemZ - centerZ;
        return dx * dx + dy * dy + dz * dz;
    }

    public static boolean hasNearestPrecedence(
            double distSqA,
            double centerAX,
            double centerAY,
            double centerAZ,
            double distSqB,
            double centerBX,
            double centerBY,
            double centerBZ
    ) {
        if (distSqA != distSqB) {
            return distSqA < distSqB;
        }
        if (centerAY != centerBY) {
            return centerAY < centerBY;
        }
        if (centerAX != centerBX) {
            return centerAX < centerBX;
        }
        return centerAZ < centerBZ;
    }

    public boolean contains(double x, double y, double z) {
        if (chunkMode) {
            return x >= minX && x < maxX
                    && z >= minZ && z < maxZ
                    && y >= minY && y <= maxY;
        }
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }
}
