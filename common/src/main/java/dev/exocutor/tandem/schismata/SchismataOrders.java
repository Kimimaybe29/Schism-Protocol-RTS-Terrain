package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.api.SchismRuntime;
import dev.exocutor.tandem.api.SchismRuntime.PlayerSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Client-thread order planner: one FIFO per player, with explicit manual takeover.
 * It decides what to do next; Baritone decides how to walk there.
 */
public final class SchismataOrders {
    public interface Navigation {
        boolean move(UUID player, BlockPos targetFeet);
        void stop(UUID player);
        boolean active(UUID player);
    }

    public interface Mining {
        MineStep step(UUID player, BlockPos target);
        /** Typed jobs must keep the expected identifier in the native lease, not just preflight it here. */
        default MineStep stepTyped(UUID player, BlockPos target, Identifier expectedType) {
            return MineStep.valueOf(SchismRuntime.mine(player, target, Objects.requireNonNull(expectedType)).name());
        }
        void cancel(UUID player);
    }

    public enum MineStep { RUNNING, DONE, OUT_OF_REACH, OCCLUDED, BLOCKED, UNSUPPORTED_MODE, PROTECTED, CHANGED, DENIED }

    private enum Kind { MOVE, MINE, ATTACK }
    private record Order(Kind kind, BlockPos target, String dimension, UUID targetEntity, String targetName,
                         Identifier blockType, boolean batch) {
        String description() {
            if (kind == Kind.ATTACK) return "Attack " + targetName;
            return (kind == Kind.MOVE ? "Move to " : "Mine ")
                    + target.getX() + ", " + target.getY() + ", " + target.getZ();
        }
    }

    private static final int MAX_QUEUE = 16;
    private static final int MAX_ORDER_TICKS = 20 * 180;
    private static final int RESTART_DELAY = 20;
    private static final int MAX_PATH_ATTEMPTS = 3;
    private static final int MAX_BATCH_TARGET_TICKS = 20 * 50;
    private static final int MAX_BATCH_STANCES = 6;
    private static final int MAX_STANCE_TICKS = 20 * 10;
    private static final int MAX_STANCE_STALE_TICKS = 20 * 5;
    private static final int MAX_UNLOADED_TARGET_TICKS = 20 * 5;
    private static final int OBSERVE_AIR_TICKS = 4;
    private static final Map<UUID, Plan> PLANS = new HashMap<>();
    private static final Map<UUID, Trail> TRAILS = new HashMap<>();
    private static Navigation navigation;
    private static Mining mining;

    private SchismataOrders() {}

    private static final class Plan {
        final ArrayDeque<Order> queue = new ArrayDeque<>();
        Order current;
        String status = "Idle";
        int ticks;
        int restartDelay;
        int pathAttempts;
        boolean pathRequested;
        boolean miningStarted;
        boolean attacking;
        boolean paused;
        BlockPos trackedMob;
        final Set<BlockPos> mineTried = new HashSet<>();
        BlockPos mineGoal, mineRejectedAt;
        int mineRouteTicks, mineStaleTicks, mineUnknownTicks;
        double mineBest;
        boolean mineObservedRunning;
        int mineAirTicks;
        Identifier mineExpectedType;

        void resetMineApproach() {
            mineTried.clear();
            mineGoal = null;
            mineRejectedAt = null;
            mineRouteTicks = mineStaleTicks = mineUnknownTicks = 0;
            mineBest = Double.POSITIVE_INFINITY;
        }

        void resetExecution() {
            ticks = 0;
            restartDelay = 0;
            pathAttempts = 0;
            pathRequested = false;
            miningStarted = false;
            attacking = false;
            paused = false;
            trackedMob = null;
            mineObservedRunning = false;
            mineAirTicks = 0;
            mineExpectedType = null;
            resetMineApproach();
        }
    }

    private static final class Trail {
        final ArrayDeque<String> recent = new ArrayDeque<>();
        String dimension;
        float health;
        boolean ready;
        int collisions;
    }

    public static List<String> events(UUID player) {
        var trail = TRAILS.get(player);
        return trail == null ? List.of() : List.copyOf(trail.recent);
    }

    private static void event(UUID id, String key, Object... args) {
        var trail = TRAILS.computeIfAbsent(id, ignored -> new Trail());
        String text = Component.translatable("schismata.log." + key, args).getString();
        if (text.equals(trail.recent.peekFirst())) return;
        trail.recent.addFirst(text);
        if (trail.recent.size() > 8) trail.recent.removeLast();
    }

    public static void installNavigation(Navigation backend) {
        navigation = Objects.requireNonNull(backend);
    }

    public static void installMining(Mining backend) {
        mining = Objects.requireNonNull(backend);
    }

    public static boolean move(UUID player, BlockPos feet, boolean append) {
        return submit(player, feet, append, Kind.MOVE);
    }

    public static boolean mine(UUID player, BlockPos target, boolean append) {
        return submit(player, target, append, Kind.MINE);
    }

    public static boolean move(UUID player, BlockPos feet, String dimension, boolean append) {
        return submit(player, feet, dimension, append, Kind.MOVE);
    }

    public static boolean mine(UUID player, BlockPos target, String dimension, boolean append) {
        return mine(player, target, MiningBatch.observedType(player, target), dimension, append);
    }

    /** One explicit block only. Its identifier is rechecked in the actor's own world before every strike. */
    public static boolean mine(UUID player, BlockPos target, Identifier expectedType, String dimension, boolean append) {
        Objects.requireNonNull(player);
        Objects.requireNonNull(target);
        Objects.requireNonNull(dimension);
        return submitOrder(player, new Order(Kind.MINE, target.immutable(), dimension, null, null, expectedType, false), append);
    }

    public static boolean attack(UUID actor, UUID entity, String dimension, boolean append) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(entity);
        Objects.requireNonNull(dimension);
        var target = SchismRuntime.attackTarget(actor, entity);
        if (target.isEmpty() || !target.get().alive() || !dimension.equals(target.get().dimension())) return false;
        return submitOrder(actor, new Order(Kind.ATTACK, null, dimension, entity, target.get().name(), null, false), append);
    }

    public static int mineType(UUID player, Identifier kind, String dimension, boolean append) {
        return mineType(player, kind, null, dimension, append);
    }

    /** Sample the clicked patch when it is near and actually resident in this actor's own world. */
    public static int mineType(UUID player, Identifier kind, BlockPos sample, String dimension, boolean append) {
        Objects.requireNonNull(player);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(dimension);
        int queued = 0;
        var reserved = reservedMiningTargets(player, dimension, append);
        for (var target : MiningBatch.sample(player, kind, sample, reserved)) {
            if (submitOrder(player, new Order(Kind.MINE, target, dimension, null, null, kind, true), append || queued != 0))
                queued++;
        }
        if (queued == 0) event(player, "no_type", kind);
        return queued;
    }

    private static Set<BlockPos> reservedMiningTargets(UUID player, String dimension, boolean append) {
        Set<BlockPos> reserved = new HashSet<>();
        for (var entry : PLANS.entrySet()) {
            boolean own = player.equals(entry.getKey());
            if (own ? !append : !SchismRuntime.sameWorld(player, entry.getKey())) continue;
            var plan = entry.getValue();
            reserve(reserved, plan.current, dimension);
            for (var order : plan.queue) reserve(reserved, order, dimension);
        }
        return reserved;
    }

    private static void reserve(Set<BlockPos> reserved, Order order, String dimension) {
        if (order != null && order.kind == Kind.MINE && dimension.equals(order.dimension)) reserved.add(order.target);
    }

    public static int attackType(UUID player, Identifier kind, String dimension, boolean append) {
        Objects.requireNonNull(kind);
        int queued = 0;
        for (var target : TypedTargets.entities(player, kind)) {
            if (attack(player, target.id(), dimension, append || queued != 0)) queued++;
        }
        if (queued == 0) event(player, "no_type", kind);
        return queued;
    }

    private static boolean submit(UUID id, BlockPos pos, boolean append, Kind kind) {
        for (PlayerSnapshot player : SchismRuntime.players()) {
            if (player.id().equals(id)) {
                return submit(id, pos, player.dimension(), append, kind);
            }
        }
        return false;
    }

    private static boolean submit(UUID id, BlockPos pos, String dimension, boolean append, Kind kind) {
        Objects.requireNonNull(id);
        Objects.requireNonNull(pos);
        Objects.requireNonNull(dimension);
        if (kind == Kind.MINE) return mine(id, pos, dimension, append);
        return submitOrder(id, new Order(kind, pos.immutable(), dimension, null, null, null, false), append);
    }

    private static boolean submitOrder(UUID id, Order order, boolean append) {
        Kind kind = order.kind;
        var player = SchismRuntime.players().stream().filter(p -> p.id().equals(id)).findFirst();
        if (player.isEmpty() || !player.get().ready() || !order.dimension.equals(player.get().dimension())) {
            return false;
        }
        Plan plan = PLANS.computeIfAbsent(id, ignored -> new Plan());
        if (navigation == null || (kind == Kind.MINE && mining == null)) {
            if (plan.current == null && plan.queue.isEmpty()) {
                plan.status = kind == Kind.MINE ? "Mining backend unavailable" : "Baritone backend unavailable";
            }
            return false;
        }
        if (append && plan.queue.size() >= MAX_QUEUE) return false;
        if (!append) {
            cancelActions(id, plan);
            plan.queue.clear();
            plan.current = null;
            plan.resetExecution();
        }
        plan.queue.add(order);
        event(id, "queued", order.description());
        if (plan.current == null) plan.status = "Queued: " + plan.queue.peek().description();
        return true;
    }

    public static void stop(UUID player) {
        Plan plan = PLANS.get(player);
        if (plan == null) return;
        cancelActions(player, plan);
        plan.queue.clear();
        plan.current = null;
        plan.resetExecution();
        plan.status = "Stopped";
        event(player, "stopped");
    }

    public static boolean hasOrders(UUID player) {
        Plan plan = PLANS.get(player);
        return plan != null && (plan.current != null || !plan.queue.isEmpty());
    }

    public static boolean clearOrders(UUID player) {
        if (!hasOrders(player)) return false;
        stop(player);
        return true;
    }

    public static int clearAllOrders() {
        int affected = 0;
        for (UUID id : List.copyOf(PLANS.keySet())) if (clearOrders(id)) affected++;
        return affected;
    }

    public static String status(UUID player) {
        Plan plan = PLANS.get(player);
        if (plan == null) return "Idle";
        return plan.queue.isEmpty() ? plan.status : plan.status + " (+" + plan.queue.size() + ")";
    }

    public static List<String> queue(UUID player) {
        Plan plan = PLANS.get(player);
        return plan == null ? List.of() : plan.queue.stream().map(Order::description).toList();
    }

    public static void tick() {
        var connected = new HashSet<UUID>();
        for (PlayerSnapshot player : SchismRuntime.players()) {
            connected.add(player.id());
            Plan plan = PLANS.get(player.id());
            observe(player, plan);
            if (plan != null) tickPlayer(player, plan);
        }
        TRAILS.keySet().retainAll(connected);
        var entries = PLANS.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (!connected.contains(entry.getKey())) {
                cancelActions(entry.getKey(), entry.getValue());
                entries.remove();
            }
        }
    }

    private static void observe(PlayerSnapshot p, Plan plan) {
        var t = TRAILS.computeIfAbsent(p.id(), ignored -> new Trail());
        if (p.ready() && t.ready && p.health() < t.health - .01f) {
            event(p.id(), "damage", Math.round((t.health - p.health()) * 10f) / 10f);
        } else if (!p.ready() && t.ready) {
            event(p.id(), p.health() <= 0 ? "down" : "unready");
        }
        if (p.ready() && t.dimension != null && !p.dimension().equals(t.dimension))
            event(p.id(), "dimension", p.dimension());
        if (p.ready()) t.dimension = p.dimension();
        if (p.ready() && p.horizontalCollision() && plan != null && plan.pathRequested) {
            if (++t.collisions == 15) event(p.id(), "obstacle");
        } else t.collisions = 0;
        t.ready = p.ready();
        t.health = p.health();
    }

    private static void tickPlayer(PlayerSnapshot player, Plan plan) {
        if (plan.current == null) {
            plan.current = plan.queue.poll();
            if (plan.current == null) return;
            plan.resetExecution();
            event(player.id(), "started", plan.current.description());
        }
        UUID id = player.id();
        Order order = plan.current;
        if (!SchismRuntime.canAutomate(id)) {
            cancelActions(id, plan);
            plan.restartDelay = 0;
            plan.pathAttempts = 0;
            plan.status = player.ready() && player.selected() ? "Paused for manual control: " + order.description() : "Waiting for player";
            if (!plan.paused) {
                plan.resetMineApproach();
                event(id, "paused", order.description());
            }
            plan.paused = true;
            return;
        }
        if (plan.paused) {
            event(id, "resumed", order.description());
            plan.paused = false;
        }
        if (!player.dimension().equals(order.dimension)) {
            finish(id, plan, "Cancelled: player changed dimension");
            return;
        }
        if (++plan.ticks > (order.batch ? MAX_BATCH_TARGET_TICKS : MAX_ORDER_TICKS)) {
            finish(id, plan, "Timed out: " + order.description());
            return;
        }

        if (order.kind == Kind.ATTACK) {
            attackStep(player, plan, order);
            return;
        }
        if (order.kind == Kind.MOVE && arrived(player, order.target)) {
            finish(id, plan, "Arrived: " + order.target.toShortString());
            return;
        }
        if (order.kind == Kind.MINE) {
            mineStep(player, plan, order);
            return;
        }

        plan.status = order.description();
        if (plan.restartDelay > 0 && --plan.restartDelay > 0) return;
        if (plan.pathRequested && navigation.active(id)) return;
        if (plan.pathAttempts >= MAX_PATH_ATTEMPTS) {
            finish(id, plan, "No route: " + order.description());
            return;
        }
        BlockPos feet = order.target;
        plan.pathAttempts++;
        plan.restartDelay = RESTART_DELAY;
        plan.pathRequested = navigation.move(id, feet);
    }

    /** One exact block whether requested by a click, an explicit plan, or a batch. */
    private static void mineStep(PlayerSnapshot player, Plan plan, Order order) {
        UUID id = player.id();
        BlockPos target = order.target;
        Identifier expected = order.blockType == null ? plan.mineExpectedType : order.blockType;
        switch (MiningBatch.targetState(id, target, expected)) {
            case ABSENT -> {
                if (plan.mineObservedRunning && ++plan.mineAirTicks < OBSERVE_AIR_TICKS) {
                    if (plan.miningStarted) mining.cancel(id);
                    plan.miningStarted = false;
                    stopMiningWalk(id, plan);
                    plan.status = "Checking block removal: " + target.toShortString();
                } else {
                    finish(id, plan, (plan.mineObservedRunning ? "Block removed: " : "Block already absent: ")
                        + target.toShortString());
                }
                return;
            }
            case CHANGED -> {
                finish(id, plan, "Skipped changed block: " + target.toShortString());
                return;
            }
            case PROTECTED -> {
                finish(id, plan, "Protected or unbreakable block: " + target.toShortString());
                return;
            }
            case UNSUPPORTED_MODE -> {
                finish(id, plan, "RTS mining disabled in Creative / Spectator: " + target.toShortString());
                return;
            }
            case DENIED -> {
                finish(id, plan, "Mining denied by game rules or item: " + target.toShortString());
                return;
            }
            case UNKNOWN -> {
                if (plan.miningStarted) mining.cancel(id);
                plan.miningStarted = false;
                plan.status = "Waiting for terrain: " + target.toShortString();
                if (++plan.mineUnknownTicks > MAX_UNLOADED_TARGET_TICKS)
                    finish(id, plan, "Skipped unloaded block: " + target.toShortString());
                return;
            }
            case KNOWN -> {
                plan.mineAirTicks = plan.mineUnknownTicks = 0;
                if (expected == null) {
                    expected = MiningBatch.observedType(id, target);
                    plan.mineExpectedType = expected;
                    if (expected == null) return;
                }
            }
        }

        var feet = BlockPos.containing(player.x(), player.y(), player.z());
        if (!feet.equals(plan.mineRejectedAt) && MiningBatch.visibleFromActor(id, target)) {
            var step = mining.stepTyped(id, target, expected);
            switch (step) {
                case DONE -> {
                    plan.status = "Checking block removal: " + target.toShortString();
                    return;
                }
                case RUNNING -> {
                    stopMiningWalk(id, plan);
                    plan.miningStarted = true;
                    plan.mineObservedRunning = true;
                    plan.status = order.description();
                    return;
                }
                case PROTECTED -> { finish(id, plan, "Protected or unbreakable block: " + target.toShortString()); return; }
                case CHANGED -> { finish(id, plan, "Skipped changed block: " + target.toShortString()); return; }
                case UNSUPPORTED_MODE -> {
                    finish(id, plan, "RTS mining disabled in Creative / Spectator: " + target.toShortString());
                    return;
                }
                case DENIED -> { finish(id, plan, "Mining denied by game rules or item: " + target.toShortString()); return; }
                case OCCLUDED, OUT_OF_REACH, BLOCKED -> {
                    mining.cancel(id);
                    plan.miningStarted = false;
                    plan.mineRejectedAt = feet;
                }
            }
        } else if (plan.miningStarted) {
            mining.cancel(id);
            plan.miningStarted = false;
        }

        plan.status = "Approaching block: " + target.toShortString();
        if (plan.mineGoal != null) {
            ++plan.mineRouteTicks;
            double remaining = Math.sqrt(playerDistanceSquared(player, plan.mineGoal));
            if (remaining < plan.mineBest - .25) {
                plan.mineBest = remaining;
                plan.mineStaleTicks = 0;
            } else ++plan.mineStaleTicks;
            boolean hasLiveRoute = plan.pathRequested && (plan.mineRouteTicks <= 8 || navigation.active(id));
            if (hasLiveRoute && !arrived(player, plan.mineGoal)
                    && plan.mineRouteTicks < MAX_STANCE_TICKS && plan.mineStaleTicks < MAX_STANCE_STALE_TICKS) return;
            stopMiningWalk(id, plan);
        }
        if (plan.restartDelay > 0 && --plan.restartDelay > 0) return;
        if (plan.mineTried.size() >= MAX_BATCH_STANCES) {
            finish(id, plan, "Skipped unreachable block: " + target.toShortString());
            return;
        }
        var stance = MiningBatch.stance(id, target, plan.mineTried);
        if (stance == null) {
            finish(id, plan, "No safe stance with a clear mining face: " + target.toShortString());
            return;
        }
        plan.mineTried.add(stance);
        plan.mineGoal = stance;
        plan.mineBest = Math.sqrt(playerDistanceSquared(player, stance));
        plan.mineRouteTicks = plan.mineStaleTicks = 0;
        plan.pathRequested = navigation.move(id, stance);
        plan.restartDelay = 4;
    }

    private static void stopMiningWalk(UUID id, Plan plan) {
        if (plan.pathRequested) navigation.stop(id);
        plan.pathRequested = false;
        plan.mineGoal = null;
        plan.mineRouteTicks = plan.mineStaleTicks = 0;
    }

    private static double playerDistanceSquared(PlayerSnapshot player, BlockPos feet) {
        double dx = feet.getX()+.5-player.x(), dy = feet.getY()-player.y(), dz = feet.getZ()+.5-player.z();
        return dx*dx + dy*dy + dz*dz;
    }

    private static void attackStep(PlayerSnapshot player, Plan plan, Order order) {
        UUID id = player.id();
        switch (SchismRuntime.attack(id, order.targetEntity)) {
            case DONE -> finish(id, plan, "Target defeated: " + order.targetName);
            case LOST -> finish(id, plan, "Lost target: " + order.targetName);
            case BLOCKED -> finish(id, plan, "Cannot attack: " + order.targetName);
            case RUNNING -> {
                if (plan.pathRequested) navigation.stop(id);
                plan.pathRequested = false;
                plan.restartDelay = 0;
                plan.pathAttempts = 0;
                plan.attacking = true;
                plan.status = "Attacking: " + order.targetName;
            }
            case OUT_OF_REACH -> {
                if (plan.attacking) SchismRuntime.cancelAttack(id);
                plan.attacking = false;
                var entity = SchismRuntime.attackTarget(id, order.targetEntity);
                if (entity.isEmpty() || !entity.get().alive()) {
                    finish(id, plan, "Lost target: " + order.targetName);
                    return;
                }
                var target = entity.get();
                var feet = BlockPos.containing(target.x(), target.y(), target.z());
                if (plan.trackedMob == null) plan.trackedMob = feet;
                if (plan.restartDelay > 0 && --plan.restartDelay > 0) return;
                if (feet.distSqr(plan.trackedMob) >= 4) {
                    if (plan.pathRequested) navigation.stop(id);
                    plan.pathRequested = false;
                    plan.pathAttempts = 0;
                    plan.trackedMob = feet;
                }
                plan.status = "Approaching: " + order.targetName;
                if (plan.pathRequested && navigation.active(id)) return;
                if (plan.pathAttempts >= MAX_PATH_ATTEMPTS) {
                    finish(id, plan, "No route to target: " + order.targetName);
                    return;
                }
                // The UUID never changes. Baritone chooses a walking route, never the attack target.
                plan.pathRequested = navigation.move(id, approach(player, feet, plan.pathAttempts++));
                plan.restartDelay = RESTART_DELAY;
            }
        }
    }

    private static boolean arrived(PlayerSnapshot player, BlockPos goal) {
        return Math.abs(player.y() - goal.getY()) <= 0.75
                && Math.abs(player.x() - (goal.getX() + 0.5)) <= 0.56
                && Math.abs(player.z() - (goal.getZ() + 0.5)) <= 0.56;
    }

    private static BlockPos approach(PlayerSnapshot player, BlockPos block, int attempt) {
        // Try the approach facing the player first, then its two neighbors.
        double dx = player.x() - (block.getX() + 0.5);
        double dz = player.z() - (block.getZ() + 0.5);
        int x = Math.abs(dx) >= Math.abs(dz) ? (dx < 0 ? -1 : 1) : 0;
        int z = x == 0 ? (dz < 0 ? -1 : 1) : 0;
        if (attempt == 1) return block.offset(-z, 0, x);
        if (attempt == 2) return block.offset(z, 0, -x);
        return block.offset(x, 0, z);
    }

    private static void finish(UUID id, Plan plan, String result) {
        cancelActions(id, plan);
        plan.current = null;
        plan.resetExecution();
        plan.status = result;
        event(id, "result", result);
    }

    private static void cancelActions(UUID id, Plan plan) {
        if (plan.pathRequested && navigation != null) navigation.stop(id);
        if (plan.miningStarted && mining != null) mining.cancel(id);
        if (plan.attacking) SchismRuntime.cancelAttack(id);
        plan.attacking = false;
        plan.pathRequested = false;
        plan.miningStarted = false;
    }
}
