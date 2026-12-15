package dev.exocutor.tandem;

import com.rtsbuilding.rtsbuilding.client.screen.culling.RtsCullingBox;
import com.rtsbuilding.rtsbuilding.client.screen.culling.RtsCullingRayClipper;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import java.util.Collections;
import java.util.IdentityHashMap;

/** One graphics-only 26.3 mesh variant. Worker jobs receive immutable upstream masks, never a global toggle. */
public final class SchismRangeRender {
    private static final long RESIDENCY_NS = 120_000_000L;
    private static Variant cached;
    private static Scope scope;
    private static long generation;
    private static long maskedRegions;

    private SchismRangeRender() {}

    public record Mask(long generation, SchismataRts.Cutaway request, RtsCullingBox box)
            implements RtsCullingRayClipper.CullingQuery {
        @Override public boolean shouldCull(BlockPos pos) { return box.contains(pos); }

        @Override public double distanceAfterCulledBlock(Vec3 origin, Vec3 direction, BlockPos pos, double maxDistance) {
            var hit = box.rayHit(origin, direction, maxDistance);
            return hit == null ? -1 : hit.exitDistance() + .05;
        }

        boolean hidesWholeSection(int x, int y, int z) {
            return y >= box.min().getY() && y + 15 <= box.max().getY()
                    && x >= box.min().getX() && x + 15 <= box.max().getX()
                    && z >= box.min().getZ() && z + 15 <= box.max().getZ();
        }

        boolean intersectsRegion(int x, int y, int z) {
            return (x << 4) <= box.max().getX() && ((x + 3) << 4) > box.min().getX()
                    && (y << 4) <= box.max().getY() && ((y + 3) << 4) > box.min().getY()
                    && (z << 4) <= box.max().getZ() && ((z + 3) << 4) > box.min().getZ();
        }
    }

    public record PresentedRange(Mask mask, LongSet drawnSections) {
        public boolean drew(BlockPos pos) { return drawnSections.contains(SectionPos.asLong(pos)); }
    }

    static Variant acquire(Minecraft mc, Session source, SchismataRts.Cutaway cut) {
        if (cached != null && cached.source == source && cached.level == source.level
                && cached.mask.request.equals(cut)) return cached;
        close();
        var base = source.level;
        int low = Math.clamp(cut.ceilingY(), base.getMinY(), base.getMaxY() + 1);
        int max = base.getMaxY();
        int minX = (cut.centerChunkX() - 2) << 4, minZ = (cut.centerChunkZ() - 2) << 4;
        int maxX = ((cut.centerChunkX() + 3) << 4) - 1, maxZ = ((cut.centerChunkZ() + 3) << 4) - 1;
        // At the top boundary use an empty-outside-world range, not an inverted box.
        var box = new RtsCullingBox(1, new BlockPos(minX, low, minZ), new BlockPos(maxX, Math.max(low, max), maxZ));
        cached = new Variant(source, base, RenderContext.create(mc), new Mask(++generation, cut, box));
        return cached;
    }

    static void close() {
        Variant retiring = cached;
        cached = null;
        if (retiring != null) retiring.context.close();
    }

    public static long maskedRegions() { return maskedRegions; }

    /** The constructor runs on the extraction thread; the field stored in the region survives worker scheduling. */
    public static Mask maskForRegion(ClientLevel level, int x, int y, int z) {
        Scope live = scope;
        if (live == null || live.variant.level != level || !live.variant.mask.intersectsRegion(x, y, z)) return null;
        maskedRegions++;
        return live.variant.mask;
    }

    /** Substitute private level residency deltas and leave the real ClientChunkCache untouched. */
    public static boolean substituteChunkEvents(LevelExtractor extractor, ClientChunkCache cache, ChunkLoadingRenderState state) {
        Scope live = scope;
        if (live == null || live.variant.context.extractor != extractor
                || live.variant.level.getChunkSource() != cache) return false;
        live.variant.residency(live.camera);
        state.addedLoadedChunks = live.variant.addedChunks;
        state.removedLoadedChunks = live.variant.removedChunks;
        state.addedEmptySections = live.variant.addedEmpty;
        state.removedEmptySections = live.variant.removedEmpty;
        return true;
    }

    /** Pick up ordinary client-world dirties without substituting collision/packets or consuming its event state. */
    public static void forwardSectionDirty(LevelExtractor from, int x, int y, int z) {
        Variant v = cached;
        if (v != null && from == v.source.render.extractor && v.source.level == v.level)
            v.context.extractor.setSectionDirty(x, y, z);
    }

    public static ObjectArrayList<RenderSection> sectionsToCompile(LevelExtractor extractor, ObjectArrayList<RenderSection> original) {
        Scope live = scope;
        if (live == null || live.variant.context.extractor != extractor) return original;
        return live.sections(original, true);
    }

    public static ObjectArrayList<RenderSection> sectionsToDraw(LevelRenderer renderer, ObjectArrayList<RenderSection> original) {
        Scope live = scope;
        if (live == null || live.variant.context.renderer != renderer) return original;
        var sections = live.sections(original, false);
        live.drawn.clear();
        var box = live.variant.mask.box;
        for (var section : sections) {
            if (!section.getSectionMesh().hasRenderableLayers()) continue;
            var p = section.getRenderOrigin();
            if (!ChunkResidency.loaded(live.variant.level, p)) continue;
            live.drawn.add(section.getSectionNode());
            if (p.getX() >= box.min().getX() && p.getX() <= box.max().getX()
                    && p.getZ() >= box.min().getZ() && p.getZ() <= box.max().getZ()
                    && p.getY() <= box.min().getY() && p.getY() + 48 >= box.min().getY()) live.ready = true;
        }
        return sections;
    }

    static final class Variant {
        final Session source;
        final ClientLevel level;
        final RenderContext context;
        final Mask mask;
        boolean initialized;
        private LongOpenHashSet knownChunks = new LongOpenHashSet(), knownEmpty = new LongOpenHashSet();
        private LongOpenHashSet addedChunks, removedChunks, addedEmpty, removedEmpty;
        private int lastX = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
        private long sampled;

        private Variant(Session source, ClientLevel level, RenderContext context, Mask mask) {
            this.source = source;
            this.level = level;
            this.context = context;
            this.mask = mask;
        }

        Scope scope(Camera camera) {
            return new Scope(this, camera);
        }

        private void residency(Camera camera) {
            int cx = camera.blockPosition().getX() >> 4, cz = camera.blockPosition().getZ() >> 4;
            long now = System.nanoTime();
            if (cx == lastX && cz == lastZ && now - sampled < RESIDENCY_NS) {
                addedChunks = new LongOpenHashSet();
                removedChunks = new LongOpenHashSet();
                addedEmpty = new LongOpenHashSet();
                removedEmpty = new LongOpenHashSet();
                return;
            }
            lastX = cx;
            lastZ = cz;
            sampled = now;
            var chunks = new LongOpenHashSet();
            var empty = new LongOpenHashSet();
            var cache = level.getChunkSource();
            int radius = Math.clamp(Tandem.client().options.getEffectiveRenderDistance(), 5, 12);
            for (int x = cx - radius; x <= cx + radius; x++) for (int z = cz - radius; z <= cz + radius; z++) {
                var c = cache.getChunk(x, z, ChunkStatus.FULL, false);
                if (c == null) continue;
                chunks.add(ChunkPos.pack(x, z));
                var sections = c.getSections();
                int minY = level.getMinY() >> 4;
                for (int i = 0; i < sections.length; i++) {
                    int sy = minY + i;
                    if (sections[i].hasOnlyAir() || mask.hidesWholeSection(x << 4, sy << 4, z << 4))
                        empty.add(SectionPos.asLong(x, sy, z));
                }
            }
            addedChunks = difference(chunks, knownChunks);
            removedChunks = difference(knownChunks, chunks);
            addedEmpty = difference(empty, knownEmpty);
            removedEmpty = difference(knownEmpty, empty);
            knownChunks = chunks;
            knownEmpty = empty;
        }

        private static LongOpenHashSet difference(LongOpenHashSet a, LongOpenHashSet b) {
            var difference = a.clone();
            difference.removeAll(b);
            return difference;
        }
    }

    static final class Scope implements AutoCloseable {
        final Variant variant;
        final Camera camera;
        final Scope previous;
        final LongOpenHashSet drawn = new LongOpenHashSet();
        boolean ready;

        private Scope(Variant variant, Camera camera) {
            this.variant = variant;
            this.camera = camera;
            previous = scope;
            scope = this;
        }

        PresentedRange presentation() {
            return ready ? new PresentedRange(variant.mask, LongSets.unmodifiable(drawn.clone())) : null;
        }

        private ObjectArrayList<RenderSection> sections(ObjectArrayList<RenderSection> original, boolean compile) {
            var area = variant.context.renderer.viewArea();
            if (area == null) return new ObjectArrayList<>();
            if (compile) area.repositionCamera(SectionPos.of(camera.position()));
            var selected = new ObjectArrayList<RenderSection>(original.size());
            var seen = Collections.newSetFromMap(new IdentityHashMap<RenderSection, Boolean>());
            for (var section : original) addSelected(section, selected, seen);

            // Seed in-frustum retained sections even while this variant's occlusion graph
            // is learning the new hole. The source-level graph never receives these inputs.
            var cut = variant.mask.request;
            int top = (cut.ceilingY() - 1) >> 4;
            int min = Math.max(variant.level.getMinY() >> 4, top - 3);
            var origin = new BlockPos.MutableBlockPos();
            for (int x = cut.centerChunkX() - 2; x <= cut.centerChunkX() + 2; x++)
                for (int z = cut.centerChunkZ() - 2; z <= cut.centerChunkZ() + 2; z++) {
                    if (!ChunkResidency.loaded(variant.level, x, z)) continue;
                    for (int y = top; y >= min; y--) {
                        origin.set(x << 4, y << 4, z << 4);
                        var section = area.getRenderSectionAt(origin);
                        if (section != null && origin.equals(section.getRenderOrigin())
                                && camera.getCullFrustum().isVisible(section.getBoundingBox())) addSelected(section, selected, seen);
                    }
                }
            return selected;
        }

        private void addSelected(RenderSection section, ObjectArrayList<RenderSection> selected,
                                 java.util.Set<RenderSection> seen) {
            var p = section.getRenderOrigin();
            if (!variant.mask.hidesWholeSection(p.getX(), p.getY(), p.getZ())
                    && ChunkResidency.loaded(variant.level, p) && seen.add(section)) selected.add(section);
        }

        @Override public void close() { scope = previous; }
    }
}
