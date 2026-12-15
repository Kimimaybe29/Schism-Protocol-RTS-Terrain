package dev.exocutor.tandem;

import dev.exocutor.tandem.api.SchismRuntime.MineResult;
import java.util.Objects;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A short lease for a single explicit block. No entity attacks, creative tools, extra reach,
 * packet synthesis, container breaking, or commands. All work goes through the actual game mode.
 */
final class SessionMining {
    private static final int LEASE_TICKS = 3;
    private BlockPos wanted, active;
    private Identifier wantedType, activeType;
    private long expiry = Long.MIN_VALUE;
    private LocalPlayer owner;
    private MultiPlayerGameMode runningMode;
    private MineResult result = MineResult.BLOCKED;

    MineResult request(Session session, BlockPos pos, Identifier expectedType) {
        if (!session.ready() || session.player.isSpectator() || session.player.hasInfiniteMaterials()
            || !session.player.isAlive() || session.level.isOutsideBuildHeight(pos)) {
            cancel();
            return MineResult.BLOCKED;
        }
        if (!ChunkResidency.loaded(session.level, session.player.blockPosition()) || !ChunkResidency.loaded(session.level, pos)) {
            cancel();
            return MineResult.OUT_OF_REACH;
        }
        double reach = reach(session.player);
        Vec3 eye = session.player.getEyePosition();
        // Center-distance coarse test only; the actual reachable block face is checked by a ray on each tick.
        if (eye.distanceToSqr(Vec3.atCenterOf(pos)) > (reach + 0.87) * (reach + 0.87)) {
            cancel();
            return MineResult.OUT_OF_REACH;
        }
        var state = session.level.getBlockState(pos);
        if (state.isAir()) {
            cancel();
            return MineResult.DONE;
        }
        if (!matches(expectedType, state) || state.hasBlockEntity() || state.getDestroySpeed(session.level, pos) < 0) {
            cancel();
            return MineResult.BLOCKED;
        }
        if (!pos.equals(wanted) || owner != session.player || !Objects.equals(expectedType, wantedType))
            result = MineResult.RUNNING;
        owner = session.player;
        wanted = pos.immutable();
        wantedType = expectedType;
        expiry = session.logicalTicks() + LEASE_TICKS;
        return result;
    }

    void cancel() {
        wanted = null;
        wantedType = null;
        owner = null;
        expiry = Long.MIN_VALUE;
        result = MineResult.BLOCKED;
    }

    void disconnect() {
        cancel();
        active = null;
        activeType = null;
        runningMode = null;
    }

    void stopInScope(Session s) {
        // Never abort another player's action or touch a respawned session's new game-mode state.
        if (active != null && s.gameMode == runningMode && s.gameMode != null)
            s.gameMode.stopDestroyBlock();
        active = null;
        activeType = null;
        runningMode = null;
    }

    void tick(Session s) {
        if (wanted == null || owner != s.player || s.logicalTicks() > expiry || !s.ready()
                || !s.player.isAlive() || s.player.isSpectator() || s.player.hasInfiniteMaterials()) {
            cancel();
            stopInScope(s);
            return;
        }
        if (!ChunkResidency.loaded(s.level, s.player.blockPosition()) || !ChunkResidency.loaded(s.level, wanted)) {
            result = MineResult.OUT_OF_REACH;
            stopInScope(s);
            return;
        }
        var state = s.level.getBlockState(wanted);
        if (state.isAir() || !matches(wantedType, state) || state.hasBlockEntity()
                || state.getDestroySpeed(s.level, wanted) < 0) {
            result = state.isAir() ? MineResult.DONE : MineResult.BLOCKED;
            stopInScope(s);
            return;
        }

        var delta = Vec3.atCenterOf(wanted).subtract(s.player.getEyePosition());
        s.player.setYRot(Mth.wrapDegrees((float)Math.toDegrees(Math.atan2(-delta.x, delta.z))));
        s.player.setXRot((float)Math.toDegrees(Math.atan2(-delta.y, delta.horizontalDistance())));
        if (!(s.player.pick(reach(s.player), 1.0f, false) instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK
                || !ChunkResidency.coversRay(s.level, s.player.getEyePosition(), hit.getLocation())) {
            result = MineResult.OUT_OF_REACH;
            stopInScope(s);
            return;
        }
        if (!hit.getBlockPos().equals(wanted)) {
            result = MineResult.BLOCKED;
            stopInScope(s);
            return;
        }
        if (!wanted.equals(active) || runningMode != s.gameMode || !Objects.equals(wantedType, activeType)) {
            stopInScope(s);
            if (!s.gameMode.startDestroyBlock(wanted, hit.getDirection())) {
                result = MineResult.BLOCKED;
                return;
            }
            active = wanted;
            activeType = wantedType;
            runningMode = s.gameMode;
            s.player.swing(InteractionHand.MAIN_HAND, s.player.getMainHandItem().getAttackAnimation(), false);
        } else if (s.gameMode.continueDestroyBlock(wanted, hit.getDirection())) {
            s.player.swing(InteractionHand.MAIN_HAND, s.player.getMainHandItem().getAttackAnimation(), false);
        }
        result = MineResult.RUNNING;
    }

    private static boolean matches(Identifier expectedType, BlockState actual) {
        return expectedType == null || expectedType.equals(BuiltInRegistries.BLOCK.getKey(actual.getBlock()));
    }

    private static double reach(LocalPlayer player) {
        return Math.min(4.5, player.blockInteractionRange());
    }
}
