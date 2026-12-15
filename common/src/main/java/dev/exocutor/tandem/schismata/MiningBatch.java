package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.ChunkResidency;
import dev.exocutor.tandem.Session;
import dev.exocutor.tandem.Tandem;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Finite, read-only discovery and standing points for one explicitly requested block type. */
final class MiningBatch {
    static final int LIMIT = 6;
    private static final int SEARCH_RADIUS = 16, VERTICAL_RADIUS = 5, STAND_RADIUS = 4;
    private static final double MAX_ANCHOR_DISTANCE_SQR = 20 * 20;
    private static final double MAX_ACTOR_DISTANCE_SQR = 32 * 32;

    enum TargetState { KNOWN, UNKNOWN, ABSENT, CHANGED, PROTECTED }
    private record Ranked(BlockPos pos, double score) {}

    private MiningBatch() {}

    static List<BlockPos> sample(UUID id, Identifier kind, BlockPos anchor, Set<BlockPos> reserved) {
        var s = actor(id);
        if (s == null || s.player.isSpectator() || s.player.hasInfiniteMaterials()) return List.of();
        var level = s.level;
        var from = s.player.blockPosition();
        if (!ChunkResidency.loaded(level, from)) return List.of();
        boolean useAnchor = anchor != null && from.distSqr(anchor) <= MAX_ANCHOR_DISTANCE_SQR
            && ChunkResidency.loaded(level, anchor);
        var center = useAnchor ? anchor : from;
        var found = new ArrayList<Ranked>();
        var pos = new BlockPos.MutableBlockPos();
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                if (dx*dx + dz*dz > SEARCH_RADIUS*SEARCH_RADIUS) continue;
                int x = center.getX()+dx, z = center.getZ()+dz;
                if (!ChunkResidency.loaded(level, x >> 4, z >> 4)) continue;
                for (int dy = -VERTICAL_RADIUS; dy <= VERTICAL_RADIUS; dy++) {
                    pos.set(x, center.getY()+dy, z);
                    double playerDistance = pos.distSqr(from);
                    if (playerDistance > MAX_ACTOR_DISTANCE_SQR || reserved.contains(pos)) continue;
                    if (state(level, pos, kind) != TargetState.KNOWN || !exposed(level, pos)) continue;
                    // An explicitly sampled block gets first priority; otherwise walk to nearer targets first.
                    double score = useAnchor && pos.equals(anchor) ? -1 : playerDistance + .25 * pos.distSqr(center);
                    found.add(new Ranked(pos.immutable(), score));
                }
            }
        }
        return found.stream().sorted(ranking()).limit(LIMIT).map(Ranked::pos).toList();
    }

    static TargetState targetState(UUID id, BlockPos target, Identifier kind) {
        var s = actor(id);
        return s == null ? TargetState.UNKNOWN : state(s.level, target, kind);
    }

    static boolean visibleFromActor(UUID id, BlockPos target) {
        var s = actor(id);
        return s != null && canStrike(s, s.player.getEyePosition(), target);
    }

    static BlockPos stance(UUID id, BlockPos target, Set<BlockPos> tried) {
        var s = actor(id);
        if (s == null || !ChunkResidency.loaded(s.level, target)) return null;
        var from = s.player.blockPosition();
        var level = s.level;
        Ranked best = null;
        for (int dx = -STAND_RADIUS; dx <= STAND_RADIUS; dx++) {
            for (int dz = -STAND_RADIUS; dz <= STAND_RADIUS; dz++) {
                if (dx*dx + dz*dz > STAND_RADIUS*STAND_RADIUS) continue;
                for (int dy = -3; dy <= 2; dy++) {
                    var feet = target.offset(dx, dy, dz);
                    if (feet.equals(from) || feet.equals(target) || feet.below().equals(target)
                            || feet.above().equals(target) || tried.contains(feet) || !standable(level, feet)) continue;
                    // Predict standing eye position rather than using the currently crouching player's height.
                    var eye = new Vec3(feet.getX()+.5, feet.getY()+1.62, feet.getZ()+.5);
                    if (!canStrike(s, eye, target)) continue;
                    double score = from.distSqr(feet) + .35 * feet.distSqr(target) + 2 * Math.abs(from.getY()-feet.getY());
                    // Avoid repeatedly trying one blocked route from nearly identical nearby goals.
                    for (var old : tried) if (old.distSqr(feet) <= 4) score += 4;
                    if (best == null || score < best.score || score == best.score && feet.asLong() < best.pos.asLong())
                        best = new Ranked(feet, score);
                }
            }
        }
        return best == null ? null : best.pos;
    }

    private static Comparator<Ranked> ranking() {
        return Comparator.comparingDouble(Ranked::score).thenComparingLong(r -> r.pos().asLong());
    }

    private static TargetState state(ClientLevel level, BlockPos pos, Identifier kind) {
        if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) return TargetState.PROTECTED;
        if (!ChunkResidency.loaded(level, pos)) return TargetState.UNKNOWN;
        var state = level.getBlockState(pos);
        if (state.isAir()) return TargetState.ABSENT;
        if (!kind.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()))) return TargetState.CHANGED;
        return state.hasBlockEntity() || state.getDestroySpeed(level, pos) < 0
            ? TargetState.PROTECTED : TargetState.KNOWN;
    }

    private static boolean exposed(ClientLevel level, BlockPos target) {
        for (Direction dir : Direction.values()) {
            var face = target.relative(dir);
            if (!level.isOutsideBuildHeight(face) && ChunkResidency.loaded(level, face)
                    && level.getFluidState(face).isEmpty()
                    && level.getBlockState(face).getCollisionShape(level, face).isEmpty()) return true;
        }
        return false;
    }

    private static boolean standable(ClientLevel level, BlockPos feet) {
        if (!ChunkResidency.loaded(level, feet) || !level.getWorldBorder().isWithinBounds(feet)) return false;
        var below = feet.below();
        var head = feet.above();
        if (level.isOutsideBuildHeight(below) || level.isOutsideBuildHeight(head)) return false;
        var floor = level.getBlockState(below);
        if (!floor.isFaceSturdy(level, below, Direction.UP) || floor.is(Blocks.MAGMA_BLOCK)
                || floor.is(Blocks.CACTUS) || floor.is(Blocks.POWDER_SNOW)) return false;
        return safeEmpty(level, feet) && safeEmpty(level, head);
    }

    private static boolean safeEmpty(ClientLevel level, BlockPos pos) {
        var s = level.getBlockState(pos);
        return level.getFluidState(pos).isEmpty() && !s.is(BlockTags.FIRE) && !s.is(Blocks.POWDER_SNOW)
            && !s.is(Blocks.SWEET_BERRY_BUSH) && !s.is(Blocks.WITHER_ROSE)
            && s.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean canStrike(Session s, Vec3 eye, BlockPos target) {
        if (!ChunkResidency.loaded(s.level, target)
                || !ChunkResidency.loaded(s.level, BlockPos.containing(eye))) return false;
        double reach = Math.min(4.5, s.player.blockInteractionRange());
        if (!Double.isFinite(reach) || reach <= 0) return false;
        var center = Vec3.atCenterOf(target);
        var delta = center.subtract(eye);
        double spanSqr = delta.lengthSqr();
        if (spanSqr < 1.0e-8 || spanSqr > (reach+.87)*(reach+.87)) return false;
        var end = eye.add(delta.scale(reach / Math.sqrt(spanSqr)));
        var hit = s.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, s.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target)
            && ChunkResidency.coversRay(s.level, eye, hit.getLocation());
    }

    private static Session actor(UUID id) {
        for (var s : Tandem.sessions()) {
            if (id.equals(s.id) && s.ready() && s.player.isAlive() && s.player.level() == s.level) return s;
        }
        return null;
    }
}
