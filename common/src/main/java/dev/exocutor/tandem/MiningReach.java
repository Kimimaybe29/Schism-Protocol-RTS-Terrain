package dev.exocutor.tandem;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/** Queries the first exposed part of the exact target's real outline within native reach. */
public final class MiningReach {
    private static final double[] PARTS = {.5, .16, .84};
    private static final int MAX_BOXES = 8;

    public record Aim(Vec3 point, BlockHitResult hit) {}

    private MiningReach() {}

    public static Aim find(ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos target) {
        double reach = player.blockInteractionRange();
        if (!Double.isFinite(reach) || reach <= 0 || !ChunkResidency.loaded(level, target)
                || !ChunkResidency.loaded(level, BlockPos.containing(eye))
                || new AABB(target).distanceToSqr(eye) >= reach*reach) return null;
        var shape = level.getBlockState(target).getShape(level, target, CollisionContext.of(player));
        if (shape.isEmpty()) return null;
        var boxes = shape.toAabbs();
        int tested = 0;
        for (var local : boxes) {
            if (++tested > MAX_BOXES) break;
            var box = local.move(target.getX(), target.getY(), target.getZ());
            if (box.distanceToSqr(eye) >= reach*reach) continue;
            // Center first, then try the exposed side/upper portions of this shape. Thin blocks
            // use their own outline, not y+.5 or a guessed face based on the tactical camera.
            for (double y : PARTS) for (double x : PARTS) for (double z : PARTS) {
                var point = new Vec3(Mth.lerp(x, box.minX, box.maxX), Mth.lerp(y, box.minY, box.maxY),
                    Mth.lerp(z, box.minZ, box.maxZ));
                var ray = point.subtract(eye);
                double span = ray.length();
                if (span < 1.0e-7) continue;
                var end = span > reach ? eye.add(ray.scale(reach/span)) : point;
                var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target) && !hit.isInside()
                        && eye.distanceToSqr(hit.getLocation()) <= reach*reach
                        && ChunkResidency.coversRay(level, eye, hit.getLocation())) return new Aim(point, hit);
            }
        }
        return null;
    }
}
