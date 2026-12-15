package dev.exocutor.tandem;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.resource.CrossFrameResourcePool;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.exocutor.tandem.mixin.SchismPipTargetAccess;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

/**
 * An RTS background drawn from one already-loaded allied client level. Only this small
 * render scope borrows the session: controls, GUI, networking and ticking stay with their owners.
 */
public final class SchismBorrowedView {
    private static final Vector4f CLEAR = new Vector4f(0, 0, 0, 1);
    private static final Vector4f NO_COVERAGE = new Vector4f(.027f, .048f, .046f, 1);
    private static final long RETRY_NS = 500_000_000L;

    private static TextureTarget scratch;
    private static Pass pass;
    private static boolean tacticalFrame;
    private static boolean emptyFocus;
    private static Stamp pending;
    private static Frame prepared;
    private static Stamp presented;
    private static Frame displayed;
    private static Session failedSource;
    private static long retryAfter;
    private static Camera overridingCamera;
    private static SchismataRts.CameraPose overridingPose;
    private static ScopedCutaway renderCutaway;
    private static long omittedSectionDraws;

    private SchismBorrowedView() {}

    /** A detached tactical pose is permitted only on the dedicated camera during its pass. */
    public static SchismataRts.CameraPose poseFor(Camera camera) {
        return camera == overridingCamera ? overridingPose : null;
    }

    /** Only the actively borrowed renderer can see this short-lived draw mask. */
    public static SchismataRts.Cutaway cutawayFor(LevelRenderer renderer) {
        return renderCutaway != null && renderCutaway.renderer == renderer ? renderCutaway.mask : null;
    }

    /** Diagnostic only: section candidates actually omitted from terrain draw groups. */
    public static long omittedSectionDraws() {
        return omittedSectionDraws;
    }

    public static void recordSectionOmissions(int count) {
        omittedSectionDraws += count;
    }

    private record ScopedCutaway(LevelRenderer renderer, SchismataRts.Cutaway mask) {}

    /** True only once this source's validated frame was composed under the actual RTS HUD. */
    public static boolean isDisplayed(Session source) {
        return SchismataRts.isActive() && presented != null && presented.matches(source);
    }

    /** Projection during GUI extraction, before this frame's GPU copy; never use it for input. */
    public static Frame projectionFor(Session source) {
        return prepared != null && pending != null && pending.matches(source) ? prepared : null;
    }

    /** Last composited donor snapshot. Capabilities for orders are still checked per actor. */
    public static Frame displayedFrame(Session source) {
        return isDisplayed(source) ? displayed : null;
    }

    public record Frame(Session source, ClientLevel level, Vec3 cameraPosition, Vec3 forward,
                        Matrix4fc viewProjection, double rayRange, int width, int height) {}

    private record Stamp(Session controller, Session source, ClientLevel level, LocalPlayer player) {
        boolean matches(Session expected) {
            return expected == source && Tandem.active() == controller && source.ready()
                    && source.level == level && source.player == player && Tandem.sameWorld(controller, source);
        }
    }

    // Called after vanilla extracted its own world, but before it extracts foreground GUI/markers.
    public static void prepare(GameRenderer renderer, DeltaTracker delta, boolean rendering) {
        pending = null;
        prepared = null;
        tacticalFrame = false;
        emptyFocus = false;
        if (!rendering || Tandem.inBackground()) return;
        var request = SchismataRts.terrainFrame();
        if (request == null) {
            presented = null;
            displayed = null;
            failedSource = null;
            if (scratch != null) scratch.destroyBuffers();
            if (pass != null) pass.close();
            scratch = null;
            pass = null;
            return;
        }
        tacticalFrame = true;
        if (!renderer.gameRenderState().shouldRenderLevel) return;
        var controller = Tandem.active();
        var source = request.source();
        emptyFocus = source == null;
        if (controller == null || source == null || !Tandem.sameWorld(controller, source)) return;

        var stamp = new Stamp(controller, source, source.level, source.player);
        if (source == controller) {
            // Normal renderer stays intact here, including any installed terrain render extensions.
            pending = stamp;
            return;
        }
        if (request.pose() == null) return;
        var mc = Tandem.client();
        var main = renderer.mainRenderTarget();
        if (mc.gui.overlay() != null || main.width < 1 || main.height < 1
                || main.width != mc.getWindow().getWidth() || main.height != mc.getWindow().getHeight()) return;
        if (failedSource == source && System.nanoTime() - retryAfter < 0) return;
        try {
            if (scratch == null) {
                scratch = new TextureTarget("Schismata borrowed tactical terrain", main.width, main.height,
                        GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
            } else if (scratch.width != main.width || scratch.height != main.height) {
                scratch.resize(main.width, main.height);
            }
            if (pass == null) pass = new Pass(renderer, mc);
            var foregroundLevel = mc.level;
            Tandem.inSession(source, () -> prepared = pass.draw(renderer, delta, mc, main,
                    stamp, foregroundLevel, request.pose(), request.cutaway()));
            if (prepared != null && stamp.matches(source)) pending = stamp;
        } catch (RuntimeException failure) {
            prepared = null;
            if (failedSource != source) Tandem.LOG.warn("Schismata tactical source could not be rendered: {}",
                    source.user.getName(), failure);
            failedSource = source;
            retryAfter = System.nanoTime() + RETRY_NS;
        }
    }

    // Last world-only boundary: no foreground GUI pixels have been drawn yet.
    public static void composite(GameRenderer renderer) {
        presented = null;
        displayed = null;
        if (!tacticalFrame || !SchismataRts.isActive()) return;

        var main = renderer.mainRenderTarget();
        if (pending != null && pending.matches(pending.source)) {
            if (pending.source == pending.controller) {
                presented = pending;
                return;
            }
            if (prepared != null && scratch != null && main.width == prepared.width && main.height == prepared.height) {
                try {
                    main.copyColorFrom(scratch);
                    presented = pending;
                    displayed = prepared;
                    failedSource = null;
                    return;
                } catch (RuntimeException failure) {
                    if (failedSource != pending.source)
                        Tandem.LOG.warn("Schismata tactical color composition failed; showing no terrain", failure);
                    failedSource = pending.source;
                    retryAfter = System.nanoTime() + RETRY_NS;
                }
            }
        }
        // Optional LODs can draw the otherwise unknown native backdrop, but this
        // never sets a displayed/loaded source or grants any input authority.
        if (emptyFocus && SchismataRts.allowLodBackdrop()) return;
        // A disconnected/unloaded/failed donor must never leave a stale tile on screen.
        RenderSystem.getDevice().createCommandEncoder().clearColorTexture(main.getColorTexture(), NO_COVERAGE);
    }

    public static void close() {
        tacticalFrame = false;
        emptyFocus = false;
        renderCutaway = null;
        pending = null;
        prepared = null;
        presented = null;
        displayed = null;
        failedSource = null;
        if (scratch != null) scratch.destroyBuffers();
        if (pass != null) pass.close();
        scratch = null;
        pass = null;
    }

    private static final class Pass implements AutoCloseable {
        private final Camera camera = new Camera();
        private final Lightmap lightmap = new Lightmap();
        private final LightmapRenderState lightState = new LightmapRenderState();
        private final LightmapRenderStateExtractor lightExtractor;
        private final GlobalSettingsUniform globals = new GlobalSettingsUniform();
        private final ProjectionMatrixBuffer projection = new ProjectionMatrixBuffer("Schismata tactical projection");
        private final FogRenderer fog = new FogRenderer();
        private final CrossFrameResourcePool pool = new CrossFrameResourcePool(2);

        private Pass(GameRenderer renderer, Minecraft mc) {
            lightExtractor = new LightmapRenderStateExtractor(renderer, mc);
        }

        Frame draw(GameRenderer renderer, DeltaTracker delta, Minecraft mc, RenderTarget main,
                   Stamp stamp, ClientLevel foregroundLevel, SchismataRts.CameraPose pose, SchismataRts.Cutaway cutaway) {
            var source = stamp.source;
            if (mc.level != stamp.level || mc.player != stamp.player
                    || mc.levelRenderer != source.render.renderer || mc.levelExtractor != source.render.extractor)
                throw new IllegalStateException("tactical borrow did not bind the source render context");
            source.render.resize(mc);

            var access = (SchismPipRendererAccess) renderer;
            var originalTextures = Attachments.of(main);
            var oldProjection = RenderSystem.getProjectionMatrixBuffer();
            var oldProjectionType = RenderSystem.getProjectionType();
            var oldGlobals = RenderSystem.getGlobalSettingsUniform();
            var oldCamera = access.schism$pipCamera(camera);
            var oldLightmap = access.schism$pipLightmap(lightmap);
            try {
                // Vanilla and SkyRenderer retain the MainTarget object reference, not just its textures.
                Attachments.of(scratch).bind(main);
                renderer.setLevel(stamp.level);
                if (camera.entity() != stamp.player) {
                    camera.setEntity(stamp.player);
                    for (int i = 0; i < 12; i++) camera.tick();
                } else camera.tick();
                overridingCamera = camera;
                overridingPose = pose;
                camera.update(delta);
                if (!camera.isDetached() || camera.position().distanceToSqr(pose.position()) > 1e-8)
                    throw new IllegalStateException("tactical camera override did not apply");

                var state = source.render.state;
                var cameraState = state.cameraRenderState;
                camera.extractRenderState(cameraState, delta);
                cameraState.isFirstPerson = false;
                cameraState.fogType = camera.getFluidInCamera();
                int renderDistance = mc.options.getEffectiveRenderDistance();
                cameraState.fogData = fog.setupFog(camera, renderDistance, delta, 0f, stamp.level);
                try (var collection = mc.levelExtractor.collectPerFrameMainThreadGizmos()) {
                    mc.levelExtractor.extract(delta, camera, delta.getGameTimeDeltaPartialTick(false));
                }
                RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                        scratch.getColorTexture(), CLEAR, scratch.getDepthTexture(), 0.0);
                lightExtractor.tick();
                lightExtractor.extract(lightState, 1f);
                lightmap.render(lightState);

                var options = renderer.gameRenderState().optionsRenderState;
                globals.update(main.width, main.height, options.glintStrength, state.gameTime, state.worldPartialTicks,
                        options.menuBackgroundBlurriness, cameraState.pos, options.textureFiltering == TextureFilteringMethod.RGSS);
                RenderSystem.setProjectionMatrix(projection.getBuffer(cameraState.projectionMatrix), ProjectionType.PERSPECTIVE);
                fog.updateBuffer(cameraState.fogData);
                var previousCutaway = renderCutaway;
                renderCutaway = cutaway == null ? null : new ScopedCutaway(mc.levelRenderer, cutaway);
                try (var collection = mc.levelRenderer.collectPerFrameRenderThreadGizmos()) {
                    mc.levelRenderer.render(pool, false, cameraState, fog.getBuffer(FogRenderer.FogMode.WORLD),
                            cameraState.fogData.color, true, false);
                } finally {
                    renderCutaway = previousCutaway;
                }
                mc.levelRenderer.endFrame();
                fog.endFrame();
                pool.endFrame();

                var forward = camera.forwardVector();
                return new Frame(source, stamp.level, camera.position(), new Vec3(forward.x(), forward.y(), forward.z()),
                        camera.getViewRotationProjectionMatrix(new Matrix4f()),
                        Math.clamp(renderDistance * 16.0, 48, 160), main.width, main.height);
            } finally {
                overridingCamera = null;
                overridingPose = null;
                originalTextures.bind(main);
                access.schism$pipCamera(oldCamera);
                access.schism$pipLightmap(oldLightmap);
                renderer.setLevel(foregroundLevel);
                RenderSystem.setProjectionMatrix(oldProjection, oldProjectionType);
                RenderSystem.setGlobalSettingsUniform(oldGlobals);
            }
        }

        @Override public void close() {
            pool.close();
            fog.close();
            projection.close();
            globals.close();
            lightmap.close();
        }
    }

    private record Attachments(GpuTexture color, GpuTextureView colorView, GpuTexture depth, GpuTextureView depthView) {
        static Attachments of(RenderTarget target) {
            return new Attachments(target.getColorTexture(), target.getColorTextureView(),
                    target.getDepthTexture(), target.getDepthTextureView());
        }

        void bind(RenderTarget target) {
            var access = (SchismPipTargetAccess) target;
            access.schism$pipColorTexture(color);
            access.schism$pipColorView(colorView);
            access.schism$pipDepthTexture(depth);
            access.schism$pipDepthView(depthView);
        }
    }
}
