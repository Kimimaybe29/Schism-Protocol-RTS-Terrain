package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.ChunkResidency;
import dev.exocutor.tandem.Session;
import dev.exocutor.tandem.Tandem;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/** Resolve one coherent native terrain source, never a merged simulation or copied chunk cache. */
public final class TacticalTerrain {
    /** A borrowed client-thread world. Revalidate before each use and drop it when no longer valid. */
    public record Source(Session session, ClientLevel level) {}

    private static final int SOURCE_HYSTERESIS = 2;

    private TacticalTerrain() {}

    /**
     * Prefer a better-covered 3x3 neighborhood (foreground on ties), but retain a viable
     * previous source unless a materially better one appears. Null is honest missing coverage.
     */
    public static Source resolve(Session anchor, Source previous, int blockX, int blockZ) {
        if (!liveAnchor(anchor)) return null;
        int x = blockX >> 4, z = blockZ >> 4;
        Source winner = null;
        int best = 0;
        for (var s : Tandem.sessions()) {
            var candidate = new Source(s, s.level);
            if (!valid(anchor, candidate) || !ChunkResidency.loaded(candidate.level, x, z)) continue;
            int coverage = coverage(candidate.level, x, z);
            if (winner == null || coverage > best || coverage == best && s == anchor) {
                winner = candidate;
                best = coverage;
            }
        }
        if (valid(anchor, previous) && ChunkResidency.loaded(previous.level, x, z)
                && coverage(previous.level, x, z) + SOURCE_HYSTERESIS >= best)
            return previous;
        return winner;
    }

    /** Recheck actual owner level and connection before any read or frame presentation. */
    public static boolean valid(Session anchor, Source candidate) {
        return liveAnchor(anchor) && candidate != null && candidate.session != null
            && candidate.level != null && candidate.level == candidate.session.level
            && live(candidate.session) && Tandem.sameWorld(anchor, candidate.session);
    }

    /** No line-of-sight or block command may span an unknown part of the displayed source. */
    public static boolean hasRayCoverage(Source candidate, Vec3 from, Vec3 to) {
        return valid(Tandem.active(), candidate) && ChunkResidency.coversRay(candidate.level, from, to);
    }

    private static boolean liveAnchor(Session anchor) {
        var mc = Tandem.client();
        return mc != null && mc.isSameThread() && !Tandem.inBackground() && anchor != null
            && anchor == Tandem.active() && anchor.level == mc.level && anchor.player == mc.player && live(anchor);
    }

    private static boolean live(Session s) {
        return s.ready() && s.player.isAlive() && !s.player.isRemoved() && s.player.level() == s.level
            && s.player.connection.getLevel() == s.level && s.player.connection.getConnection() == s.connection;
    }

    private static int coverage(ClientLevel level, int x, int z) {
        int loaded = 0;
        for (int i = -1; i <= 1; i++)
            for (int j = -1; j <= 1; j++)
                if (ChunkResidency.loaded(level, x+i, z+j)) loaded++;
        return loaded;
    }
}
