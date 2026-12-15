package dev.exocutor.tandem.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import dev.exocutor.tandem.Session;
import dev.exocutor.tandem.Tandem;
import net.minecraft.util.Mth;
import net.minecraft.core.BlockPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.entity.Entity;
import net.minecraft.resources.Identifier;

/**
 * Exp02: drive genuine Tandem sessions without creating a window, client, connection or player.
 * All methods run on the game's client thread. Movement leases expire after ten logical ticks
 * unless refreshed. Foreground leases are accepted only while that player is in the live RTS screen.
 */
public final class SchismRuntime {
    public static final int INPUT_LEASE_TICKS = 10;
    /**
     * Runs within an actual live background context after the connection tick, immediately
     * before that player's input and world tick. Use only to capture stable session references
     * or submit a synchronous lease. Not a separate singleton, thread, or Baritone instance.
     */
    public static final List<Consumer<UUID>> BEFORE_BACKGROUND_TICK = new CopyOnWriteArrayList<>();

    /** Live RTS foreground only, immediately before the vanilla entity tick. */
    public static final List<Consumer<UUID>> BEFORE_RTS_FOREGROUND_TICK = new CopyOnWriteArrayList<>();

    public enum MineResult { RUNNING, DONE, OUT_OF_REACH, OCCLUDED, BLOCKED, UNSUPPORTED_MODE, PROTECTED, CHANGED, DENIED }
    public enum AttackResult { RUNNING, DONE, OUT_OF_REACH, BLOCKED, LOST }

    private SchismRuntime() {}

    public record PlayerSnapshot(UUID id, String name, String dimension, double x, double y, double z,
            float yaw, float pitch, boolean ready, boolean selected, boolean onGround,
            boolean horizontalCollision, long ticks, float health) {}

    public record AttackTargetSnapshot(UUID id, String name, String dimension, double x, double y,
            double z, boolean alive) {}

    /**
     * Requested buttons and optional view angles, applied during that player's next vanilla tick.
     * Yaw and pitch are degrees. null leaves the respective angle unchanged.
     */
    public record TaskInput(boolean forward, boolean backward, boolean left, boolean right,
            boolean jump, boolean sneak, boolean sprint, Float yaw, Float pitch) {
        public static final TaskInput IDLE = new TaskInput(false, false, false, false, false, false, false, null, null);

        public TaskInput {
            if (yaw != null) {
                if (!Float.isFinite(yaw)) throw new IllegalArgumentException("Non-finite yaw");
                yaw = Mth.wrapDegrees(yaw);
            }
            if (pitch != null) {
                if (!Float.isFinite(pitch)) throw new IllegalArgumentException("Non-finite pitch");
                pitch = Mth.clamp(pitch, -90.0f, 90.0f);
            }
        }
    }

    /** Snapshots never expose Minecraft world objects, connections, or user credentials. */
    public static List<PlayerSnapshot> players() {
        requireThread();
        return Tandem.sessions().stream().map(SchismRuntime::snapshot).toList();
    }

    /** Conservative dispatch guard: ready players with the same declared and effective server plus dimension.
     * Does not expose addresses. A proxy that presents indistinguishable worlds cannot be distinguished here. */
    public static boolean sameWorld(UUID first, UUID second) {
        requireThread();
        var a = find(first);
        var b = find(second);
        return a != null && b != null && Tandem.sameWorld(a, b);
    }

    /** Ready and alive background player, or the foreground player while the current world's RTS is open. */
    public static boolean canAutomate(UUID id) {
        requireThread();
        var target = find(id);
        return target != null && Tandem.canAutomateTask(target);
    }

    /** Returns false if the target cannot currently be automated. */
    public static boolean apply(UUID id, TaskInput input) {
        requireThread();
        Objects.requireNonNull(input);
        Session target = find(id);
        return target != null && Tandem.applyTaskInput(target, input);
    }

    /** Clear the movement lease only, without touching physical keys or an independent mining lease. */
    public static void clear(UUID id) {
        requireThread();
        var target = find(id);
        if (target != null) Tandem.clearTaskInput(target);
    }

    /** Try one explicit survival block via vanilla reach/visibility; renew each client tick while active.
     * DONE is the client's observed block state; a later server correction can still reverse it. */
    public static MineResult mine(UUID id, BlockPos target) {
        return mine(id, target, null);
    }

    /** Optionally bind the expected block identifier through the final vanilla action tick. */
    public static MineResult mine(UUID id, BlockPos target, Identifier expectedType) {
        requireThread();
        Objects.requireNonNull(target);
        var s = find(id);
        return s == null ? MineResult.BLOCKED : Tandem.requestTaskMine(s, target, expectedType);
    }

    public static void cancelMine(UUID id) {
        requireThread();
        var s = find(id);
        if (s != null) Tandem.cancelTaskMine(s);
    }

    /** UI eligibility for explicit selection; does not override actor-specific reach, vision or team checks. */
    public static boolean isAttackableMob(Entity entity) {
        requireThread();
        return Tandem.isAttackableMob(entity);
    }

    /** Describe an explicitly named mob in this player's tracked world without exposing an Entity. */
    public static Optional<AttackTargetSnapshot> attackTarget(UUID actor, UUID entity) {
        requireThread();
        Objects.requireNonNull(entity);
        var s = find(actor);
        return s == null ? Optional.empty() : Tandem.taskAttackTarget(s, entity);
    }

    /** Renew a short vanilla melee lease for exactly one UUID. DONE means observed dead, not necessarily by us. */
    public static AttackResult attack(UUID actor, UUID entity) {
        requireThread();
        Objects.requireNonNull(entity);
        var s = find(actor);
        return s == null ? AttackResult.BLOCKED : Tandem.requestTaskAttack(s, entity);
    }

    public static void cancelAttack(UUID actor) {
        requireThread();
        var s = find(actor);
        if (s != null) Tandem.cancelTaskAttack(s);
    }

    /** Borrow the foreground Minecraft object during a synchronous background task only.
     * Never retain it or call it from async code; only the borrowed view's concrete player/world may be retained. */
    public static boolean withBackgroundSession(UUID id, Consumer<Minecraft> callback) {
        requireThread();
        Objects.requireNonNull(callback);
        var target = find(id);
        return target != null && Tandem.withTaskBackground(target, callback);
    }

    /** Like withBackgroundSession, additionally permitting the current RTS foreground context. */
    public static boolean withAutomationSession(UUID id, Consumer<Minecraft> callback) {
        requireThread();
        Objects.requireNonNull(callback);
        var target = find(id);
        return target != null && Tandem.withAutomationSession(target, callback);
    }

    /** Called by the outgoing RTS screen before vanilla hands control back to physical keys. */
    public static void releaseForegroundAutomation(Screen departing) {
        requireThread();
        Tandem.releaseForegroundAutomation(departing);
    }

    /** Select a ready session through the exact same switch path as Z and the F6 selector. */
    public static boolean select(UUID id) {
        requireThread();
        if (Tandem.inBackground()) return false;
        var target = find(id);
        if (target == null || !target.ready()) return false;
        Tandem.select(target);
        return Tandem.active() == target;
    }

    private static PlayerSnapshot snapshot(Session session) {
        final boolean selected = session == Tandem.active();
        final var client = Tandem.client();
        // UI callbacks can run before Tandem's capture at the end of the foreground tick.
        final var live = selected && !Tandem.inBackground() ? client.player : session.player;
        final var level = selected && !Tandem.inBackground() ? client.level : session.level;
        return new PlayerSnapshot(session.id, session.user.getName(),
            level == null ? "" : level.dimension().identifier().toString(),
            live == null ? Double.NaN : live.getX(), live == null ? Double.NaN : live.getY(),
            live == null ? Double.NaN : live.getZ(), live == null ? 0 : live.getYRot(),
            live == null ? 0 : live.getXRot(), session.ready() && live != null && live.isAlive(), selected,
            live != null && live.onGround(), live != null && live.horizontalCollision, session.logicalTicks(),
            live == null ? 0.0f : live.getHealth());
    }

    private static Session find(UUID id) {
        Objects.requireNonNull(id);
        for (var s : Tandem.sessions()) if (id.equals(s.id)) return s;
        return null;
    }

    private static void requireThread() {
        var client = Tandem.client();
        if (client == null || !client.isSameThread())
            throw new IllegalStateException("Schism runtime calls belong on the client thread");
    }
}
