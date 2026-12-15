package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.ChunkResidency;
import dev.exocutor.tandem.Session;
import dev.exocutor.tandem.Tandem;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** Translates a confirmed external blueprint into ordinary tasks for controlled survival sessions. */
public final class SchismWorkPlans {
    public static final int MAX_PLAN = 32;
    private static final int WORK_RADIUS = 24;
    public record Job(BlockPos pos, Identifier block) {
        public Job { pos = pos.immutable(); }
    }
    public record Assignment(int queued, int alreadySatisfied, List<Job> unassigned) {
        public Assignment { unassigned = List.copyOf(unassigned); }
    }

    private SchismWorkPlans() {}

    public static Assignment dispatch(List<Job> jobs, List<UUID> picked, boolean remove) {
        var current = Tandem.active();
        if (current == null || !current.ready() || jobs.isEmpty() || jobs.size() > MAX_PLAN)
            return new Assignment(0,0,jobs);
        var workers = Tandem.sessions().stream().filter(s -> picked.contains(s.id)
                && s.ready() && Tandem.sameWorld(current,s) && s.player.isAlive()
                && !s.player.isSpectator() && !s.player.hasInfiniteMaterials()).toList();
        String dimension = current.level.dimension().identifier().toString();
        List<Job> sorted = new ArrayList<>(jobs);
        sorted.sort(Comparator.comparingInt(job -> (remove ? -1 : 1)*job.pos().getY()));
        int started = 0, satisfied = 0;
        List<Job> left = new ArrayList<>();
        var unique = new java.util.HashSet<BlockPos>();
        for (var job : sorted) {
            if (!unique.add(job.pos())) continue;
            boolean queued = false;
            boolean already = false;
            var ranked = workers.stream().filter(s -> eligible(s,job,remove))
                    .sorted(Comparator.comparingDouble(s -> score(s,job,remove,dimension))).toList();
            for (var s : ranked) {
                var state = s.level.getBlockState(job.pos());
                if (remove ? state.isAir() : job.block().equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()))) {
                    already = true;
                    break;
                }
                if (remove ? SchismataOrders.mine(s.id,job.pos(),job.block(),dimension,true)
                           : SchismataBuilding.request(s.id,job.pos(),job.block(),dimension,true)) {
                    queued = true;
                    break;
                }
            }
            if (queued) started++;
            else if (already) satisfied++;
            else left.add(job);
        }
        return new Assignment(started,satisfied,left);
    }

    private static boolean eligible(Session s, Job job, boolean remove) {
        if (!ChunkResidency.loaded(s.level,job.pos()) || s.level.isOutsideBuildHeight(job.pos())
                || !s.level.getWorldBorder().isWithinBounds(job.pos())
                || s.player.position().distanceToSqr(Vec3.atCenterOf(job.pos())) > WORK_RADIUS * WORK_RADIUS) return false;
        var state = s.level.getBlockState(job.pos());
        if (remove) return !SchismataBuilding.hasOrders(s.id) && (state.isAir() ||
                !state.hasBlockEntity() && state.getDestroySpeed(s.level,job.pos()) >= 0
                && job.block().equals(BuiltInRegistries.BLOCK.getKey(state.getBlock())));
        return !SchismataOrders.hasOrders(s.id)
                && (job.block().equals(BuiltInRegistries.BLOCK.getKey(state.getBlock())) ||
                    state.canBeReplaced() && s.level.getFluidState(job.pos()).isEmpty());
    }

    private static double score(Session s, Job job, boolean remove, String dimension) {
        if (remove) return s.player.position().distanceToSqr(Vec3.atCenterOf(job.pos()))
                + 8 * SchismataOrders.queue(s.id).size();
        return SchismataBuilding.candidateScore(s.id,job.pos(),job.block(),dimension);
    }
}
