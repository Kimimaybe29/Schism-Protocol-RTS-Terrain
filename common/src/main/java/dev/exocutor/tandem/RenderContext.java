package dev.exocutor.tandem;

import dev.exocutor.tandem.mixin.GameRenderStateAccess;
import dev.exocutor.tandem.mixin.MinecraftAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;

public final class RenderContext {
    private static final String SODIUM_EXPLICIT_UNLOAD_VERSION = "0.9.4+mc26.3";
    private static volatile boolean explicitSodiumUnload;

    /** Fabric reports its optional renderer version; all other installations keep vanilla teardown. */
    public static void setSodiumLifecycleVersion(String version) {
        explicitSodiumUnload = SODIUM_EXPLICIT_UNLOAD_VERSION.equals(version);
    }
    public final LevelRenderer renderer;
    public final LevelExtractor extractor;
    public final LevelRenderState state;
    private final boolean owned;
    private boolean closed;
    private int width, height;

    private RenderContext(LevelRenderer renderer, LevelExtractor extractor, LevelRenderState state, boolean owned) {
        this.renderer = renderer;
        this.extractor = extractor;
        this.state = state;
        this.owned = owned;
        width = Tandem.client().getWindow().getWidth();
        height = Tandem.client().getWindow().getHeight();
    }

    public static RenderContext current(Minecraft mc) {
        return new RenderContext(mc.levelRenderer, mc.levelExtractor, mc.gameRenderer.gameRenderState().levelRenderState, false);
    }

    public static RenderContext create(Minecraft mc) {
        var gameState = mc.gameRenderer.gameRenderState();
        LevelRenderState previous = gameState.levelRenderState;
        LevelRenderState state = new LevelRenderState();
        ((GameRenderStateAccess) gameState).tandem$level(state);
        try {
            LevelRenderer renderer = new LevelRenderer(mc.getEntityRenderDispatcher(), mc.getBlockEntityRenderDispatcher(), mc.getModelManager(),
                    mc.getTextureManager(), mc.getAtlasManager(), mc.getShaderManager(), mc.gameRenderer, mc.getWindow().getWidth(), mc.getWindow().getHeight());
            return new RenderContext(renderer, new LevelExtractor(mc, state, renderer), state, true);
        } finally {
            ((GameRenderStateAccess) gameState).tandem$level(previous);
        }
    }

    public void bind(Minecraft mc) {
        MinecraftAccess access = (MinecraftAccess) mc;
        access.tandem$renderer(renderer);
        access.tandem$extractor(extractor);
        ((GameRenderStateAccess) mc.gameRenderer.gameRenderState()).tandem$level(state);
    }

    public void close() {
        if (closed) return;
        if (owned) closed = true;
        try {
            if (explicitSodiumUnload) detachSodiumLevel();
        } catch (RuntimeException | LinkageError failure) {
            Tandem.LOG.warn("Could not detach the retiring Sodium render level", failure);
        } finally {
            // The launcher renderer is reusable and ultimately closed by Minecraft.
            if (owned) renderer.close();
        }
    }

    private void detachSodiumLevel() {
        Minecraft mc = Tandem.client();
        if (mc == null || mc.gameRenderer == null) return;
        MinecraftAccess access = (MinecraftAccess) mc;
        var gameState = mc.gameRenderer.gameRenderState();
        var foregroundRenderer = mc.levelRenderer;
        var foregroundExtractor = mc.levelExtractor;
        var foregroundState = gameState.levelRenderState;
        var dispatcher = renderer.entityRenderDispatcher();
        var foregroundCamera = dispatcher.camera;
        var foregroundPick = dispatcher.crosshairPickEntity;

        try {
            // Sodium 0.9.4 resolves Minecraft.levelRenderer during setLevel.
            // Temporarily bind only this retiring graphics scope, not its player/world/UI.
            bind(mc);
            // Voxy's HEAD and Sodium's RETURN hooks detach in the same order as vanilla disconnect.
            extractor.setLevel(null);
        } finally {
            access.tandem$renderer(foregroundRenderer);
            access.tandem$extractor(foregroundExtractor);
            ((GameRenderStateAccess) gameState).tandem$level(foregroundState);
            // Vanilla setLevel(null) resets this shared dispatcher camera.
            dispatcher.prepare(foregroundCamera, foregroundPick);
        }
    }
    public void resize(Minecraft mc) {
        int w = mc.getWindow().getWidth(), h = mc.getWindow().getHeight();
        if (w != width || h != height) {
            renderer.resize(w, h);
            width = w;
            height = h;
        }
    }
}
