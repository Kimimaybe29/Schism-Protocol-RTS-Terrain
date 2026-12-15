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
        if (!session.ready() || session.gameMode == null || !session.player.isAlive()) return reject(MineResult.BLOCKED);
        if (session.player.isSpectator() || session.player.hasInfiniteMaterials()) return reject(MineResult.UNSUPPORTED_MODE);
        if (session.level.isOutsideBuildHeight(pos) || !session.level.getWorldBorder().isWithinBounds(pos))
            return reject(MineResult.PROTECTED);
        if (!ChunkResidency.loaded(session.level, session.player.blockPosition()) || !ChunkResidency.loaded(session.level, pos)) {
            cancel();
            return MineResult.OUT_OF_REACH;
        }
        if (!session.player.isWithinBlockInteractionRange(pos, 0.0)) return reject(MineResult.OUT_OF_REACH);
        var state = session.level.getBlockState(pos);
        if (state.isAir()) {
            cancel();
            return MineResult.DONE;
        }
        if (!matches(expectedType, state)) return reject(MineResult.CHANGED);
        if (state.hasBlockEntity() || state.getDestroySpeed(session.level, pos) < 0)
            return reject(MineResult.PROTECTED);
        if (session.player.blockActionRestricted(session.level, pos, session.gameMode.getPlayerMode()))
            return reject(MineResult.DENIED);
        if (!pos.equals(wanted) || owner != session.player || !Objects.equals(expectedType, wantedType))
            result = MineResult.RUNNING;
        owner = session.player;
        wanted = pos.immutable();
        wantedType = expectedType;
        expiry = session.logicalTicks() + LEASE_TICKS;
        return result;
    }

    private MineResult reject(MineResult reason) {
        cancel();
        return reason;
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
        if (state.isAir()) { stopWith(s, MineResult.DONE); return; }
        if (!matches(wantedType, state)) { stopWith(s, MineResult.CHANGED); return; }
        if (!s.level.getWorldBorder().isWithinBounds(wanted) || state.hasBlockEntity()
                || state.getDestroySpeed(s.level, wanted) < 0) {
            stopWith(s, MineResult.PROTECTED);
            return;
        }
        if (s.gameMode == null || s.player.blockActionRestricted(s.level, wanted, s.gameMode.getPlayerMode())) {
            stopWith(s, MineResult.DENIED);
            return;
        }
        if (!s.player.isWithinBlockInteractionRange(wanted, 0.0)) { stopWith(s, MineResult.OUT_OF_REACH); return; }
        var eye = s.player.getEyePosition();
        var aim = MiningReach.find(s.level, s.player, eye, wanted);
        if (aim == null) { stopWith(s, MineResult.OCCLUDED); return; }
        var delta = aim.point().subtract(eye);
        s.player.setYRot(Mth.wrapDegrees((float)Math.toDegrees(Math.atan2(-delta.x, delta.z))));
        s.player.setXRot((float)Math.toDegrees(Math.atan2(-delta.y, delta.horizontalDistance())));
        var hit = aim.hit();
        if (!wanted.equals(active) || runningMode != s.gameMode || !Objects.equals(wantedType, activeType)) {
            stopInScope(s);
            if (!s.gameMode.startDestroyBlock(wanted, hit.getDirection())) {
                result = MineResult.DENIED;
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

    private void stopWith(Session s, MineResult reason) {
        result = reason;
        stopInScope(s);
    }
}
