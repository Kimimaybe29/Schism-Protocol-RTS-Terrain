package dev.exocutor.tandem;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.resource.CrossFrameResourcePool;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.exocutor.tandem.mixin.SchismPipTargetAccess;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import java.util.Objects;
import java.util.UUID;

/**
 * A second world pass from a connected, non-active session's actual player and level.
 * No separate window, process, GPU readback, cached screenshot or input handoff.
 * Only mutated on the Minecraft render/client thread.
 */
public final class SchismPictureInPicture {
    private static final long MIN_NANOS = 160_000_000L;
    private static final Vector4f CLEAR = new Vector4f(0, 0, 0, 1);

    private static UUID wanted;
    private static UUID imageOwner;
    private static UUID failedOwner;
    private static String imageName = "";
    private static Camera camera;
    private static TextureTarget image;
    private static Lightmap lightmap;
    private static LightmapRenderStateExtractor lightExtractor;
    private static final LightmapRenderState lightState = new LightmapRenderState();
    private static GlobalSettingsUniform globals;
    private static ProjectionMatrixBuffer projection;
    private static FogRenderer fog;
    private static CrossFrameResourcePool pool;
    private static long nextCapture;
    private static long capturedFrames;
    private static boolean drawing;

    private SchismPictureInPicture() {}

    public static void setTarget(UUID id) {
        if (Objects.equals(wanted, id)) return;
        wanted = id;
        imageOwner = null;
        failedOwner = null;
        nextCapture = 0;
        camera = null;
    }

    public static UUID target() {
        return wanted;
    }

    public static long capturedFrames() {
        return capturedFrames;
    }

    public static boolean hasImage(UUID id) {
        return id != null && id.equals(wanted) && id.equals(imageOwner)
                && image != null && image.getColorTextureView() != null && !drawing;
    }

    /** Compose the world texture in a GUI rectangle, letterboxed without stretching the world. */
    public static boolean draw(GuiGraphicsExtractor gui, int x, int y, int width, int height) {
        if (width <= 0 || height <= 0 || !hasImage(wanted)) return false;
        float scale = Math.min((float) width / image.width, (float) height / image.height);
        int fittedW = Math.max(1, Math.min(width, Math.round(image.width * scale)));
        int fittedH = Math.max(1, Math.min(height, Math.round(image.height * scale)));
        int left = x + (width - fittedW) / 2;
        int top = y + (height - fittedH) / 2;
        gui.fill(x, y, x + width, y + height, 0xFF101015);
        // Match vanilla PictureInPictureRenderer: render-target texture uses inverted V.
        gui.blit(image.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
                left, top, left + fittedW, top + fittedH, 0f, 1f, 1f, 0f);
        return true;
    }

    public static void drawPinnedHud(GameRenderer renderer) {
        if (!hasImage(wanted)) return;
        Minecraft mc = Tandem.client();
        if (mc.gui.screen() != null || mc.gui.overlay() != null || mc.gui.hud.isHidden() || mc.level == null) return;
        int gameWidth = mc.getWindow().getGuiScaledWidth();
        int gameHeight = mc.getWindow().getGuiScaledHeight();
        int width = Math.min(170, gameWidth / 3);
        int height = Math.min(gameHeight / 3, Math.round((float) width * image.height / image.width));
        if (width < 64 || height < 36) return;
        int x = gameWidth - width - 6;
        int y = 18;
        var gui = new GuiGraphicsExtractor(mc, renderer.gameRenderState().guiRenderState, 0, 0);
        gui.nextStratum();
        gui.fill(x - 1, y - 12, x + width + 1, y + height + 1, 0xC2192029);
        draw(gui, x, y, width, height);
        gui.text(mc.font, "LIVE  " + imageName, x + 3, y - 10, 0xFFD0F0D8, true);
    }

    public static void capture(GameRenderer renderer, DeltaTracker delta) {
        if (wanted == null || drawing || wanted.equals(failedOwner) || Tandem.inBackground()) return;
        Minecraft mc = Tandem.client();
        if (!mc.isGameLoadFinished() || mc.player == null || mc.level == null || mc.gui.overlay() != null) return;
        Session source = null;
        for (Session candidate : Tandem.sessions()) {
            if (wanted.equals(candidate.id) && candidate != Tandem.active() && candidate.ready()) {
                source = candidate;
                break;
            }
        }
        if (source == null) {
            imageOwner = null;
            return;
        }
        RenderTarget main = renderer.mainRenderTarget();
        if (main.width < 1 || main.height < 1 || main.width != mc.getWindow().getWidth()
                || main.height != mc.getWindow().getHeight()) return; // foreground will resize first.
        long now = System.nanoTime();
        if (now < nextCapture) return;
        nextCapture = now + MIN_NANOS;

        final Session selected = source;
        final var activeLevel = mc.level;
        drawing = true;
        try {
            allocate(renderer, mc, main);
            Tandem.inSession(selected, () -> renderSession(renderer, mc, selected, activeLevel, delta, main));
            if (imageOwner == null) Tandem.LOG.debug("Schismata live preview rendered from {}", selected.user.getName());
            imageOwner = selected.id;
            imageName = selected.user.getName();
            capturedFrames++;
        } catch (RuntimeException failure) {
            imageOwner = null;
            failedOwner = selected.id;
            Tandem.LOG.warn("Schismata live preview unavailable; foreground rendering restored", failure);
        } finally {
            drawing = false;
        }
    }

    private static void allocate(GameRenderer renderer, Minecraft mc, RenderTarget main) {
        // Session renderer and its retained attachments are window-sized. Keep this
        // low-frequency pass size-compatible rather than resizing a teammate's renderer.
        if (image == null)
            image = new TextureTarget("Schismata teammate view", main.width, main.height,
                    GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        else if (image.width != main.width || image.height != main.height)
            image.resize(main.width, main.height);
        if (lightmap == null) {
            lightmap = new Lightmap();
            lightExtractor = new LightmapRenderStateExtractor(renderer, mc);
            globals = new GlobalSettingsUniform();
            projection = new ProjectionMatrixBuffer("Schismata teammate projection");
            fog = new FogRenderer();
            pool = new CrossFrameResourcePool(2);
        }
    }

    private static void renderSession(GameRenderer renderer, Minecraft mc, Session selected,
                                      net.minecraft.client.multiplayer.ClientLevel activeLevel,
                                      DeltaTracker delta, RenderTarget main) {
        if (mc.level != selected.level || mc.player != selected.player
                || mc.levelRenderer != selected.render.renderer || mc.levelExtractor != selected.render.extractor)
            throw new IllegalStateException("preview render session did not bind");
        selected.render.resize(mc);
        var access = (SchismPipRendererAccess) renderer;
        if (camera == null) camera = new Camera();
        var cameraPrevious = access.schism$pipCamera(camera);
        var lightPrevious = access.schism$pipLightmap(lightmap);
        var priorProjection = RenderSystem.getProjectionMatrixBuffer();
        var priorProjectionType = RenderSystem.getProjectionType();
        var priorGlobals = RenderSystem.getGlobalSettingsUniform();
        var gs = renderer.gameRenderState();
        boolean previousWorldRendering = gs.shouldRenderLevel;
        var foregroundTextures = Attachments.of(main);
        try {
            // SkyRenderer and some features retain a reference to the original
            // main target. Keep its identity stable; redirect only textures.
            Attachments.of(image).bind(main);
            renderer.setLevel(selected.level);
            boolean newSubject = camera.entity() != selected.player;
            camera.setEntity(selected.player);
            for (int i = 0; i < (newSubject ? 12 : 1); i++) camera.tick();
            camera.update(delta);

            gs.shouldRenderLevel = true;
            access.schism$pipExtractOptions();
            var state = selected.render.state;
            CameraRenderState cameraState = state.cameraRenderState;
            camera.extractRenderState(cameraState, delta);
            cameraState.fogType = camera.getFluidInCamera();
            cameraState.fogData = fog.setupFog(camera, mc.options.getEffectiveRenderDistance(), delta, 0f, selected.level);
            float partial = delta.getGameTimeDeltaPartialTick(false);
            try (var collection = mc.levelExtractor.collectPerFrameMainThreadGizmos()) {
                mc.levelExtractor.extract(delta, camera, partial);
            }

            RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                    image.getColorTexture(), CLEAR, image.getDepthTexture(), 0.0);
            lightExtractor.tick();
            lightExtractor.extract(lightState, 1.0f);
            lightmap.render(lightState);

            globals.update(main.width, main.height, gs.optionsRenderState.glintStrength, state.gameTime,
                    state.worldPartialTicks, gs.optionsRenderState.menuBackgroundBlurriness, cameraState.pos,
                    gs.optionsRenderState.textureFiltering == net.minecraft.client.TextureFilteringMethod.RGSS);
            RenderSystem.setProjectionMatrix(projection.getBuffer(cameraState.projectionMatrix), ProjectionType.PERSPECTIVE);
            fog.updateBuffer(cameraState.fogData);
            try (var collection = mc.levelRenderer.collectPerFrameRenderThreadGizmos()) {
                mc.levelRenderer.render(pool, false, cameraState, fog.getBuffer(FogRenderer.FogMode.WORLD),
                        cameraState.fogData.color, true, false);
            }
            mc.levelRenderer.endFrame();
            fog.endFrame();
            pool.endFrame();
        } finally {
            foregroundTextures.bind(main);
            gs.shouldRenderLevel = previousWorldRendering;
            access.schism$pipCamera(cameraPrevious);
            access.schism$pipLightmap(lightPrevious);
            renderer.setLevel(activeLevel);
            RenderSystem.setProjectionMatrix(priorProjection, priorProjectionType);
            RenderSystem.setGlobalSettingsUniform(priorGlobals);
        }
    }

    public static void close() {
        setTarget(null);
        if (image != null) image.destroyBuffers();
        if (lightmap != null) lightmap.close();
        if (globals != null) globals.close();
        if (projection != null) projection.close();
        if (fog != null) fog.close();
        if (pool != null) pool.close();
        image = null;
        lightmap = null;
        globals = null;
        projection = null;
        fog = null;
        pool = null;
        lightExtractor = null;
    }

    private record Attachments(GpuTexture color, GpuTextureView colorView, GpuTexture depth, GpuTextureView depthView) {
        static Attachments of(RenderTarget target) {
            return new Attachments(target.getColorTexture(), target.getColorTextureView(),
                    target.getDepthTexture(), target.getDepthTextureView());
        }

        void bind(RenderTarget target) {
            var a = (SchismPipTargetAccess) target;
            a.schism$pipColorTexture(color);
            a.schism$pipColorView(colorView);
            a.schism$pipDepthTexture(depth);
            a.schism$pipDepthView(depthView);
        }
    }
}
