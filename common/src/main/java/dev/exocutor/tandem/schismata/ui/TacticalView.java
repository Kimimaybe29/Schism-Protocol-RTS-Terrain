package dev.exocutor.tandem.schismata.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Camera-only transform and the exact inverse frame projection for cursor targeting. */
final class TacticalView {
    private static final float PITCH = 58;
    private final Minecraft client;
    private double centerX, centerZ;
    private float yaw = 45;
    private double height = 21;

    TacticalView(Minecraft client) {
        this.client = client;
        recenter();
    }

    void recenter() {
        if (client.player == null) return;
        centerX = client.player.getX();
        centerZ = client.player.getZ();
    }

    void zoom(double wheel) {
        height = Math.clamp(height * Math.pow(0.86, wheel), 8, 56);
    }

    void rotate(double degrees) { yaw = Mth.wrapDegrees(yaw + (float)degrees); }

    // Pan is in view coordinates: right follows the camera's right vector and
    // up advances along the ground component of the camera's look direction.
    void pan(double right, double forward) {
        if (client.player == null) return;
        double a = Math.toRadians(yaw);
        centerX += -Math.cos(a) * right - Math.sin(a) * forward;
        centerZ += -Math.sin(a) * right + Math.cos(a) * forward;
        double rx = centerX - client.player.getX(), rz = centerZ - client.player.getZ();
        double max = Math.clamp((client.options.getEffectiveRenderDistance() - 1) * 11.0, 18, 94);
        double d = Math.hypot(rx, rz);
        if (d > max) {
            centerX = client.player.getX() + rx * max / d;
            centerZ = client.player.getZ() + rz * max / d;
        }
    }

    SchismataRts.CameraPose pose() {
        var level = client.level;
        var player = client.player;
        double focusY = player.getY();
        int bx = Mth.floor(centerX), bz = Mth.floor(centerZ);
        if (level.hasChunk(bx >> 4, bz >> 4))
            focusY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
        var focus = new Vec3(centerX, focusY, centerZ);
        var direction = Vec3.directionFromRotation(PITCH, yaw);
        var origin = focus.subtract(direction.scale(height / -direction.y));
        // If the boom would intersect a hill or tree, raise it above that
        // column. The camera does not require a render-distance or player move.
        int ox = Mth.floor(origin.x), oz = Mth.floor(origin.z);
        if (level.hasChunk(ox >> 4, oz >> 4)) {
            double roof = level.getHeight(Heightmap.Types.MOTION_BLOCKING, ox, oz) + 1.5;
            if (origin.y < roof) {
                origin = new Vec3(origin.x, roof, origin.z);
                float pitch = (float)Math.toDegrees(Math.atan2(origin.y-focus.y, Math.hypot(origin.x-focus.x, origin.z-focus.z)));
                return new SchismataRts.CameraPose(origin, yaw, pitch);
            }
        }
        return new SchismataRts.CameraPose(origin, yaw, PITCH);
    }

    /** Project world coordinates into scaled GUI coordinates. */
    Vec3 screenPoint(Vec3 world, int width, int height) {
        var renderer = client.gameRenderer;
        var camera = renderer.mainCamera();
        if (!camera.isInitialized()) return null;
        var f = camera.forwardVector();
        var relative = world.subtract(camera.position());
        if (relative.x * f.x() + relative.y * f.y() + relative.z * f.z() <= 0) return null;
        Vec3 result = renderer.projectPointToScreen(world);
        if (!Double.isFinite(result.x) || !Double.isFinite(result.y)) return null;
        return new Vec3((result.x + 1) * width / 2, (1 - result.y) * height / 2, result.z);
    }

    private record Ray(Vec3 from, Vec3 to) {}

    BlockHitResult point(double x, double y, int width, int height, boolean mine) {
        Ray ray = screenRay(x, y, width, height);
        if (ray == null) return null;
        var hit = clip(ray, mine ? ClipContext.Block.OUTLINE : ClipContext.Block.COLLIDER);
        BlockPos pos = hit.getBlockPos();
        return hit.getType() == HitResult.Type.BLOCK && client.level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                ? hit : null;
    }

    net.minecraft.world.entity.Mob pointedMob(double x, double y, int width, int height) {
        Ray ray = screenRay(x, y, width, height);
        if (ray == null) return null;
        var block = clip(ray, ClipContext.Block.COLLIDER);
        Vec3 stop = block.getType() == HitResult.Type.BLOCK ? block.getLocation() : ray.to;
        var box = new net.minecraft.world.phys.AABB(ray.from, stop).inflate(0.5);
        double closest = ray.from.distanceToSqr(stop);
        net.minecraft.world.entity.Mob candidate = null;
        for (var mob : client.level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box,
                dev.exocutor.tandem.api.SchismRuntime::isAttackableMob)) {
            var contact = mob.getBoundingBox().inflate(0.10).clip(ray.from, stop);
            if (contact.isEmpty()) continue;
            double distance = ray.from.distanceToSqr(contact.get());
            if (distance < closest) {
                closest = distance;
                candidate = mob;
            }
        }
        return candidate;
    }

    private BlockHitResult clip(Ray ray, ClipContext.Block mode) {
        return client.level.clip(new ClipContext(ray.from, ray.to, mode, ClipContext.Fluid.NONE, client.player));
    }

    private Ray screenRay(double x, double y, int width, int height) {
        if (width < 1 || height < 1 || client.level == null || client.player == null) return null;
        var camera = client.gameRenderer.mainCamera();
        if (!camera.isInitialized()) return null;
        // The projection returned by this camera excludes its world translation.
        Matrix4f inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
        Vector4f point = inverse.transform(new Vector4f((float)(2*x/width - 1), (float)(1-2*y/height), .5f, 1));
        if (!Float.isFinite(point.w) || Math.abs(point.w) < 1e-6f) return null;
        Vec3 ray = new Vec3(point.x/point.w, point.y/point.w, point.z/point.w).normalize();
        if (!Double.isFinite(ray.x) || ray.lengthSqr() < .5 || ray.y >= -.015) return null;
        double range = Math.clamp(client.options.getEffectiveRenderDistance() * 16.0, 48, 160);
        Vec3 origin = camera.position();
        return new Ray(origin, origin.add(ray.scale(range)));
    }

    BlockPos movementTarget(BlockHitResult hit) {
        var touched = hit.getBlockPos();
        if (hit.getDirection().getAxis().isHorizontal()) {
            var side = touched.relative(hit.getDirection());
            if (standable(side)) return side;
        }
        return standable(touched.above()) ? touched.above() : null;
    }

    BlockPos memberTarget(BlockPos base, int i) {
        if (i == 0) return base;
        int[][] formation = {{2,0},{-2,0},{0,2},{0,-2},{2,2},{-2,2},{2,-2},{-2,-2}};
        var horizontal = formation[(i-1) % formation.length];
        int ring = 1 + (i-1)/formation.length;
        for (int rise : new int[]{0,1,-1,2,-2}) {
            var p = base.offset(horizontal[0]*ring, rise, horizontal[1]*ring);
            if (standable(p)) return p;
        }
        return base;
    }

    private boolean standable(BlockPos feet) {
        var level = client.level;
        if (level == null || !level.hasChunk(feet.getX() >> 4, feet.getZ() >> 4)) return false;
        var under = feet.below();
        var top = feet.above();
        return !level.getBlockState(under).getCollisionShape(level, under).isEmpty()
                && level.getFluidState(feet).isEmpty() && level.getFluidState(top).isEmpty()
                && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                && level.getBlockState(top).getCollisionShape(level, top).isEmpty();
    }
}
