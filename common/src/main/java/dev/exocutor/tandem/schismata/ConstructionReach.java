package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.ChunkResidency;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.Set;

/** Read-only geometry and inventory checks. Never predicts or sends a placement. */
final class ConstructionReach {
    private static final double MAX_REACH = 4.5;
    private static final double[] OFFSETS = {0, -.21, .21};

    private ConstructionReach() {}

    static Block material(Identifier id) {
        Block block = BuiltInRegistries.BLOCK.getValue(id);
        if (block == null || !id.equals(BuiltInRegistries.BLOCK.getKey(block)) || block instanceof FallingBlock
                || block == Blocks.TNT || block.defaultBlockState().hasBlockEntity()
                || !block.defaultBlockState().isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                || block.asItem().getClass() != BlockItem.class) return null;
        return block;
    }

    static boolean loaded(ClientLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
                && ChunkResidency.loaded(level, pos);
    }

    static boolean exact(ItemStack stack, Block block) {
        return !stack.isEmpty() && stack.getItem().getClass() == BlockItem.class
                && ((BlockItem) stack.getItem()).getBlock() == block;
    }

    static int hotbarSlot(LocalPlayer player, Block block) {
        var inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        if (exact(inventory.getItem(selected), block)) return selected;
        for (int slot = 0; slot < 9; slot++)
            if (exact(inventory.getItem(slot), block)) return slot;
        return -1;
    }

    static int hotbarCount(LocalPlayer player, Block block) {
        int count = 0;
        for (int slot = 0; slot < 9; slot++) {
            var stack = player.getInventory().getItem(slot);
            if (exact(stack, block)) count += stack.getCount();
        }
        return count;
    }

    /** Building against passive full faces avoids opening chests or pressing controls. */
    private static boolean passiveSupport(ClientLevel level, BlockPos pos, Direction clickedFace) {
        if (!loaded(level, pos)) return false;
        var state = level.getBlockState(pos);
        return !state.isAir() && !state.hasBlockEntity() && !state.canBeReplaced()
                && state.isFaceSturdy(level, pos, clickedFace)
                && state.isCollisionShapeFullBlock(level, pos)
                && passiveMaterial(state);
    }

    static boolean passiveMaterial(BlockState state) {
        return (state.getBlock().getClass() == Block.class || state.is(BlockTags.LOGS)
                    || state.is(BlockTags.PLANKS) || state.is(BlockTags.DIRT)
                    || state.is(Blocks.GLASS) || state.is(Blocks.COBBLESTONE));
    }

    static boolean supported(ClientLevel level, BlockPos target) {
        for (Direction towardTarget : Direction.values())
            if (passiveSupport(level, target.relative(towardTarget.getOpposite()), towardTarget)) return true;
        return false;
    }

    static BlockHitResult visibleFace(ClientLevel level, LocalPlayer player, Vec3 eye, BlockPos target) {
        double reach = Math.min(MAX_REACH, player.blockInteractionRange()) - .10;
        if (reach <= 0 || eye.distanceToSqr(Vec3.atCenterOf(target)) > (reach + 1) * (reach + 1)) return null;
        BlockHitResult best = null;
        double distance = reach * reach;
        for (Direction face : Direction.values()) {
            var support = target.relative(face.getOpposite());
            if (!passiveSupport(level, support, face)
                    || player.blockActionRestricted(level, support, GameType.SURVIVAL)) continue;
            double x = face.getStepX(), y = face.getStepY(), z = face.getStepZ();
            var center = Vec3.atCenterOf(support).add(x * .5, y * .5, z * .5);
            // Small offsets on the same exact face keep partially obstructed targets usable.
            for (double a : OFFSETS) for (double b : OFFSETS) {
                var square = x != 0 ? center.add(0, a, b) : y != 0 ? center.add(a, 0, b) : center.add(a, b, 0);
                if (eye.distanceToSqr(square) >= distance) continue;
                // End just inside the support so the ray crosses the face, not next to it.
                var hit = level.clip(new ClipContext(eye, square.add(-x*.002, -y*.002, -z*.002),
                        ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
                if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(support)
                        && hit.getDirection() == face && !hit.isInside()) {
                    distance = eye.distanceToSqr(hit.getLocation());
                    best = hit;
                }
            }
        }
        return best;
    }

    static boolean validPlacement(ClientLevel level, LocalPlayer player, Block targetBlock, BlockPos dest,
                                  ItemStack stack, BlockHitResult hit) {
        if (hit == null || !exact(stack, targetBlock) || !loaded(level, dest) || !level.getBlockState(dest).isAir()
                || !hit.getBlockPos().relative(hit.getDirection()).equals(dest)
                || !player.isWithinBlockInteractionRange(hit.getBlockPos(), 0.0)
                || player.blockActionRestricted(level, dest, GameType.SURVIVAL)) return false;
        var vanillaContext = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
        var placement = ((BlockItem) stack.getItem()).updatePlacementContext(vanillaContext);
        if (placement == null || !placement.canPlace() || !dest.equals(placement.getClickedPos())) return false;
        var state = targetBlock.getStateForPlacement(placement);
        return state != null && state.is(targetBlock) && state.canSurvive(level, dest)
                && level.isUnobstructed(state, dest, CollisionContext.of(player))
                && !player.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(dest));
    }

    static BlockPos stance(ClientLevel level, LocalPlayer player, BlockPos target, Set<BlockPos> tried) {
        var start = player.blockPosition();
        BlockPos best = null;
        double merit = Double.POSITIVE_INFINITY;
        for (int dy : new int[]{0, -1, 1, -2, 2}) for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
            if (dx*dx + dz*dz > 16) continue;
            var feet = target.offset(dx, dy, dz);
            if (tried.contains(feet) || feet.equals(start) || feet.equals(target)
                    || feet.above().equals(target) || feet.below().equals(target) || !standable(level, feet)) continue;
            double score = start.distSqr(feet) + .5 * target.distSqr(feet);
            for (var past : tried) if (past.distSqr(feet) <= 4) score += 7;
            if (score >= merit) continue;
            var eye = Vec3.atBottomCenterOf(feet).add(0, player.getEyeHeight(Pose.STANDING), 0);
            if (visibleFace(level, player, eye, target) != null) {
                best = feet;
                merit = score;
            }
        }
        return best;
    }

    private static boolean standable(ClientLevel level, BlockPos feet) {
        var head = feet.above();
        var below = feet.below();
        if (!loaded(level, feet) || !loaded(level, head) || !loaded(level, below)) return false;
        var floor = level.getBlockState(below);
        return floor.isFaceSturdy(level, below, Direction.UP) && !floor.is(Blocks.MAGMA_BLOCK)
                && !floor.is(Blocks.CACTUS) && !floor.is(Blocks.POWDER_SNOW) && dryClear(level, feet) && dryClear(level, head);
    }

    private static boolean dryClear(ClientLevel level, BlockPos p) {
        BlockState state = level.getBlockState(p);
        return state.getFluidState().isEmpty() && !state.is(BlockTags.FIRE) && !state.is(Blocks.POWDER_SNOW)
                && !state.is(Blocks.SWEET_BERRY_BUSH) && !state.is(Blocks.WITHER_ROSE)
                && state.getCollisionShape(level, p).isEmpty();
    }
}
