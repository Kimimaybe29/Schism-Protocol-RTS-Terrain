package dev.exocutor.tandem;

import dev.exocutor.tandem.api.SchismRuntime.AttackResult;
import dev.exocutor.tandem.api.SchismRuntime.AttackTargetSnapshot;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** An explicit, short melee lease for one unprotected mob in one local player's own world. */
final class SessionCombat {
    private static final int LEASE_TICKS = 3;
    private static final double[] AIM_LEVELS = {.5, .75, .25};
    private UUID wanted;
    private LocalPlayer owner;
    private ClientLevel world;
    private long expiry = Long.MIN_VALUE;

    static Optional<AttackTargetSnapshot> describe(Session s, UUID id) {
        if (!s.ready() || s.player.level() != s.level) return Optional.empty();
        var target = s.level.getEntity(id);
        if (!eligibleMob(s.level, target) || target.isInvisibleTo(s.player)) return Optional.empty();
        return Optional.of(new AttackTargetSnapshot(id, target.getDisplayName().getString(),
            s.level.dimension().identifier().toString(), target.getX(), target.getY(), target.getZ(), target.isAlive()));
    }

    AttackResult request(Session s, UUID id) {
        var check = inspect(s, id);
        if (check.result != AttackResult.RUNNING) {
            cancel();
            return check.result;
        }
        wanted = id;
        owner = s.player;
        world = s.level;
        expiry = s.logicalTicks() + LEASE_TICKS;
        return AttackResult.RUNNING;
    }

    void cancel() {
        wanted = null;
        owner = null;
        world = null;
        expiry = Long.MIN_VALUE;
    }

    void tick(Session s) {
        if (wanted == null) return;
        if (s.player != owner || s.level != world || s.logicalTicks() > expiry) {
            cancel();
            return;
        }

        // This is the only call site that performs an attack. Recheck identity, safety and reach
        // after movement; requesting or describing a target never performs an action.
        var check = inspect(s, wanted);
        if (check.result != AttackResult.RUNNING) {
            cancel();
            return;
        }
        var player = s.player;
        var item = player.getMainHandItem();
        if (player.isUsingItem() || player.isHandsBusy() || s.gameMode.isDestroying()
                || player.getAttackStrengthScale(0.0f) < 1.0f || player.cannotAttackWithItem(item, 0)
                || player.getCooldowns().isOnCooldown(item))
            return;

        var delta = check.aim.subtract(player.getEyePosition());
        if (delta.lengthSqr() > 1.0e-8) {
            player.setYRot(Mth.wrapDegrees((float)Math.toDegrees(Math.atan2(-delta.x, delta.z))));
            player.setXRot(Mth.clamp((float)Math.toDegrees(Math.atan2(-delta.y, delta.horizontalDistance())),
                -90.0f, 90.0f));
        }
        s.gameMode.attack(player, check.target);
        player.swing(InteractionHand.MAIN_HAND, item.getAttackAnimation(), false);
    }

    private record Check(AttackResult result, Mob target, Vec3 aim) {
        static Check stop(AttackResult result) { return new Check(result, null, null); }
    }

    private static Check inspect(Session s, UUID id) {
        var player = s.player;
        if (!s.ready() || s.gameMode == null || player.isRemoved() || !player.isAlive()
                || player.level() != s.level || player.isSpectator() || player.hasInfiniteMaterials())
            return Check.stop(AttackResult.BLOCKED);
        var target = s.level.getEntity(id);
        if (target == null || target.isRemoved()) return Check.stop(AttackResult.LOST);
        if (!eligibleMob(s.level, target)) return Check.stop(AttackResult.BLOCKED);
        var mob = (Mob) target;
        if (!mob.isAlive()) return Check.stop(AttackResult.DONE);
        if (!attackableMob(mob) || mob.isInvisibleTo(player) || player.isAlliedTo(mob) || !player.canAttack(mob))
            return Check.stop(AttackResult.BLOCKED);
        if (!ChunkResidency.loaded(s.level, player.blockPosition()) || !ChunkResidency.loaded(s.level, mob.blockPosition()))
            return Check.stop(AttackResult.OUT_OF_REACH);

        var item = player.getMainHandItem();
        // Do not substitute a normal strike for a weapon's separate multi-target action.
        if (!item.isItemEnabled(s.level.enabledFeatures()) || item.has(DataComponents.PIERCING_WEAPON)
                || item.has(DataComponents.KINETIC_WEAPON))
            return Check.stop(AttackResult.BLOCKED);
        var aim = reachableAim(s.level, player, mob, item);
        if (aim == null) return Check.stop(AttackResult.OUT_OF_REACH);
        // Vanilla sword sweeps can affect other entities; decline if any bystander is visible to
        // the client in the vanilla sweep volume. Never acquire or choose a replacement target.
        if (item.is(ItemTags.SWORDS) && !s.level.getEntitiesOfClass(LivingEntity.class,
                mob.getBoundingBox().inflate(1.0, .25, 1.0), e -> e != player && e != mob && e.isAlive()).isEmpty())
            return Check.stop(AttackResult.BLOCKED);
        return new Check(AttackResult.RUNNING, mob, aim);
    }

    static boolean attackableMob(Entity target) {
        return target != null && target.level() instanceof ClientLevel level && eligibleMob(level, target)
            && target.isAlive() && target.isPickable() && target.isAttackable() && !target.isSpectator()
            && !target.isInvulnerable() && !target.isInvisible();
    }

    private static boolean eligibleMob(ClientLevel level, Entity target) {
        // A Player is never a Mob. Never resolve a known owner or treat a pet as a valid target.
        return target instanceof Mob mob && !(mob instanceof TamableAnimal)
            && !(mob instanceof AbstractHorse horse && horse.isTamed())
            && !(mob instanceof OwnableEntity ownable && ownable.getOwnerReference() != null)
            && !mob.isLeashed() && !mob.isRemoved() && mob.level() == level
            && mob.getType().isEnabled(level.enabledFeatures());
    }

    private static Vec3 reachableAim(ClientLevel level, LocalPlayer player, Mob target, ItemStack item) {
        double reach = player.entityInteractionRange();
        var customRange = item.get(DataComponents.ATTACK_RANGE);
        if (customRange != null) reach = Math.min(reach, customRange.effectiveMaxRange(player));
        if (!(reach > 0.0 && Double.isFinite(reach)) || !player.isWithinEntityInteractionRange(target, 0.0))
            return null;

        var eye = player.getEyePosition();
        AABB box = target.getBoundingBox();
        var center = box.getCenter();
        // Check the first pickable entity and vanilla block outline on the ray; never strike
        // through another actor or a wall. Try a few points inside the same chosen hitbox.
        for (double yFraction : AIM_LEVELS) {
            var aim = new Vec3(center.x, Mth.lerp(yFraction, box.minY, box.maxY), center.z);
            var hit = ProjectileUtil.getEntityHitResult(player, eye, aim, new AABB(eye, aim).inflate(1),
                entity -> entity.isPickable() && !entity.isSpectator(), reach * reach);
            if (hit == null || hit.getEntity() != target || eye.distanceToSqr(hit.getLocation()) >= reach * reach)
                continue;
            if (customRange != null && !customRange.isInRange(player, hit.getLocation())) continue;
            if (!ChunkResidency.coversRay(level, eye, hit.getLocation())) continue;
            if (level.clip(new ClipContext(eye, hit.getLocation(), ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.NONE, player)).getType() == HitResult.Type.MISS)
                return aim;
        }
        return null;
    }
}
