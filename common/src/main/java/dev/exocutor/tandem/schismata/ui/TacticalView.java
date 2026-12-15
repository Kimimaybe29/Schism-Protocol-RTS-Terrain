package dev.exocutor.tandem.schismata.ui;

import dev.exocutor.tandem.ChunkResidency;
import dev.exocutor.tandem.SchismBorrowedView;
import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.schismata.TacticalTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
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
    private static final float ISO_PITCH = 35.2643897f;
    private static final float ISO_FOV = 38f;
    private static final double WORLD_COORDINATE_LIMIT = 29_999_984;
    private TacticalTerrain.Source preferred;
    private boolean isometric;
    private Integer cutCeiling;
    private boolean automaticCave;
    private double focusPlayerY;
    private Double lastSurface;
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
        focus(client.player.getX(), client.player.getY(), client.player.getZ());
    }

    void focus(double x, double y, double z) {
        centerX = x;
        centerZ = z;
        lastSurface = y;
        focusPlayerY = y;
        if (automaticCave) cutCeiling = null;
        automaticCave = false;
        preferred = null;
        var terrain = source();
        if (SchismataRts.supportsNativeCutaway() && terrain != null && isBelowRoof(terrain.level(), x, y, z)) {
            automaticCave = true;
            // Keep the actor's entire body in the visible section, including at a section seam.
            cutCeiling = ceilingFor(y + 1.8);
        } else if (cutCeiling != null) {
            cutCeiling = ceilingFor(y);
        }
    }

    void toggleIsometric() { isometric = !isometric; }

    boolean isometric() { return isometric; }

    private static int ceilingFor(double y) {
        return 16 * (Math.floorDiv(Mth.floor(y), 16) + 1);
    }

    private static boolean isBelowRoof(ClientLevel level, double x, double y, double z) {
        var feet = BlockPos.containing(x, y, z);
        if (!ChunkResidency.loaded(level, feet)
                || level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, feet.getX(), feet.getZ()) - y < 6) return false;
        // A low Y under open sky, water or a treetop is not an indoor/underground focus.
        for (int dy = 2; dy <= 64; dy++) {
            var p = feet.above(dy);
            if (level.getBlockState(p).isSolidRender()) return true;
        }
        return false;
    }

    boolean automaticCave() { return automaticCave; }
    int focusDepth() { return Mth.floor(focusPlayerY); }

    void toggleCutaway() {
        automaticCave = false;
        cutCeiling = cutCeiling == null ? ceilingFor(focusPlayerY) : null;
    }

    boolean changeCutaway(int direction) {
        var terrain = source();
        if (terrain == null) return false;
        var level = terrain.level();
        int minimum = ceilingFor(level.getMinY());
        int maximum = ceilingFor(level.getMaxY());
        int base = cutCeiling != null ? cutCeiling : ceilingFor(focusPlayerY);
        cutCeiling = Math.clamp(base + 16 * direction, minimum, maximum);
        return true;
    }

    SchismataRts.Cutaway cutaway() {
        return cutCeiling == null ? null : new SchismataRts.Cutaway(
                Mth.floor(centerX) >> 4, Mth.floor(centerZ) >> 4, cutCeiling);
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
        // No distance clamp relative to a player. Keep coordinates in Minecraft's world domain.
        centerX = Math.clamp(centerX, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT);
        centerZ = Math.clamp(centerZ, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT);
    }


    TacticalTerrain.Source source() {
        var anchor = Tandem.active();
        preferred = TacticalTerrain.resolve(anchor, preferred, Mth.floor(centerX), Mth.floor(centerZ));
        return preferred;
    }

    ClientLevel displayLevel() {
        var s = source();
        return s != null && SchismBorrowedView.isDisplayed(s.session()) ? s.level() : null;
    }

    SchismataRts.CameraPose pose(TacticalTerrain.Source source) {
        var level = source == null ? null : source.level();
        int bx = Mth.floor(centerX), bz = Mth.floor(centerZ);
        if (level != null && ChunkResidency.loaded(level, bx >> 4, bz >> 4))
            lastSurface = (double) level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
        double focusY = lastSurface != null ? lastSurface : client.player.getY();
        if (automaticCave) focusY = Math.min(focusPlayerY + .85, cutCeiling - 1d);
        else if (cutCeiling != null) focusY = Math.min(focusY, cutCeiling - 6d);
        var focus = new Vec3(centerX, focusY, centerZ);
        float tilt = isometric ? ISO_PITCH : PITCH;
        float fov = isometric ? ISO_FOV : 0f;
        double boomHeight = isometric ? height * 1.65 : height;
        // Keep an underground locate shot inside its local cut footprint, even after a wide surface zoom.
        if (automaticCave) boomHeight = Math.min(20d, boomHeight);
        var direction = Vec3.directionFromRotation(tilt, yaw);
        var origin = focus.subtract(direction.scale(boomHeight / -direction.y));
        // If the boom would intersect a hill or tree, raise it above that
        // column. The camera does not require a render-distance or player move.
        int ox = Mth.floor(origin.x), oz = Mth.floor(origin.z);
        if (!automaticCave && level != null && ChunkResidency.loaded(level, ox >> 4, oz >> 4)) {
            double roof = level.getHeight(Heightmap.Types.MOTION_BLOCKING, ox, oz) + 1.5;
            if (origin.y < roof) {
                origin = new Vec3(origin.x, roof, origin.z);
                float pitch = (float)Math.toDegrees(Math.atan2(origin.y-focus.y, Math.hypot(origin.x-focus.x, origin.z-focus.z)));
                return new SchismataRts.CameraPose(origin, yaw, pitch, fov);
            }
        }
        return new SchismataRts.CameraPose(origin, yaw, tilt, fov);
    }

    /** Project world coordinates into scaled GUI coordinates. */
    Vec3 screenPoint(Vec3 world, int width, int height) {

        var s = source();
        if (s == null || !ChunkResidency.loaded(s.level(), BlockPos.containing(world))) return null;
        if (s.session() != Tandem.active()) {
            var view = SchismBorrowedView.projectionFor(s.session());
            if (view == null || view.level() != s.level()) return null;
            var relative = world.subtract(view.cameraPosition());
            if (relative.dot(view.forward()) <= 0) return null;
            var ndc = view.viewProjection().transformProject(new org.joml.Vector3f(
                    (float) relative.x, (float) relative.y, (float) relative.z));
            if (!Float.isFinite(ndc.x) || !Float.isFinite(ndc.y)) return null;
            return new Vec3((ndc.x + 1) * width / 2, (1 - ndc.y) * height / 2, ndc.z);
        }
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

    private record Ray(TacticalTerrain.Source source, Vec3 from, Vec3 to) {}

    BlockHitResult point(double x, double y, int width, int height, boolean mine) {
        Ray ray = visibleRay(screenRay(x, y, width, height));
        if (ray == null) return null;
        var hit = clip(ray, mine ? ClipContext.Block.OUTLINE : ClipContext.Block.COLLIDER);
        BlockPos pos = hit.getBlockPos();
        return hit.getType() == HitResult.Type.BLOCK && ChunkResidency.loaded(ray.source.level(), pos)
                && TacticalTerrain.hasRayCoverage(ray.source, ray.from, hit.getLocation()) ? hit : null;
    }

    net.minecraft.world.entity.Mob pointedMob(double x, double y, int width, int height) {
        Ray ray = visibleRay(screenRay(x, y, width, height));
        if (ray == null) return null;
        var block = clip(ray, ClipContext.Block.COLLIDER);
        Vec3 stop = block.getType() == HitResult.Type.BLOCK ? block.getLocation() : ray.to;
        var box = new net.minecraft.world.phys.AABB(ray.from, stop).inflate(0.5);
        double closest = ray.from.distanceToSqr(stop);
        net.minecraft.world.entity.Mob candidate = null;
        for (var mob : ray.source.level().getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box,
                dev.exocutor.tandem.api.SchismRuntime::isAttackableMob)) {
            var contact = mob.getBoundingBox().inflate(0.10).clip(ray.from, stop);
            if (contact.isEmpty()) continue;
            double distance = ray.from.distanceToSqr(contact.get());
            if (distance < closest && TacticalTerrain.hasRayCoverage(ray.source, ray.from, contact.get())) {
                closest = distance;
                candidate = mob;
            }
        }
        return candidate;
    }

    /**
     * Pick in the visible layer without changing collision. Only skip the locally cut ceiling
     * when the exact original first hit and the slice entry are in the same cut footprint.
     */
    private Ray visibleRay(Ray ray) {
        if (ray == null || cutCeiling == null) return ray;
        var cut = cutaway();
        var first = clip(ray, ClipContext.Block.COLLIDER);
        if (first.getType() != HitResult.Type.BLOCK || !cut.hidesBlock(first.getBlockPos())) return ray;
        if (ray.from.y <= cut.ceilingY() || ray.to.y >= cut.ceilingY()
                || !TacticalTerrain.hasRayCoverage(ray.source, ray.from, first.getLocation())) return null;
        double t = (cut.ceilingY() - 0.01 - ray.from.y) / (ray.to.y - ray.from.y);
        Vec3 entry = ray.from.lerp(ray.to,t);
        if (!cut.containsColumn(BlockPos.containing(entry))) return null;
        return new Ray(ray.source,entry,ray.to);
    }

    private BlockHitResult clip(Ray ray, ClipContext.Block mode) {
        return ray.source.level().clip(new ClipContext(ray.from, ray.to, mode, ClipContext.Fluid.NONE, ray.source.session().player));
    }

    private Ray screenRay(double x, double y, int width, int height) {
        if (width < 1 || height < 1 || client.level == null || client.player == null) return null;

        var source = source();
        if (source == null || !SchismBorrowedView.isDisplayed(source.session())) return null;
        Vec3 origin;
        double range;
        Matrix4f inverse;
        if (source.session() != Tandem.active()) {
            var view = SchismBorrowedView.displayedFrame(source.session());
            if (view == null || view.level() != source.level()
                    || client.getWindow().getWidth() != view.width() || client.getWindow().getHeight() != view.height()) return null;
            origin = view.cameraPosition();
            range = view.rayRange();
            inverse = new Matrix4f(view.viewProjection()).invert();
        } else {
            var camera = client.gameRenderer.mainCamera();
            if (!camera.isInitialized()) return null;
            origin = camera.position();
            range = Math.clamp(client.options.getEffectiveRenderDistance() * 16.0, 48, 160);
            inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
        }
        Vector4f point = inverse.transform(new Vector4f((float)(2*x/width - 1), (float)(1-2*y/height), .5f, 1));
        if (!Float.isFinite(point.w) || Math.abs(point.w) < 1e-6f) return null;
        Vec3 ray = new Vec3(point.x/point.w, point.y/point.w, point.z/point.w).normalize();
        if (!Double.isFinite(ray.x) || ray.lengthSqr() < .5 || ray.y >= -.015) return null;
        return new Ray(source, origin, origin.add(ray.scale(range)));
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
        var level = displayLevel();
        if (level == null || !ChunkResidency.loaded(level, feet)) return false;
        var under = feet.below();
        var top = feet.above();
        return !level.getBlockState(under).getCollisionShape(level, under).isEmpty()
                && level.getFluidState(feet).isEmpty() && level.getFluidState(top).isEmpty()
                && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                && level.getBlockState(top).getCollisionShape(level, top).isEmpty();
    }
}
