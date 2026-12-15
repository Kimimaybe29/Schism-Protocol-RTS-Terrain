package dev.exocutor.tandem.schismata;

import dev.exocutor.tandem.Session;
import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.api.SchismRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** A single, bounded sample of the actor's loaded world. Never breaks or attacks while scanning. */
final class TypedTargets {
    static final int LIMIT = 3;
    private static final int BLOCK_RADIUS = 8, ENTITY_RADIUS = 12;

    private TypedTargets() {}

    record EntityChoice(UUID id, String name) {}

    static List<BlockPos> blocks(UUID id, Identifier kind) {
        Session actor = find(id);
        if (actor == null) return List.of();
        var level = actor.level;
        var o = actor.player.blockPosition();
        var found = new ArrayList<BlockPos>();
        for (int x = -BLOCK_RADIUS; x <= BLOCK_RADIUS; x++) {
            for (int z = -BLOCK_RADIUS; z <= BLOCK_RADIUS; z++) {
                if (x*x+z*z > BLOCK_RADIUS*BLOCK_RADIUS) continue;
                var col = o.offset(x, 0, z);
                if (!level.hasChunkAt(col)) continue;
                for (int y = -3; y <= 3; y++) {
                    var p = col.offset(0,y,0);
                    var state = level.getBlockState(p);
                    if (state.isAir() || !kind.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()))
                            || state.hasBlockEntity() || state.getDestroySpeed(level,p) < 0) continue;
                    for (Direction dir : Direction.values()) {
                        var face = p.relative(dir);
                        if (level.hasChunkAt(face) && level.getFluidState(face).isEmpty()
                                && level.getBlockState(face).getCollisionShape(level, face).isEmpty()) {
                            found.add(p);
                            break;
                        }
                    }
                }
            }
        }
        return found.stream().sorted(Comparator.comparingDouble(p -> p.distSqr(o))).limit(LIMIT).toList();
    }

    /** True only for the requested block or an air state observed after mining that block began. */
    static boolean stillMatches(UUID id, BlockPos pos, Identifier kind, boolean started) {
        Session actor = find(id);
        if (actor == null || !actor.level.hasChunkAt(pos)) return false;
        var state = actor.level.getBlockState(pos);
        if (state.isAir()) return started;
        return kind.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    static List<EntityChoice> entities(UUID id, Identifier kind) {
        Session actor = find(id);
        if (actor == null) return List.of();
        var origin = actor.player.position();
        var bounds = new AABB(origin, origin).inflate(ENTITY_RADIUS, 6, ENTITY_RADIUS);
        return actor.level.getEntitiesOfClass(Mob.class, bounds, mob -> SchismRuntime.isAttackableMob(mob)
                        && kind.equals(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()))
                        && mob.distanceToSqr(origin) <= ENTITY_RADIUS * ENTITY_RADIUS)
                .stream().sorted(Comparator.comparingDouble(mob -> mob.distanceToSqr(origin))).limit(LIMIT)
                .map(mob -> new EntityChoice(mob.getUUID(), mob.getName().getString()))
                .toList();
    }

    private static Session find(UUID id) {
        for (Session session : Tandem.sessions()) {
            if (session.id.equals(id) && session.ready()) return session;
        }
        return null;
    }
}
