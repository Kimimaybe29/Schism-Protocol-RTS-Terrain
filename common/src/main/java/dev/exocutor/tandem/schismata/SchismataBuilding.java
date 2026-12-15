package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.api.SchismRuntime;
import dev.exocutor.tandem.schismata.nav.SchismNavigation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Executes approved block intents using genuine Tandem survival sessions, not a blueprint renderer or editor.
 * Client thread only. Each task can send exactly one vanilla use, and cannot finish from local prediction.
 */
public final class SchismataBuilding {
    private static final Logger LOG = LoggerFactory.getLogger(SchismataBuilding.class);
    private static final int MAX_JOBS = 24, MAX_EVENTS = 12, MAX_STANCES = 5;
    private static final double MAX_ASSIGN_RANGE = 24.0;
    private static final int ACTIVE_TICKS = 20 * 75, PATH_TICKS = 20 * 14, STALE_TICKS = 20 * 5;
    private static final int WAIT_SUPPORT_TICKS = 20 * 45, WAIT_CHUNK_TICKS = 20 * 5, ACK_TICKS = 20 * 6;
    private static final Map<UUID, Worker> WORKERS = new HashMap<>();
    private static final Map<UUID, InFlight> SENT = new HashMap<>();
    private static long clock;

    private SchismataBuilding() {}

    public enum Outcome { PLACED, SKIPPED, FAILED, CANCELLED }

    public record PlacementResult(Outcome outcome, BlockPos target, Identifier block, String dimension,
                                  BlockPos startFeet, BlockPos placementFeet, int hotbarBefore, int hotbarAfter,
                                  boolean serverVerified, String message) {}

    /** Allows this worker to correlate an explicit target update with the normal vanilla use sequence. */
    public interface PredictionAccess {
        int schismata$predictionSequence();
    }

    private record Job(BlockPos target, Identifier id, Block block, String dimension, ClientLevel level) {
        String title() { return "Build " + id + " at " + target.toShortString(); }
    }

    private static final class Worker {
        final ArrayDeque<Job> queue = new ArrayDeque<>();
        final ArrayDeque<String> events = new ArrayDeque<>();
        final Set<BlockPos> tried = new HashSet<>();
        Job current;
        BlockPos start, goal;
        int activeTicks, pathTicks, staleTicks, supportTicks, chunkTicks;
        double bestDistance;
        long aimedAt = -1;
        PlacementResult result;
        String status = "Idle";

        void resetWork() {
            tried.clear();
            start = goal = null;
            activeTicks = pathTicks = staleTicks = supportTicks = chunkTicks = 0;
            bestDistance = Double.POSITIVE_INFINITY;
            aimedAt = -1;
        }
    }

    private static final class InFlight {
        final Job job;
        final LocalPlayer player;
        final BlockPos start, feet;
        final int before;
        final long deadline;
        int sequence = -1, acknowledged = -1;
        BlockState verified;
        boolean predicted, cancelled;

        InFlight(Job job, LocalPlayer player, BlockPos start, int before) {
            this.job = job;
            this.player = player;
            this.start = start;
            this.feet = player.blockPosition();
            this.before = before;
            this.deadline = clock + ACK_TICKS;
        }
    }

    /** Ranking for append; reserve both exact hotbar stacks and target positions already queued in this world. */
    public static double candidateScore(UUID actor, BlockPos dest, Identifier block, String dimension) {
        return candidate(actor, dest, block, dimension, true, false);
    }

    /** Validate/enqueue synchronously. A rejected replacement never clears the worker's previous plan. */
    public static boolean request(UUID actor, BlockPos dest, Identifier block, String dimension, boolean append) {
        return Double.isFinite(candidate(actor, dest, block, dimension, append, true));
    }

    private static double candidate(UUID actor, BlockPos dest, Identifier id, String dimension, boolean append,
                                    boolean enqueue) {
        if (actor == null || dest == null || id == null || dimension == null) return Double.POSITIVE_INFINITY;
        var foreground = Tandem.active();
        var block = ConstructionReach.material(id);
        if (foreground == null || block == null || !SchismRuntime.sameWorld(foreground.id, actor)
                || SchismataOrders.hasOrders(actor) || !SchismRuntime.canAutomate(actor)) return Double.POSITIVE_INFINITY;
        var w = WORKERS.get(actor);
        if (w != null && append && w.queue.size() + (w.current == null ? 0 : 1) >= MAX_JOBS)
            return Double.POSITIVE_INFINITY;
        var target = dest.immutable();
        double[] score = {Double.POSITIVE_INFINITY};
        SchismRuntime.withAutomationSession(actor, mc -> {
            var p = mc.player;
            var level = mc.level;
            if (!survival(mc) || !dimension.equals(dimensionOf(level)) || !ConstructionReach.loaded(level, target)
                    || !level.getBlockState(target).isAir() || p.blockActionRestricted(level, target, GameType.SURVIVAL))
                return;
            double distance = p.position().distanceToSqr(Vec3.atCenterOf(target));
            if (distance > MAX_ASSIGN_RANGE * MAX_ASSIGN_RANGE
                    || reservedTarget(actor, target, dimension, append)
                    || !ConstructionReach.supported(level, target) && !supportJob(actor, target, dimension, append)) return;
            int count = ConstructionReach.hotbarCount(p, block);
            if (count == 0 || (append && count <= reservedMaterial(actor, w, block, level))) return;
            score[0] = Math.sqrt(distance) + (append && w != null ? (w.queue.size() + (w.current == null ? 0 : 1)) * 1.75 : 0);
            if (enqueue) {
                if (!append) clearOrders(actor);
                var worker = WORKERS.computeIfAbsent(actor, ignored -> new Worker());
                var job = new Job(target, id, block, dimension, level);
                worker.queue.addLast(job);
                event(worker, "Queued: " + job.title());
                if (worker.current == null) worker.status = "Queued: " + worker.queue.peek().title();
            }
        });
        return score[0];
    }

    private static int reservedMaterial(UUID actor, Worker w, Block block, ClientLevel level) {
        if (w == null) return 0;
        int queued = 0;
        // Vanilla has already done the local consumption for a sent, locally successful use.
        if (w.current != null && w.current.block == block && w.current.level == level && !SENT.containsKey(actor)) queued++;
        for (Job job : w.queue) if (job.block == block && job.level == level) queued++;
        return queued;
    }

    private static boolean reservedTarget(UUID actor, BlockPos target, String dimension, boolean append) {
        for (var entry : SENT.entrySet())
            if (sameScope(actor, entry.getKey()) && matches(entry.getValue().job, target, dimension)) return true;
        for (var entry : WORKERS.entrySet()) {
            if ((actor.equals(entry.getKey()) && !append) || !sameScope(actor, entry.getKey())) continue;
            var w = entry.getValue();
            if (matches(w.current, target, dimension)) return true;
            for (Job job : w.queue) if (matches(job, target, dimension)) return true;
        }
        return false;
    }

    private static boolean supportJob(UUID actor, BlockPos target, String dimension, boolean append) {
        // Queue order fixes dependencies; don't allow an arbitrary batch to start unsupported in midair.
        for (Direction face : Direction.values()) {
            var support = target.relative(face);
            for (var entry : SENT.entrySet())
                if (!entry.getValue().cancelled && sameScope(actor, entry.getKey())
                        && canSupport(entry.getValue().job, support, dimension)) return true;
            for (var entry : WORKERS.entrySet()) {
                if ((actor.equals(entry.getKey()) && !append) || !sameScope(actor, entry.getKey())) continue;
                var w = entry.getValue();
                if (canSupport(w.current, support, dimension)) return true;
                for (Job job : w.queue) if (canSupport(job, support, dimension)) return true;
            }
        }
        return false;
    }

    private static boolean sameScope(UUID actor, UUID other) {
        return actor.equals(other) || SchismRuntime.sameWorld(actor, other);
    }

    private static boolean matches(Job job, BlockPos target, String dimension) {
        return job != null && job.target.equals(target) && job.dimension.equals(dimension);
    }

    private static boolean canSupport(Job job, BlockPos target, String dimension) {
        return matches(job, target, dimension) && ConstructionReach.passiveMaterial(job.block.defaultBlockState());
    }

    public static boolean hasOrders(UUID actor) {
        var w = WORKERS.get(actor);
        return w != null && (w.current != null || !w.queue.isEmpty());
    }

    public static boolean clearOrders(UUID actor) {
        var w = WORKERS.get(actor);
        if (!hasOrders(actor)) return false;
        if (w.current != null) {
            var sent = SENT.get(actor);
            if (sent != null) sent.cancelled = true;
            finish(actor, w, Outcome.CANCELLED, sent,
                    sent == null ? "Construction cancelled" : "Cancelled remaining work; already sent use cannot be undone");
        } else {
            var queued = w.queue.peekFirst();
            w.status = "Construction cancelled";
            w.result = new PlacementResult(Outcome.CANCELLED, queued.target, queued.id, queued.dimension,
                    null, null, -1, -1, false, w.status);
            event(w, w.status);
        }
        w.queue.clear();
        return true;
    }

    public static int clearAllOrders() {
        int count = 0;
        for (UUID actor : List.copyOf(WORKERS.keySet())) if (clearOrders(actor)) count++;
        return count;
    }

    public static String status(UUID actor) {
        var w = WORKERS.get(actor);
        if (w == null) return "Idle";
        return w.queue.isEmpty() ? w.status : w.status + " (+" + w.queue.size() + ")";
    }

    public static List<String> queue(UUID actor) {
        var w = WORKERS.get(actor);
        return w == null ? List.of() : w.queue.stream().map(Job::title).toList();
    }

    public static List<String> events(UUID actor) {
        var w = WORKERS.get(actor);
        return w == null ? List.of() : List.copyOf(w.events);
    }

    public static Optional<PlacementResult> lastResult(UUID actor) {
        var w = WORKERS.get(actor);
        return w == null ? Optional.empty() : Optional.ofNullable(w.result);
    }

    /** Only vanilla's explicit single-block or multi-block server updates call this hook. */
    public static void serverState(ClientLevel level, BlockPos pos, BlockState state) {
        for (var sent : SENT.values())
            if (sent.job.level == level && sent.job.target.equals(pos)) sent.verified = state;
    }

    /** This is vanilla prediction processing, not proof of placement on its own. */
    public static void serverAck(ClientLevel level, int sequence) {
        for (var sent : SENT.values()) if (sent.job.level == level && sequence > sent.acknowledged)
            sent.acknowledged = sequence;
    }

    public static void tick() {
        ++clock;
        if (WORKERS.isEmpty() && SENT.isEmpty()) return;
        var players = SchismRuntime.players();
        var connected = new HashSet<UUID>();
        for (var player : players) connected.add(player.id());
        for (UUID actor : List.copyOf(WORKERS.keySet())) if (!connected.contains(actor)) {
            SchismNavigation.stop(actor, WORKERS.remove(actor));
            SENT.remove(actor);
        }
        // Finish awaiting work outside the actor's automation scope: a manual handover cannot cancel a sent packet.
        for (UUID actor : List.copyOf(SENT.keySet())) {
            var sent = SENT.get(actor);
            var w = WORKERS.get(actor);
            boolean confirmed = sent.predicted && sent.sequence >= 0 && sent.acknowledged >= sent.sequence
                    && sent.verified != null && sent.verified.is(sent.job.block)
                    && ConstructionReach.loaded(sent.job.level, sent.job.target)
                    && sent.job.level.getBlockState(sent.job.target).is(sent.job.block);
            if (!confirmed && clock < sent.deadline) continue;
            SENT.remove(actor);
            if (w == null || sent.cancelled || w.current != sent.job) continue;
            finish(actor, w, confirmed ? Outcome.PLACED : Outcome.FAILED, sent, confirmed
                    ? "Server confirmed: " + sent.job.title()
                    : "Not confirmed by server (not retried): " + sent.job.title()
                      + " [prediction=" + sent.predicted + ", use sequence=" + sent.sequence
                      + ", ack=" + sent.acknowledged + ", target update="
                      + (sent.verified == null ? "absent" : sent.verified.getBlock()) + "]");
        }
        for (var p : players) {
            UUID actor = p.id();
            var w = WORKERS.get(actor);
            if (w == null || SENT.containsKey(actor)) continue;
            if (w.current == null) {
                w.current = w.queue.pollFirst();
                if (w.current == null) continue;
                w.resetWork();
                event(w, "Started: " + w.current.title());
            }
            if (!p.dimension().isEmpty() && !p.dimension().equals(w.current.dimension)) {
                finish(actor, w, Outcome.CANCELLED, null, "Cancelled: worker changed dimension");
                continue;
            }
            if (!SchismRuntime.canAutomate(actor) || SchismataOrders.hasOrders(actor)) {
                SchismNavigation.stop(actor, w);
                w.goal = null;
                w.aimedAt = -1;
                String reason = SchismataOrders.hasOrders(actor) ? "Paused for another order" : "Paused for manual control or unavailable worker";
                if (!reason.equals(w.status)) {
                    w.tried.clear(); // Manual movement may expose entirely different safe stances.
                    event(w, reason);
                }
                w.status = reason;
                continue;
            }
            try {
                SchismRuntime.withAutomationSession(actor, mc -> runInSession(actor, w, mc));
            } catch (RuntimeException e) {
                LOG.warn("Construction task stopped for worker {}", actor, e);
                var sent = SENT.get(actor);
                if (sent != null) sent.cancelled = true; // A partially sent use must not be retried.
                if (w.current != null)
                    finish(actor, w, Outcome.FAILED, sent, "Native work failed (not retried): " + w.current.title());
            }
        }
    }

    private static void runInSession(UUID actor, Worker w, Minecraft mc) {
        var job = w.current;
        var p = mc.player;
        var level = mc.level;
        if (!survival(mc)) {
            finish(actor, w, Outcome.CANCELLED, null, "Worker is not in survival mode");
            return;
        }
        if (level != job.level || !job.dimension.equals(dimensionOf(level))) {
            finish(actor, w, Outcome.CANCELLED, null, "Cancelled: worker changed world instance");
            return;
        }
        if (w.start == null) w.start = p.blockPosition();
        if (++w.activeTicks > ACTIVE_TICKS || p.position().distanceToSqr(Vec3.atCenterOf(job.target)) >
                MAX_ASSIGN_RANGE * MAX_ASSIGN_RANGE * 2) {
            finish(actor, w, Outcome.FAILED, null, "Construction timed out or moved beyond working range");
            return;
        }
        int slot = ConstructionReach.hotbarSlot(p, job.block);
        if (slot < 0) {
            finish(actor, w, Outcome.FAILED, null, "Missing exact hotbar material: " + job.id);
            return;
        }
        var target = job.target;
        if (!ConstructionReach.loaded(level, target) || !ConstructionReach.loaded(level, p.blockPosition())) {
            SchismNavigation.stop(actor, w);
            w.goal = null;
            w.status = "Waiting for terrain";
            if (++w.chunkTicks > WAIT_CHUNK_TICKS) finish(actor, w, Outcome.FAILED, null, "Terrain unavailable");
            return;
        }
        w.chunkTicks = 0;
        if (!level.getBlockState(target).isAir()) {
            finish(actor, w, Outcome.SKIPPED, null, "Skipped occupied target: " + target.toShortString());
            return;
        }
        if (p.blockActionRestricted(level, target, GameType.SURVIVAL)) {
            finish(actor, w, Outcome.FAILED, null, "Worker is restricted at this target");
            return;
        }
        if (!ConstructionReach.supported(level, target)) {
            SchismNavigation.stop(actor, w);
            w.goal = null;
            w.status = "Waiting for support at " + target.toShortString();
            if (++w.supportTicks > WAIT_SUPPORT_TICKS || !supportJob(actor, target, job.dimension, true))
                finish(actor, w, Outcome.FAILED, null, "No verified support at " + target.toShortString());
            return;
        }
        w.supportTicks = 0;
        var eye = p.getEyePosition();
        var hit = ConstructionReach.visibleFace(level, p, eye, target);
        var stack = p.getInventory().getItem(slot);
        if (ConstructionReach.validPlacement(level, p, job.block, target, stack, hit)) {
            SchismNavigation.stop(actor, w);
            w.goal = null;
            if (!p.onGround() || p.isPassenger() || p.isUsingItem() || mc.gameMode.isDestroying()) {
                w.aimedAt = -1;
                w.status = "Waiting for a stable placement stance";
                return;
            }
            var delta = hit.getLocation().subtract(eye);
            float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-delta.x, delta.z)));
            float pitch = (float) Math.toDegrees(Math.atan2(-delta.y, delta.horizontalDistance()));
            boolean needAim = w.aimedAt < 0 || Math.abs(Mth.wrapDegrees(p.getYRot() - yaw)) > 2
                    || Math.abs(p.getXRot() - pitch) > 2;
            p.setYRot(yaw);
            p.setXRot(pitch);
            if (needAim) {
                w.aimedAt = clock;
                w.status = "Aiming: " + job.title();
                return; // Let LocalPlayer publish its own look through the normal tick before using.
            }
            if (clock > w.aimedAt) place(actor, w, mc, slot, hit);
            return;
        }
        w.aimedAt = -1;
        if (w.goal != null) {
            double distance = p.position().distanceToSqr(Vec3.atBottomCenterOf(w.goal));
            if (distance + 0.05 < w.bestDistance) {
                w.bestDistance = distance;
                w.staleTicks = 0;
            } else w.staleTicks++;
            if (++w.pathTicks <= PATH_TICKS && w.staleTicks <= STALE_TICKS
                    && SchismNavigation.active(actor, w)) return;
            SchismNavigation.stop(actor, w);
            w.tried.add(w.goal);
            w.goal = null;
        }
        if (w.tried.size() >= MAX_STANCES) {
            finish(actor, w, Outcome.FAILED, null, "No reachable and safe placement stance");
            return;
        }
        var stance = ConstructionReach.stance(level, p, target, w.tried);
        if (stance == null) {
            finish(actor, w, Outcome.FAILED, null, "No standable face in reach");
            return;
        }
        if (SchismNavigation.move(actor, stance, w)) {
            w.goal = stance;
            w.pathTicks = w.staleTicks = 0;
            w.bestDistance = Double.POSITIVE_INFINITY;
            w.status = "Walking to build at " + target.toShortString();
            event(w, "Walking to " + stance.toShortString() + " for " + job.title());
        } else {
            w.tried.add(stance);
            w.status = "Trying another approach";
        }
    }

    private static boolean survival(Minecraft mc) {
        return mc.player != null && mc.level != null && mc.gameMode != null && mc.player.isAlive()
                && mc.gameMode.getPlayerMode() == GameType.SURVIVAL && !mc.player.hasInfiniteMaterials();
    }

    private static String dimensionOf(ClientLevel level) {
        return level.dimension().identifier().toString();
    }

    private static void place(UUID actor, Worker w, Minecraft mc, int slot, BlockHitResult hit) {
        var job = w.current;
        var p = mc.player;
        var inventory = p.getInventory();
        int originalSlot = inventory.getSelectedSlot();
        var stack = inventory.getItem(slot);
        if (!ConstructionReach.validPlacement(mc.level, p, job.block, job.target, stack, hit)) return;
        // The two vanilla operations below send carried-slot then use-on packets on this worker's own listener.
        // Do not inject arbitrary packets or hold a borrowed Minecraft object across ticks.
        var prediction = (PredictionAccess) mc.level;
        int previousSequence = prediction.schismata$predictionSequence();
        var sent = new InFlight(job, p, w.start, ConstructionReach.hotbarCount(p, job.block));
        var swing = stack.getInteractAnimation();
        SENT.put(actor, sent);
        try {
            inventory.setSelectedSlot(slot);
            var result = mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, hit);
            if (result instanceof InteractionResult.Success success
                    && success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
                p.swing(InteractionHand.MAIN_HAND, swing, false);
                if (!stack.isEmpty() && sent.before > ConstructionReach.hotbarCount(p, job.block))
                    p.itemUsed(InteractionHand.MAIN_HAND);
            }
            sent.predicted = result.consumesAction() && mc.level.getBlockState(job.target).is(job.block)
                    && ConstructionReach.hotbarCount(p, job.block) == sent.before - 1;
        } finally {
            int sequence = prediction.schismata$predictionSequence();
            if (sequence != previousSequence) sent.sequence = sequence;
            inventory.setSelectedSlot(originalSlot);
        }
        w.status = "Awaiting server: " + job.title();
        event(w, w.status);
    }

    private static void finish(UUID actor, Worker w, Outcome outcome, InFlight sent, String message) {
        SchismNavigation.stop(actor, w);
        var job = w.current;
        w.result = new PlacementResult(outcome, job.target, job.id, job.dimension, w.start,
                sent == null ? null : sent.feet, sent == null ? -1 : sent.before,
                sent == null ? -1 : ConstructionReach.hotbarCount(sent.player, job.block),
                outcome == Outcome.PLACED, message);
        w.current = null;
        w.resetWork();
        w.status = message;
        event(w, message);
    }

    private static void event(Worker w, String message) {
        if (message.equals(w.events.peekFirst())) return;
        w.events.addFirst(message);
        if (w.events.size() > MAX_EVENTS) w.events.removeLast();
    }
}
