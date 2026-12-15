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
import dev.exocutor.tandem.schismata.SchismataOrders;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Bounded round-robin world passes from the visible roster of connected sessions.
 * No separate window, process, GPU readback, cached screenshot or input handoff.
 * Only mutated on the Minecraft render/client thread.
 */
public final class SchismPictureInPicture {
    // One extra world pass at most per frame, at most ~8.3 per second across the whole roster.
    private static final long CAPTURE_INTERVAL_NS = 120_000_000L;
    private static final long RETRY_INTERVAL_NS = 2_000_000_000L;
    private static final int THUMBNAIL_LONG_EDGE = 384;
    private static final int MAX_TILE_WIDTH = 174;
    private static final int CAVE_SECTION_RADIUS = 2;
    private static final Vector4f CLEAR = new Vector4f(0, 0, 0, 1);
    private static final Map<UUID, Frame> FRAMES = new HashMap<>();

    private static UUID wanted;
    private static TextureTarget scratch;
    private static Lightmap lightmap;
    private static LightmapRenderStateExtractor lightExtractor;
    private static final LightmapRenderState lightState = new LightmapRenderState();
    private static GlobalSettingsUniform globals;
    private static ProjectionMatrixBuffer projection;
    private static FogRenderer fog;
    private static CrossFrameResourcePool pool;
    private static long nextCapture;
    private static int nextSource;
    private static long capturedFrames;
    private static boolean drawing;
    private static CaveCapture caveExtraction;

    private SchismPictureInPicture() {}

    /** Compatibility: changing emphasis never hides or pauses the other feeds. */
    public static void setTarget(UUID id) {
        wanted = id;
    }

    public static UUID target() {
        return wanted;
    }

    public static long capturedFrames() {
        return capturedFrames;
    }

    /** True while a suspended foreground renderer is drawing a teammate or current-player feed. */
    public static boolean isCapturing() {
        return drawing;
    }

    public static long capturedFrames(UUID id) {
        return capturedFrames(id, false);
    }

    public static long capturedFrames(UUID id, boolean tactical) {
        Frame frame = FRAMES.get(id);
        return frame != null && current(frame, tactical) ? frame.completed : 0;
    }

    public static boolean hasImage(UUID id) {
        return hasImage(id, false);
    }

    public static boolean hasImage(UUID id, boolean tactical) {
        Frame frame = FRAMES.get(id);
        return frame != null && !drawing && current(frame, tactical) && frame.valid;
    }

    /** Metadata from the last actual rendered capture, not from the controlled player's camera. */
    public static FrameSample frameSample(UUID id) {
        return frameSample(id, false);
    }

    public static FrameSample frameSample(UUID id, boolean tactical) {
        Frame frame = FRAMES.get(id);
        return frame != null && !drawing && frame.valid && current(frame, tactical) ? frame.sample : null;
    }

    public record FrameSample(long sequence, Vec3 cameraPosition, boolean underCeiling, boolean spectator,
                              boolean eyeInSolid, int addedNearbySections, int compiledNearbySections,
                              BlockPos centerHit, boolean centerMeshReady) {}

    private record CaveCapture(LevelExtractor extractor, LevelRenderer renderer, ClientLevel level,
                               Camera camera, BlockPos eye) {}

    /** Supply the exact eye-frustum candidates when vanilla queues dirty meshes, not only when it draws. */
    public static ObjectArrayList<RenderSection> caveSectionsToCompile(
            LevelExtractor extractor, LevelRenderer renderer, ObjectArrayList<RenderSection> original) {
        var cave = caveExtraction;
        if (!drawing || cave == null || cave.extractor != extractor || cave.renderer != renderer) return original;
        var area = renderer.viewArea();
        if (area == null) return original;
        area.repositionCamera(net.minecraft.core.SectionPos.of(cave.camera.position()));
        var sections = new ObjectArrayList<>(original);
        var included = Collections.newSetFromMap(new IdentityHashMap<RenderSection, Boolean>());
        included.addAll(original);
        for (var section : NearbyVisibility.candidates(renderer, cave.level, cave.camera, cave.eye)) {
            if (included.add(section)) sections.add(section);
        }
        return sections;
    }

    private static boolean current(Frame frame, boolean tactical) {
        return (tactical || frame.session != Tandem.active()) && frame.session.ready()
                && frame.player == frame.session.player && frame.level == frame.session.level;
    }

    /** HUD scope: connected background sessions, in display order. */
    public static List<Preview> visiblePreviews() {
        return visiblePreviews(false);
    }

    /** Tactical scope also lists the current player: its feed remains first-person. */
    public static List<Preview> visiblePreviews(boolean tactical) {
        var sessions = Tandem.sessions();
        var active = Tandem.active();
        if (active == null) return List.of();
        var result = new ArrayList<Preview>(sessions.size());
        for (Session session : sessions) {
            if ((!tactical && session == active) || !session.ready()) continue;
            var preview = new Preview(session.id, session.user.getName());
            if (session.id.equals(wanted)) result.addFirst(preview);
            else result.add(preview);
        }
        return List.copyOf(result);
    }

    public record Preview(UUID id, String name) {}

    public record Tile(Preview preview, int x, int y, int width, int height, int labelHeight, int detailsHeight) {
        public boolean contains(double px, double py) {
            return px >= x && px < x + width && py >= y && py < y + height + detailsHeight;
        }
    }

    /** Top-right packed grid. Use more columns or smaller tiles rather than dropping players. */
    public static List<Tile> tiles(boolean tactical, int right, int top, int availableWidth, int availableHeight) {
        List<Preview> visible = visiblePreviews(tactical);
        if (visible.isEmpty() || availableWidth < 1 || availableHeight < 1) return List.of();
        int count = visible.size();
        Grid grid = bestGrid(count, availableWidth, availableHeight, 3, 11, 20);
        if (tactical) {
            Grid roomy = bestGrid(count, availableWidth, availableHeight, 3, 11, 29);
            if (roomy != null && roomy.width >= 110 && (grid == null || roomy.width + 16 >= grid.width)) grid = roomy;
        }
        // At high GUI scaling use shorter labels and smaller task text before giving up panel space.
        if (grid == null || grid.width < 42) {
            Grid compact = bestGrid(count, availableWidth, availableHeight, 2, 11, 16);
            if (compact != null && (grid == null || compact.width > grid.width)) grid = compact;
        }
        if (grid == null || grid.width < 20) {
            Grid compact = bestGrid(count, availableWidth, availableHeight, 1, 0, 12);
            if (compact != null && (grid == null || compact.width > grid.width)) grid = compact;
        }
        if (grid == null) grid = bestGrid(count, availableWidth, availableHeight, 0, 0, 0);
        if (grid == null) return List.of(); // the viewport is physically too small for count pixels.
        var result = new ArrayList<Tile>(count);
        for (int i = 0; i < count; i++) {
            int col = i % grid.columns, row = i / grid.columns;
            result.add(new Tile(visible.get(i), right - grid.width - col * (grid.width + grid.gap),
                    top + row * (grid.height + grid.detailsHeight + grid.gap),
                    grid.width, grid.height, grid.labelHeight, grid.detailsHeight));
        }
        return List.copyOf(result);
    }

    private static Grid bestGrid(int count, int maxWidth, int maxHeight, int gap, int labelHeight, int detailsHeight) {
        Grid best = null;
        for (int columns = 1; columns <= count; columns++) {
            int rows = 1 + (count - 1) / columns;
            int imageRoom = (maxHeight - (rows - 1) * gap) / rows - labelHeight - detailsHeight;
            if (imageRoom < 1) continue;
            int width = Math.min(MAX_TILE_WIDTH, Math.min((maxWidth - (columns - 1) * gap) / columns,
                    (imageRoom * 16 + 15) / 9));
            if (width < 1) continue;
            int height = labelHeight + Math.max(1, width * 9 / 16);
            // Prefer the larger picture, and a single right-hand column on equal fits.
            if (best == null || width > best.width)
                best = new Grid(columns, width, height, gap, labelHeight, detailsHeight);
        }
        return best;
    }

    private record Grid(int columns, int width, int height, int gap, int labelHeight, int detailsHeight) {}

    /** Compatibility: draw the emphasized feed, if it is currently a background session. */
    public static boolean draw(GuiGraphicsExtractor gui, int x, int y, int width, int height) {
        return draw(wanted, gui, x, y, width, height);
    }

    /** Compose an actual world texture, letterboxed without stretching it. */
    public static boolean draw(UUID id, GuiGraphicsExtractor gui, int x, int y, int width, int height) {
        return draw(id, false, gui, x, y, width, height);
    }

    private static boolean draw(UUID id, boolean tactical, GuiGraphicsExtractor gui,
                                int x, int y, int width, int height) {
        if (width <= 0 || height <= 0 || !hasImage(id, tactical)) return false;
        TextureTarget image = FRAMES.get(id).thumbnail;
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

    public static void drawTile(GuiGraphicsExtractor gui, Font font, Tile tile, boolean tactical) {
        int x = tile.x, y = tile.y, width = tile.width, height = tile.height;
        int labelHeight = tile.labelHeight;
        UUID id = tile.preview.id;
        gui.fill(x, y, x + width, y + height, 0xEC141E1B);
        boolean live = draw(id, tactical, gui, x, y + labelHeight, width, height - labelHeight);
        gui.outline(x, y, width, height, id.equals(wanted) ? 0xFFE5C47C : 0xFF40504B);
        if (height >= 10 && width >= 12) {
            int labelY = labelHeight > 0 ? y : y + height - 10;
            if (labelHeight == 0) gui.fill(x + 1, labelY, x + width - 1, y + height - 1, 0xC2141E1B);
            gui.text(font, compactName(font, tile.preview.name, width - 6), x + 3, labelY + 1,
                    id.equals(wanted) ? 0xFFE5C47C : 0xFFE6F2EF, true);
        }
        if (!live && height - labelHeight >= 14) {
            String wait = Component.translatable("schismata.preview.wait").getString();
            if (font.width(wait) <= width - 4)
                gui.centeredText(font, wait, x + width / 2,
                        y + labelHeight + (height - labelHeight - 8) / 2, 0xFF96A69F);
        }
    }

    /** Current order and latest encountered event, below the image in either view. */
    public static void drawTaskList(GuiGraphicsExtractor gui, Font font, Tile tile, int mouseX, int mouseY) {
        if (tile.detailsHeight == 0) return;
        int x = tile.x, y = tile.y + tile.height, width = tile.width;
        var id = tile.preview.id;
        boolean constructing = dev.exocutor.tandem.schismata.SchismataBuilding.hasOrders(id);
        String task = constructing ? dev.exocutor.tandem.schismata.SchismataBuilding.status(id) : SchismataOrders.status(id);
        var queue = constructing ? dev.exocutor.tandem.schismata.SchismataBuilding.queue(id) : SchismataOrders.queue(id);
        var events = constructing ? dev.exocutor.tandem.schismata.SchismataBuilding.events(id) : SchismataOrders.events(id);
        if (events.isEmpty()) events = dev.exocutor.tandem.schismata.SchismataBuilding.events(id);
        int queued = queue.size();
        if (task == null || task.isBlank() || task.equals("Idle"))
            task = Component.translatable("schismata.unit.idle").getString();
        String suffix = " (+" + queued + ")";
        if (queued > 0 && task.endsWith(suffix)) task = task.substring(0, task.length() - suffix.length());
        String latest = events.isEmpty() ? Component.translatable("schismata.preview.none").getString() : events.getFirst();
        Component taskText = Component.translatable("schismata.preview.task", task);
        Component eventText = Component.translatable("schismata.preview.event", latest);

        gui.fill(x, y, x + width, y + tile.detailsHeight, 0xED14211D);
        gui.fill(x, y + tile.detailsHeight - 1, x + width, y + tile.detailsHeight, 0xFF40504B);
        boolean roomy = tile.detailsHeight >= 29;
        int row = (tile.detailsHeight - 2) / (roomy ? 3 : 2);
        int badgeWidth = 0;
        if (!roomy && queued > 0) {
            String badge = "+" + queued;
            int fit = font.width(badge) + 4;
            if (fit <= width / 3) {
                badgeWidth = fit;
                taskText(gui, font, badge, badge, x + width - fit, y + 1, fit, row, 0xFFE5C47C);
            }
        }
        taskText(gui, font, taskText.getString(), task, x, y + 1, width - badgeWidth, row, 0xFFE3F2E8);
        if (roomy) {
            String next = queued == 0 ? "0" : queued + ": " + queue.getFirst();
            taskText(gui, font, Component.translatable("schismata.preview.queued", next).getString(),
                    next, x, y + 1 + row, width, row, 0xFFE5C47C);
        }
        taskText(gui, font, eventText.getString(), latest, x, y + 1 + (roomy ? 2 : 1) * row,
                width, row, 0xFFAFC3B6);

        if (mouseY >= y && tile.contains(mouseX, mouseY)) {
            var tooltip = new ArrayList<Component>();
            tooltip.add(Component.literal(tile.preview.name));
            tooltip.add(taskText);
            if (queued > 0) {
                tooltip.add(Component.translatable("schismata.preview.queued", queued));
                for (int i = 0; i < Math.min(queued, 3); i++) tooltip.add(Component.literal("  " + queue.get(i)));
            }
            tooltip.add(eventText);
            for (int i = 1; i < Math.min(events.size(), 3); i++) tooltip.add(Component.literal("  " + events.get(i)));
            gui.setComponentTooltipForNextFrame(font, tooltip, mouseX, mouseY);
        }
    }

    private static void taskText(GuiGraphicsExtractor gui, Font font, String labeled, String shortText,
                                 int x, int y, int width, int rowHeight, int color) {
        if (width < 6 || rowHeight < 4) return;
        float scale = Math.min(1f, (float) rowHeight / font.lineHeight);
        int available = (int) ((width - 5) / scale);
        String shown = font.plainSubstrByWidth(font.width(labeled) <= available ? labeled : shortText, available);
        var pose = gui.pose();
        pose.pushMatrix();
        try {
            pose.translate(x + 3, y);
            pose.scale(scale, scale);
            gui.text(font, shown, 0, 0, color, false);
        } finally {
            pose.popMatrix();
        }
    }

    private static String compactName(Font font, String name, int width) {
        if (font.width(name) <= width) return name;
        String dots = "...";
        int budget = width - font.width(dots);
        // Keep distinguishing suffixes such as SchismA1 vs SchismA2 even on small tiles.
        if (budget < 8) return font.plainSubstrByWidth(name, width, true);
        int prefix = budget * 2 / 5;
        return font.plainSubstrByWidth(name, prefix) + dots + font.plainSubstrByWidth(name, budget - prefix, true);
    }

    // Called after Minecraft extracts its ordinary HUD, not over menus or other HUD overlays.
    public static void drawPinnedHud(GameRenderer renderer) {
        Minecraft mc = Tandem.client();
        if (mc.gui.screen() != null || mc.gui.overlay() != null || mc.gui.hud.isHidden() || mc.level == null) return;
        int gameWidth = mc.getWindow().getGuiScaledWidth(), gameHeight = mc.getWindow().getGuiScaledHeight();
        int top = 6;
        var tiles = tiles(false, gameWidth - 6, top, gameWidth * 2 / 5, gameHeight - Math.max(38, gameHeight / 6) - top);
        if (tiles.isEmpty()) return;
        var gui = new GuiGraphicsExtractor(mc, renderer.gameRenderState().guiRenderState, 0, 0);
        gui.nextStratum();
        for (var tile : tiles) {
            drawTile(gui, mc.font, tile, false);
            drawTaskList(gui, mc.font, tile, -1, -1);
        }
    }

    public static void capture(GameRenderer renderer, DeltaTracker delta) {
        if (drawing || Tandem.inBackground()) return;
        Minecraft mc = Tandem.client();
        var active = Tandem.active();
        var sources = new ArrayList<Session>();
        boolean tactical = SchismataRts.isActive();
        if (active != null && mc.isGameLoadFinished() && mc.player != null && mc.level != null) {
            for (Session candidate : Tandem.sessions()) {
                if ((tactical || candidate != active) && candidate.ready()) sources.add(candidate);
            }
        }
        FRAMES.values().removeIf(frame -> {
            if (current(frame, tactical) && sources.contains(frame.session)) return false;
            frame.close();
            return true;
        });
        if (sources.isEmpty()) {
            nextSource = 0;
            nextCapture = 0;
            if (scratch != null) scratch.destroyBuffers();
            scratch = null;
            return;
        }
        if (mc.gui.overlay() != null || (!tactical && (mc.gui.screen() != null || mc.gui.hud.isHidden()))) return;
        RenderTarget main = renderer.mainRenderTarget();
        if (main.width < 1 || main.height < 1 || main.width != mc.getWindow().getWidth()
                || main.height != mc.getWindow().getHeight()) return; // foreground will resize first.
        long now = System.nanoTime();
        if (nextCapture != 0 && now - nextCapture < 0) return;
        for (int i = 0; i < sources.size(); i++) {
            int index = (nextSource + i) % sources.size();
            Session selected = sources.get(index);
            Frame frame = FRAMES.computeIfAbsent(selected.id, ignored -> new Frame(selected));
            if (frame.retryAt != 0 && now - frame.retryAt < 0) continue;
            nextSource = (index + 1) % sources.size();
            nextCapture = now + CAPTURE_INTERVAL_NS;
            captureFrame(renderer, delta, mc, main, selected, frame);
            return;
        }
    }

    private static void captureFrame(GameRenderer renderer, DeltaTracker delta, Minecraft mc,
                                     RenderTarget main, Session selected, Frame frame) {
        final var activeLevel = mc.level;
        drawing = true;
        try {
            allocate(renderer, mc, main);
            frame.sizeFor(main);
            frame.sample = null;
            Tandem.inSession(selected, () -> renderSession(renderer, mc, selected, activeLevel, delta, main, frame));
            frame.valid = frame.sample != null;
            if (!frame.valid) return;
            if (frame.completed == 0) Tandem.LOG.debug("Schismata live preview rendered from {}", selected.user.getName());
            frame.retryAt = 0;
            frame.completed++;
            capturedFrames++;
        } catch (RuntimeException failure) {
            frame.valid = false;
            if (frame.retryAt == 0) Tandem.LOG.warn("Schismata live preview unavailable for {}; foreground rendering restored",
                    selected.user.getName(), failure);
            frame.retryAt = System.nanoTime() + RETRY_INTERVAL_NS;
        } finally {
            drawing = false;
        }
    }

    private static void allocate(GameRenderer renderer, Minecraft mc, RenderTarget main) {
        // RenderContext includes window-size attachments. Share one compatible world render
        // target across sessions; retain only small color textures, not full-depth targets.
        if (scratch == null)
            scratch = new TextureTarget("Schismata preview scratch", main.width, main.height,
                    GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        else if (scratch.width != main.width || scratch.height != main.height)
            scratch.resize(main.width, main.height);
        if (lightmap == null) {
            lightmap = new Lightmap();
            lightExtractor = new LightmapRenderStateExtractor(renderer, mc);
            globals = new GlobalSettingsUniform();
            projection = new ProjectionMatrixBuffer("Schismata teammate projection");
            fog = new FogRenderer();
            pool = new CrossFrameResourcePool(2);
        }
    }

    private static final class Frame {
        final Session session;
        final ClientLevel level;
        final LocalPlayer player;
        final Camera camera = new Camera();
        TextureTarget thumbnail;
        boolean valid;
        long retryAt;
        long completed;
        long lastCameraTick;
        BlockPos caveTarget;
        BlockState caveTargetState;
        long caveTargetDirtyAt;
        FrameSample sample;

        Frame(Session session) {
            this.session = session;
            level = session.level;
            player = session.player;
        }

        void sizeFor(RenderTarget main) {
            float scale = Math.min(1f, (float) THUMBNAIL_LONG_EDGE / Math.max(main.width, main.height));
            int width = Math.max(1, Math.round(main.width * scale)), height = Math.max(1, Math.round(main.height * scale));
            if (thumbnail == null) {
                thumbnail = new TextureTarget("Schismata preview " + session.user.getName(),
                        width, height, GpuFormat.RGBA8_UNORM, null);
            } else if (thumbnail.width != width || thumbnail.height != height) {
                valid = false;
                thumbnail.resize(width, height);
            }
        }

        void close() {
            if (thumbnail != null) thumbnail.destroyBuffers();
        }
    }

    private static void renderSession(GameRenderer renderer, Minecraft mc, Session selected,
                                      ClientLevel activeLevel,
                                      DeltaTracker delta, RenderTarget main, Frame frame) {
        if (mc.level != selected.level || mc.player != selected.player
                || mc.levelRenderer != selected.render.renderer || mc.levelExtractor != selected.render.extractor)
            throw new IllegalStateException("preview render session did not bind");
        selected.render.resize(mc);
        var access = (SchismPipRendererAccess) renderer;
        Camera camera = frame.camera;
        var cameraPrevious = access.schism$pipCamera(camera);
        var lightPrevious = access.schism$pipLightmap(lightmap);
        var fogPrevious = access.schism$pipFog(fog);
        var priorProjection = RenderSystem.getProjectionMatrixBuffer();
        var priorProjectionType = RenderSystem.getProjectionType();
        var priorGlobals = RenderSystem.getGlobalSettingsUniform();
        var gs = renderer.gameRenderState();
        boolean previousWorldRendering = gs.shouldRenderLevel;
        var foregroundTextures = Attachments.of(main);
        var cameraType = mc.options.getCameraType();
        var state = selected.render.state;
        var previousCameraState = state.cameraRenderState;
        try {
            // Do not inherit F5 or the tactical camera's pose into a first-person feed.
            mc.options.setCameraType(CameraType.FIRST_PERSON);
            // SkyRenderer and some features retain a reference to the original
            // main target. Keep its identity stable; redirect only textures.
            Attachments.of(scratch).bind(main);
            renderer.setLevel(selected.level);
            boolean newSubject = camera.entity() != selected.player;
            camera.setEntity(selected.player);
            long tick = selected.logicalTicks();
            int cameraTicks = newSubject ? 12 : (int) Math.clamp(tick - frame.lastCameraTick, 0, 12);
            for (int i = 0; i < cameraTicks; i++) camera.tick();
            frame.lastCameraTick = tick;
            camera.update(delta);
            BlockPos eye = camera.blockPosition();
            if (!ChunkResidency.loaded(frame.level, eye)) return;
            boolean underCeiling = eye.getY() < frame.level.getHeight(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, eye.getX(), eye.getZ());
            boolean eyeInSolid = frame.level.getBlockState(eye).isSolidRender();
            BlockPos centerHit = underCeiling ? centerTerrainHit(frame.level, selected.player, camera) : null;
            boolean expectVisibleMesh = centerHit != null && !eyeInSolid && mc.levelRenderer.viewArea() != null;
            var centerState = expectVisibleMesh ? frame.level.getBlockState(centerHit) : null;
            if (expectVisibleMesh) {
                if (frame.caveTarget == null || !net.minecraft.core.SectionPos.of(centerHit).equals(
                        net.minecraft.core.SectionPos.of(frame.caveTarget))
                        || centerHit.equals(frame.caveTarget) && frame.caveTargetState != centerState) {
                    frame.caveTargetDirtyAt = Util.getNanos();
                    mc.levelExtractor.setSectionDirty(centerHit.getX() >> 4, centerHit.getY() >> 4, centerHit.getZ() >> 4);
                }
                frame.caveTarget = centerHit;
                frame.caveTargetState = centerState;
            } else {
                frame.caveTarget = null;
                frame.caveTargetState = null;
            }

            gs.shouldRenderLevel = true;
            access.schism$pipExtractOptions();
            // The asynchronous vanilla section graph retains the camera-state reference.
            // Do not let a subsequent overhead/foreground extract replace this eye's matrices.
            CameraRenderState cameraState = new CameraRenderState();
            state.cameraRenderState = cameraState;
            camera.extractRenderState(cameraState, delta);
            if (!cameraState.isFirstPerson || camera.isDetached() || camera.entity() != selected.player)
                throw new IllegalStateException("preview camera is not attached first-person for its session");
            cameraState.fogType = camera.getFluidInCamera();
            cameraState.fogData = fog.setupFog(camera, mc.options.getEffectiveRenderDistance(), delta, 0f, selected.level);
            float partial = delta.getGameTimeDeltaPartialTick(false);
            var previousCave = caveExtraction;
            caveExtraction = underCeiling ? new CaveCapture(mc.levelExtractor, mc.levelRenderer, frame.level, camera, eye) : null;
            try (var collection = mc.levelExtractor.collectPerFrameMainThreadGizmos()) {
                mc.levelExtractor.extract(delta, camera, partial);
            } finally {
                caveExtraction = previousCave;
            }

            RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                    scratch.getColorTexture(), CLEAR, scratch.getDepthTexture(), 0.0);
            lightExtractor.tick();
            lightExtractor.extract(lightState, 1.0f);
            lightmap.render(lightState);

            globals.update(main.width, main.height, gs.optionsRenderState.glintStrength, state.gameTime,
                    state.worldPartialTicks, gs.optionsRenderState.menuBackgroundBlurriness, cameraState.pos,
                    gs.optionsRenderState.textureFiltering == net.minecraft.client.TextureFilteringMethod.RGSS);
            RenderSystem.setProjectionMatrix(projection.getBuffer(cameraState.projectionMatrix), ProjectionType.PERSPECTIVE);
            fog.updateBuffer(cameraState.fogData);
            int nearbyAdded, nearbyCompiled;
            // Rendering runs pending compiles after building draw groups. Read mesh readiness
            // first so uploading midway through this pass can't publish the older sky-only image.
            boolean centerReady = !expectVisibleMesh || caveTargetReady(mc.levelRenderer, centerHit,
                    frame.caveTargetDirtyAt, Util.toMillis(gs.optionsRenderState.chunkSectionFadeInTime));
            try (var nearby = underCeiling
                        ? NearbyVisibility.include(mc.levelRenderer, frame.level, camera, eye)
                        : NearbyVisibility.NONE;
                 var collection = mc.levelRenderer.collectPerFrameRenderThreadGizmos()) {
                mc.levelRenderer.render(pool, false, cameraState, fog.getBuffer(FogRenderer.FogMode.WORLD),
                        cameraState.fogData.color, true, false);
                nearbyAdded = nearby.added();
                nearbyCompiled = nearby.compiled;
            }
            mc.levelRenderer.endFrame();
            fog.endFrame();
            pool.endFrame();
            if (!centerReady) return; // wait/current placeholder; never reuse a sky-only or old-surface thumbnail.
            // Vanilla screen-quad blit scales GPU-side; no screenshot or CPU readback.
            RenderSystem.getDevice().createCommandEncoder().clearColorTexture(frame.thumbnail.getColorTexture(), CLEAR);
            scratch.blitAndBlendToTexture(frame.thumbnail.getColorTextureView(), null);
            frame.sample = new FrameSample(frame.completed + 1, camera.position(), underCeiling,
                    selected.player.isSpectator(), eyeInSolid, nearbyAdded, nearbyCompiled, centerHit, centerReady);
        } finally {
            state.cameraRenderState = previousCameraState;
            foregroundTextures.bind(main);
            mc.options.setCameraType(cameraType);
            gs.shouldRenderLevel = previousWorldRendering;
            access.schism$pipCamera(cameraPrevious);
            access.schism$pipLightmap(lightPrevious);
            access.schism$pipFog(fogPrevious);
            renderer.setLevel(activeLevel);
            RenderSystem.setProjectionMatrix(priorProjection, priorProjectionType);
            RenderSystem.setGlobalSettingsUniform(priorGlobals);
        }
    }

    private static BlockPos centerTerrainHit(ClientLevel level, LocalPlayer player, Camera camera) {
        var forward = camera.forwardVector();
        var origin = camera.position();
        var end = origin.add(forward.x() * 32, forward.y() * 32, forward.z() * 32);
        var hit = level.clip(new ClipContext(origin, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.BLOCK
                && ChunkResidency.coversRay(level, origin, hit.getLocation()) ? hit.getBlockPos() : null;
    }

    private static boolean caveTargetReady(LevelRenderer renderer, BlockPos pos, long dirtyAt, long fadeMillis) {
        var area = renderer.viewArea();
        var section = area == null ? null : area.getRenderSectionAt(pos);
        if (section == null) return false;
        var mesh = section.getSectionMesh();
        return mesh.hasRenderableLayers() && mesh.getCompileTaskStartTime() - dirtyAt >= 0
                && section.getVisibility(Util.getMillis(), fadeMillis) >= .75f;
    }

    /**
     * An aerial RTS pass can own the cached visibility graph for this same renderer.
     * In an enclosed first-person view seed its immediate draw list from actually loaded
     * source-camera sections, not that aerial graph. Depth/fog still apply normally;
     * this creates no mesh, loads no chunk, and restores the shared list after this pass.
     */
    private static final class NearbyVisibility implements AutoCloseable {
        static final NearbyVisibility NONE = new NearbyVisibility(null);
        private final ObjectArrayList<RenderSection> sections;
        private final int originalCount;
        private int compiled;

        private NearbyVisibility(ObjectArrayList<RenderSection> sections) {
            this.sections = sections;
            originalCount = sections == null ? 0 : sections.size();
        }

        static NearbyVisibility include(LevelRenderer renderer, ClientLevel level, Camera camera, BlockPos eye) {
            var area = renderer.viewArea();
            if (area == null) return NONE; // Another renderer (e.g. Sodium) owns chunk visibility.
            var result = new NearbyVisibility(renderer.visibleSections());
            try {
                var included = Collections.newSetFromMap(new IdentityHashMap<RenderSection, Boolean>());
                included.addAll(result.sections);
                for (var section : candidates(renderer, level, camera, eye)) {
                    if (section.getSectionMesh().hasRenderableLayers()) result.compiled++;
                    if (included.add(section)) result.sections.add(section);
                }
                return result;
            } catch (RuntimeException | Error failure) {
                result.close();
                throw failure;
            }
        }

        static ObjectArrayList<RenderSection> candidates(LevelRenderer renderer, ClientLevel level, Camera camera,
                                                         BlockPos eye) {
            var area = renderer.viewArea();
            var candidates = new ObjectArrayList<RenderSection>();
            if (area == null) return candidates;
            var frustum = camera.getCullFrustum();
            int eyeX = eye.getX() >> 4, eyeY = eye.getY() >> 4, eyeZ = eye.getZ() >> 4;
            var origin = new BlockPos.MutableBlockPos();
            for (int dx = -CAVE_SECTION_RADIUS; dx <= CAVE_SECTION_RADIUS; dx++) {
                for (int dz = -CAVE_SECTION_RADIUS; dz <= CAVE_SECTION_RADIUS; dz++) {
                    int cx = eyeX + dx, cz = eyeZ + dz;
                    if (!ChunkResidency.loaded(level, cx, cz)) continue;
                    for (int dy = -CAVE_SECTION_RADIUS; dy <= CAVE_SECTION_RADIUS; dy++) {
                        origin.set(cx << 4, (eyeY + dy) << 4, cz << 4);
                        var section = area.getRenderSectionAt(origin);
                        if (section == null || !origin.equals(section.getRenderOrigin())) continue;
                        var bounds = section.getBoundingBox();
                        if (bounds.contains(camera.position()) || frustum.isVisible(bounds)) candidates.add(section);
                    }
                }
            }
            return candidates;
        }

        int added() {
            return sections == null ? 0 : Math.max(0, sections.size() - originalCount);
        }

        @Override public void close() {
            if (sections != null && sections.size() > originalCount)
                sections.removeElements(originalCount, sections.size());
        }
    }

    public static void close() {
        setTarget(null);
        FRAMES.values().forEach(Frame::close);
        FRAMES.clear();
        if (scratch != null) scratch.destroyBuffers();
        nextCapture = 0;
        nextSource = 0;
        if (lightmap != null) lightmap.close();
        if (globals != null) globals.close();
        if (projection != null) projection.close();
        if (fog != null) fog.close();
        if (pool != null) pool.close();
        scratch = null;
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
