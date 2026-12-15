package dev.exocutor.tandem;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/** Live client data only: absent chunks must never be interpreted as the fallback air chunk. */
public final class ChunkResidency {
    private static final int MAX_RAY_CHUNKS = 64;
    private static final double MAX_COORDINATE = 30_000_100.0;
    private static final double TIE_EPSILON = 1.0e-10;

    private ChunkResidency() {}

    public static boolean loaded(ClientLevel level, int chunkX, int chunkZ) {
        // MC 26.3 ClientLevel.hasChunk always returns true. false here requests no EmptyLevelChunk.
        return level != null && level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) != null;
    }

    public static boolean loaded(ClientLevel level, BlockPos pos) {
        return loaded(level, pos.getX() >> 4, pos.getZ() >> 4);
    }

    /**
     * Conservative horizontal chunk traversal of a bounded world ray. The only ignored part is
     * the segment outside the dimension's vertical build volume, where terrain cannot exist.
     * Call on the client thread and only up to the hit point, not through whatever it obscures.
     */
    public static boolean coversRay(ClientLevel level, Vec3 from, Vec3 to) {
        if (level == null || !usable(from) || !usable(to)) return false;
        double lo = 0.0, hi = 1.0;
        double dy = to.y - from.y;
        double minY = level.getMinY(), maxYExclusive = level.getMaxY() + 1.0;
        if (dy == 0.0) {
            if (from.y < minY || from.y >= maxYExclusive) return true;
        } else {
            double t1 = (minY - from.y) / dy, t2 = (maxYExclusive - from.y) / dy;
            lo = Math.max(lo, Math.min(t1, t2));
            hi = Math.min(hi, Math.max(t1, t2));
            if (lo > hi) return true;
        }
        double fromX = Mth.lerp(lo, from.x, to.x), toX = Mth.lerp(hi, from.x, to.x);
        double fromZ = Mth.lerp(lo, from.z, to.z), toZ = Mth.lerp(hi, from.z, to.z);
        int cx = Mth.floor(fromX) >> 4, cz = Mth.floor(fromZ) >> 4;
        int endX = Mth.floor(toX) >> 4, endZ = Mth.floor(toZ) >> 4;
        int sx = Integer.compare(endX, cx), sz = Integer.compare(endZ, cz);
        double dx = toX - fromX, dz = toZ - fromZ;
        double strideX = sx == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dx);
        double strideZ = sz == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dz);
        double nextX = sx == 0 ? Double.POSITIVE_INFINITY : ((cx + (sx > 0 ? 1 : 0)) * 16.0 - fromX) / dx;
        double nextZ = sz == 0 ? Double.POSITIVE_INFINITY : ((cz + (sz > 0 ? 1 : 0)) * 16.0 - fromZ) / dz;
        for (int i = 0; i < MAX_RAY_CHUNKS; i++) {
            if (!loaded(level, cx, cz)) return false;
            if (cx == endX && cz == endZ) return true;
            if (Math.abs(nextX - nextZ) < TIE_EPSILON) {
                // A corner belongs to adjoining columns; don't treat either missing one as transparent.
                if (!loaded(level, cx + sx, cz) || !loaded(level, cx, cz + sz)) return false;
                cx += sx;
                cz += sz;
                nextX = cx == endX ? Double.POSITIVE_INFINITY : nextX + strideX;
                nextZ = cz == endZ ? Double.POSITIVE_INFINITY : nextZ + strideZ;
            } else if (nextX < nextZ) {
                cx += sx;
                nextX = cx == endX ? Double.POSITIVE_INFINITY : nextX + strideX;
            } else {
                cz += sz;
                nextZ = cz == endZ ? Double.POSITIVE_INFINITY : nextZ + strideZ;
            }
        }
        return false;
    }

    private static boolean usable(Vec3 pos) {
        return pos != null && Math.abs(pos.x) <= MAX_COORDINATE && Math.abs(pos.z) <= MAX_COORDINATE
            && Math.abs(pos.y) <= MAX_COORDINATE;
    }
}
