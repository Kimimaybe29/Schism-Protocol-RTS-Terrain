package dev.exocutor.tandem.schismata.blueprint;

import dev.exocutor.tandem.schismata.blueprint.upstream.BlockPlacementPlanner;
import dev.exocutor.tandem.schismata.blueprint.upstream.BlueprintParseException;
import dev.exocutor.tandem.schismata.blueprint.upstream.BlueprintReaders;
import dev.exocutor.tandem.schismata.blueprint.upstream.BlueprintTransform;
import dev.exocutor.tandem.schismata.blueprint.upstream.RtsBlueprint;
import dev.exocutor.tandem.schismata.blueprint.upstream.VanillaStructureNbtReader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Bounded file import and pure upstream placement planning. This class never places a block. */
public final class BlueprintBridge {
    public static final Path DIRECTORY = Path.of("schismata", "blueprints");
    public static final int MAX_FILE_BYTES = 1024 * 1024;
    public static final int MAX_PLACEMENTS = VanillaStructureNbtReader.MAX_BLOCK_ENTRIES;
    private static final int WORLD_XZ = 29_999_999;
    private static final int WORLD_Y = 2_048;
    private static final Pattern FILE_NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]{0,79}\\.nbt",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private BlueprintBridge() {}

    /** Opaque imported structure. Entity and block-entity data are never exported to a worker. */
    public static final class Blueprint {
        private final RtsBlueprint data;
        private Blueprint(RtsBlueprint data) { this.data = data; }
        public String name() { return data.name(); }
        public Vec3i size() { return data.size(); }
        public int count() { return data.blockCount(); }
    }

    /**
     * supported means it is a direct single-item block placement candidate. Surviving world
     * support, facing, collision, actual item possession, permissions and result require the worker.
     */
    public record Placement(BlockPos target, BlockState state, List<Item> items, boolean supported) {
        public Placement { target = target.immutable(); items = List.copyOf(items); }
    }

    /** Upstream ordering is preserved. The plan is only data, never an automatic execution request. */
    public record Plan(String name, List<Placement> placements) {
        public Plan { placements = List.copyOf(placements); }
        public int unsupported() {
            return (int)placements.stream().filter(p -> !p.supported()).count();
        }
    }

    /**
     * Reads only the explicitly supplied basename in this game profile's schismata/blueprints.
     * No arbitrary paths, directory scanning, external links, or unbounded reads.
     */
    public static Blueprint readSelected(Path gameDirectory, String fileName, RegistryAccess registryAccess)
            throws IOException {
        Objects.requireNonNull(gameDirectory);
        Objects.requireNonNull(registryAccess);
        if (fileName == null || !FILE_NAME.matcher(fileName).matches())
            throw new IOException("Select a .nbt filename (no path) in " + DIRECTORY);
        Path root = gameDirectory.toRealPath();
        Path folder = root.resolve(DIRECTORY).normalize();
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || !folder.toRealPath().equals(folder))
            throw new IOException("Create the blueprint folder inside this game profile: " + DIRECTORY);
        Path selected = folder.resolve(fileName);
        var attrs = Files.readAttributes(selected, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.size() > MAX_FILE_BYTES || attrs.size() == 0
                || !selected.toRealPath().getParent().equals(folder))
            throw new IOException("Select a regular .nbt file (maximum 1 MiB) in " + DIRECTORY);
        byte[] data;
        try (var input = Files.newInputStream(selected, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            data = input.readNBytes(MAX_FILE_BYTES + 1);
        }
        if (data.length == 0 || data.length > MAX_FILE_BYTES) throw new IOException("Blueprint file exceeds the size limit");
        try {
            var parsed = BlueprintReaders.parse(data, fileName, registryAccess);
            if (parsed.blockCount() == 0) throw new IOException("Blueprint contains no placeable blocks");
            for (var block : parsed.blocks()) {
                if (block.isMissingBlock()) throw new IOException("Unknown blueprint block: " + block.missingBlockId());
            }
            return new Blueprint(parsed);
        } catch (BlueprintParseException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
    }

    public static Plan plan(Blueprint blueprint, BlockPos anchor, int yQuarterTurns) {
        return plan(blueprint, anchor, yQuarterTurns, 0, 0);
    }

    public static Plan plan(Blueprint blueprint, BlockPos anchor, int yQuarterTurns, int xQuarterTurns, int zQuarterTurns) {
        Objects.requireNonNull(blueprint);
        Objects.requireNonNull(anchor);
        if (!inWorld(anchor)) throw new IllegalArgumentException("Blueprint anchor is outside world coordinates");
        var data = blueprint.data;
        var pivot = BlueprintTransform.centerRotationOffset(data.size(), yQuarterTurns, xQuarterTurns, zQuarterTurns);
        var upstream = BlockPlacementPlanner.compute(data, anchor, pivot, yQuarterTurns, xQuarterTurns, zQuarterTurns);
        var placements = new ArrayList<Placement>(upstream.size());
        for (var entry : upstream) {
            if (entry == null || !inWorld(entry.target()))
                throw new IllegalArgumentException("Blueprint extends outside world coordinates");
            var state = entry.state();
            var items = entry.items();
            boolean direct = items.size() == 1 && items.getFirst() instanceof BlockItem item
                && item.getBlock() == state.getBlock() && !state.hasBlockEntity() && state.getFluidState().isEmpty()
                && (entry.blockEntityTag() == null || entry.blockEntityTag().isEmpty());
            placements.add(new Placement(entry.target(), state, items, direct));
        }
        return new Plan(data.name(), placements);
    }

    private static boolean inWorld(BlockPos p) {
        return Math.abs((long)p.getX()) <= WORLD_XZ && Math.abs((long)p.getZ()) <= WORLD_XZ
            && Math.abs((long)p.getY()) <= WORLD_Y;
    }
}
