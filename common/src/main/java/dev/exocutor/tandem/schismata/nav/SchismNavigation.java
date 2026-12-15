package dev.exocutor.tandem.schismata.nav;

import baritone.SchismataSession;
import dev.exocutor.tandem.api.SchismRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Bridges Schismata orders to the source-built Baritone fork and one native input lease. */
public final class SchismNavigation {
    private static final Logger LOG = LoggerFactory.getLogger(SchismNavigation.class);
    private static final Map<UUID, Running> RUNNING = new HashMap<>();
    private static final Consumer<UUID> SESSION_TICK = SchismNavigation::backgroundTick;
    private static boolean installed;
    private record Running(BlockPos goal, SchismataSession pathfinder) {}

    private SchismNavigation() {}

    /**
     * Call once on the client thread, after the concrete Minecraft object exists.
     * The adapter will never silently fall back to global Baritone or substitute inputs.
     */
    public static boolean install() {
        if (installed) return true;
        try {
            SchismataSession.enableSessionDriver();
            SchismRuntime.BEFORE_BACKGROUND_TICK.add(SESSION_TICK);
            installed = true;
            LOG.info("Schismata: source-built Baritone v1.20.0 session bridge initialized");
        } catch (LinkageError error) {
            LOG.error("Schismata requires the supplied Baritone fork, not upstream stock Baritone", error);
        }
        return installed;
    }

    /** Invoke only at actual Minecraft client shutdown, never on ordinary world disconnect. */
    public static void shutdown() {
        if (!installed) return;
        installed = false;
        SchismRuntime.BEFORE_BACKGROUND_TICK.remove(SESSION_TICK);
        try {
            for (var id : RUNNING.keySet().toArray(UUID[]::new)) stop(id);
        } finally {
            SchismataSession.shutdownClient(Minecraft.getInstance());
        }
    }

    public static boolean move(UUID id, BlockPos target) {
        if (!installed || id == null || target == null) return false;
        var requested = target.immutable();
        var current = RUNNING.get(id);
        if (current != null && current.goal().equals(requested) && current.pathfinder().active()) return true;
        stop(id);
        try {
            return SchismRuntime.withBackgroundSession(id, mc -> {
                var pathfinder = new SchismataSession(mc, id);
                try {
                    pathfinder.move(mc, requested);
                    RUNNING.put(id, new Running(requested, pathfinder));
                } catch (RuntimeException ex) {
                    pathfinder.close();
                    throw ex;
                }
            }) && RUNNING.containsKey(id);
        } catch (RuntimeException | LinkageError ex) {
            report(id, ex);
            return false;
        }
    }

    public static boolean active(UUID id) {
        var running = RUNNING.get(id);
        return running != null && running.pathfinder().active();
    }

    public static void stop(UUID id) {
        var running = RUNNING.remove(id);
        if (running == null) return;
        SchismRuntime.clear(id);
        try { running.pathfinder().close(); }
        catch (RuntimeException ex) { LOG.warn("Schismata could not close Baritone session {}", id, ex); }
    }

    /** Sweep disconnects and manual takeover. Actual path steps run inside the native hook. */
    public static void tick() {
        if (RUNNING.isEmpty()) return;
        var sessions = SchismRuntime.players();
        for (var id : RUNNING.keySet().toArray(UUID[]::new)) {
            var session = sessions.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
            if (session == null || !session.ready() || session.selected() || !active(id)) stop(id);
        }
    }

    private static void backgroundTick(UUID id) {
        var running = RUNNING.get(id);
        if (running == null) return;
        var pathfinder = running.pathfinder();
        var mc = Minecraft.getInstance();
        try {
            if (!pathfinder.owns(mc, id) || !pathfinder.active()) {
                stop(id);
                return;
            }
            var input = pathfinder.tick(mc);
            if (!pathfinder.active() || !SchismRuntime.apply(id, new SchismRuntime.TaskInput(
                    input.forward(), input.backward(), input.left(), input.right(), input.jump(), input.sneak(),
                    input.sprint(), input.yaw(), input.pitch()))) stop(id);
        } catch (RuntimeException | LinkageError ex) {
            report(id, ex);
        }
    }

    private static void report(UUID id, Throwable error) {
        LOG.warn("Schismata stopped Baritone for session {}", id, error);
        stop(id);
    }
}
