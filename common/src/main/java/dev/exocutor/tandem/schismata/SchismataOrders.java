package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.api.SchismRuntime;
import dev.exocutor.tandem.api.SchismRuntime.PlayerSnapshot;
import net.minecraft.core.BlockPos;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
        void cancel(UUID player);
    }

    public enum MineStep { RUNNING, DONE, OUT_OF_REACH, BLOCKED }

    private enum Kind { MOVE, MINE }
    private record Order(Kind kind, BlockPos target, String dimension) {
        String description() {
            return (kind == Kind.MOVE ? "Move to " : "Mine ")
                    + target.getX() + ", " + target.getY() + ", " + target.getZ();
        }
    }

    private static final int MAX_QUEUE = 16;
    private static final int MAX_ORDER_TICKS = 20 * 180;
    private static final int RESTART_DELAY = 20;
    private static final int MAX_PATH_ATTEMPTS = 3;
    private static final Map<UUID, Plan> PLANS = new HashMap<>();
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

        void resetExecution() {
            ticks = 0;
            restartDelay = 0;
            pathAttempts = 0;
            pathRequested = false;
            miningStarted = false;
        }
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
        return submit(player, target, dimension, append, Kind.MINE);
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
        var player = SchismRuntime.players().stream().filter(p -> p.id().equals(id)).findFirst();
        if (player.isEmpty() || !player.get().ready() || !dimension.equals(player.get().dimension())) {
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
        plan.queue.add(new Order(kind, pos.immutable(), dimension));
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
        if (PLANS.isEmpty()) return;
        var connected = new HashSet<UUID>();
        for (PlayerSnapshot player : SchismRuntime.players()) {
            connected.add(player.id());
            Plan plan = PLANS.get(player.id());
            if (plan != null) tickPlayer(player, plan);
        }
        var entries = PLANS.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (!connected.contains(entry.getKey())) {
                cancelActions(entry.getKey(), entry.getValue());
                entries.remove();
            }
        }
    }

    private static void tickPlayer(PlayerSnapshot player, Plan plan) {
        if (plan.current == null) {
            plan.current = plan.queue.poll();
            if (plan.current == null) return;
            plan.resetExecution();
        }
        UUID id = player.id();
        Order order = plan.current;
        if (!player.ready() || player.selected()) {
            cancelActions(id, plan);
            plan.restartDelay = 0;
            plan.pathAttempts = 0;
            plan.status = player.selected() ? "Paused for manual control: " + order.description() : "Waiting for player";
            return;
        }
        if (!player.dimension().equals(order.dimension)) {
            finish(id, plan, "Cancelled: player changed dimension");
            return;
        }
        if (++plan.ticks > MAX_ORDER_TICKS) {
            finish(id, plan, "Timed out: " + order.description());
            return;
        }

        if (order.kind == Kind.MOVE && arrived(player, order.target)) {
            finish(id, plan, "Arrived: " + order.target.toShortString());
            return;
        }
        if (order.kind == Kind.MINE && (nearBlock(player, order.target) || plan.miningStarted)) {
            MineStep step = mining.step(id, order.target);
            if (step != MineStep.OUT_OF_REACH && plan.pathRequested) {
                navigation.stop(id);
                plan.pathRequested = false;
            }
            if (step == MineStep.DONE) {
                finish(id, plan, "Block removed: " + order.target.toShortString());
                return;
            }
            if (step == MineStep.RUNNING) {
                plan.miningStarted = true;
                plan.status = order.description();
                return;
            }
            if (step == MineStep.BLOCKED) {
                finish(id, plan, "Cannot mine: " + order.target.toShortString());
                return;
            }
            plan.miningStarted = false;
        }

        plan.status = order.description();
        if (plan.restartDelay > 0 && --plan.restartDelay > 0) return;
        if (plan.pathRequested && navigation.active(id)) return;
        if (plan.pathAttempts >= MAX_PATH_ATTEMPTS) {
            finish(id, plan, "No route: " + order.description());
            return;
        }
        BlockPos feet = order.kind == Kind.MOVE ? order.target : approach(player, order.target, plan.pathAttempts);
        plan.pathAttempts++;
        plan.restartDelay = RESTART_DELAY;
        plan.pathRequested = navigation.move(id, feet);
    }

    private static boolean arrived(PlayerSnapshot player, BlockPos goal) {
        return Math.abs(player.y() - goal.getY()) <= 0.75
                && Math.abs(player.x() - (goal.getX() + 0.5)) <= 0.56
                && Math.abs(player.z() - (goal.getZ() + 0.5)) <= 0.56;
    }

    private static boolean nearBlock(PlayerSnapshot player, BlockPos target) {
        double dx = player.x() - (target.getX() + 0.5);
        double dy = player.y() + 1.62 - (target.getY() + 0.5);
        double dz = player.z() - (target.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz < 16.0;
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
    }

    private static void cancelActions(UUID id, Plan plan) {
        if (plan.pathRequested && navigation != null) navigation.stop(id);
        if (plan.miningStarted && mining != null) mining.cancel(id);
        plan.pathRequested = false;
        plan.miningStarted = false;
    }
}
