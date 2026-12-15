/*
 * SPDX-License-Identifier: LGPL-3.0-only
 * Original RTS Building source by Hcrab and contributors.
 * Origin: https://github.com/Hcrab/RTSbuilding/tree/f5944faf879ea0ef33f70e1378b1b88bb77f9fbb
 * Modified by Schismata maintainers: client-side planning port for Minecraft/Fabric 26.3.
 */
package dev.exocutor.tandem.schismata.blueprint.upstream;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * 原版 Minecraft 结构 NBT（.nbt）蓝图读取器。
 * <p>
 * 解析由 Minecraft 结构方块保存的标准 NBT 格式，
 * 以及由 {@code BlueprintWriters.toVanillaStructureTag} 生成的内部格式。
 * 还包含一个从已解压的 {@link CompoundTag} 直接解析的公开方法，用于持久化恢复路径。
 */
public final class VanillaStructureNbtReader {
    public static final int MAX_BLOCK_ENTRIES = 512;
    public static final int MAX_SIDE = 48;
    private static final long MAX_NBT_BYTES = 4L * 1024 * 1024;

    private VanillaStructureNbtReader() {
    }

    /**
     * 从压缩的字节数组解析原版 NBT 蓝图。
     */
    static RtsBlueprint parse(byte[] data, String fileName, RegistryAccess registryAccess) throws BlueprintParseException {
        CompoundTag root = readCompressed(data, fileName);
        return parse(root, cleanName(fileName), fileName, registryAccess);
    }

    /**
     * 从已经解压的 {@link CompoundTag} 解析蓝图。
     * <p>
     * 用于持久化恢复路径——直接从存储的 NBT 重建蓝图，无需经过文件 I/O。
     *
     * @param root           包含蓝图数据的 NBT 标签
     * @param name           蓝图名称
     * @param sourceName     来源文件名
     * @param registryAccess 注册表访问
     * @return 解析后的蓝图对象
     */
    public static RtsBlueprint parse(CompoundTag root, String name, String sourceName, RegistryAccess registryAccess)
            throws BlueprintParseException {
        if (root.contains("palettes")) throw new BlueprintParseException("Multiple alternative palettes are unsupported");
        if (root.contains("entities") && !requiredList(root, "entities", MAX_BLOCK_ENTRIES).isEmpty())
            throw new BlueprintParseException("Entity payloads are not supported");
        Vec3i size = readSize(root);
        HolderGetter<Block> blocks = registryAccess.lookupOrThrow(Registries.BLOCK);
        ListTag paletteTag = requiredList(root, "palette", MAX_BLOCK_ENTRIES);
        List<PaletteEntry> palette = new ArrayList<>(paletteTag.size());
        for (int i = 0; i < paletteTag.size(); i++) {
            CompoundTag paletteEntry = normalizePalette(paletteTag.getCompound(i).orElseThrow(() ->
                new BlueprintParseException("Malformed palette entry")));
            String missingId = missingBlockId(paletteEntry);
            if (!missingId.isBlank()) {
                palette.add(new PaletteEntry(Blocks.AIR.defaultBlockState(), missingId));
                continue;
            }
            var state = NbtUtils.readBlockState(blocks, paletteEntry);
            validateState(paletteEntry, state);
            palette.add(new PaletteEntry(state, ""));
        }

        ListTag blockList = requiredList(root, "blocks", MAX_BLOCK_ENTRIES);
        List<RtsBlueprintBlock> out = new ArrayList<>(blockList.size());
        var used = new HashSet<BlockPos>();
        for (int i = 0; i < blockList.size(); i++) {
            CompoundTag blockTag = blockList.getCompound(i).orElseThrow(() ->
                new BlueprintParseException("Malformed block entry"));
            int stateIndex = blockTag.get("state") instanceof IntTag entry ? entry.intValue() : -1;
            if (stateIndex < 0 || stateIndex >= palette.size()) throw new BlueprintParseException("Invalid palette index");
            PaletteEntry paletteEntry = palette.get(stateIndex);
            BlockState state = paletteEntry.state();
            BlockPos pos = readPos(blockTag);
            if (pos.getX() < 0 || pos.getX() >= size.getX() || pos.getY() < 0 || pos.getY() >= size.getY()
                    || pos.getZ() < 0 || pos.getZ() >= size.getZ() || !used.add(pos))
                throw new BlueprintParseException("Invalid or duplicate block coordinate");
            CompoundTag blockEntityTag = blockTag.getCompound("nbt").orElseGet(CompoundTag::new).copy();
            String materialItemId = blockTag.getStringOr("rtsbuilding_material_item", "");
            if (!paletteEntry.missingBlockId().isBlank()) {
                out.add(RtsBlueprintBlock.missing(pos, paletteEntry.missingBlockId(), blockEntityTag));
                continue;
            }
            if (state.isAir() || state.is(Blocks.STRUCTURE_VOID)) {
                continue;
            }
            out.add(new RtsBlueprintBlock(pos, state, blockEntityTag, "", materialItemId));
        }
        return RtsBlueprint.create(name, sourceName, BlueprintFormat.VANILLA_NBT, size, out);
    }

    /** 检测调色板条目是否对应缺失方块 */
    private static String missingBlockId(CompoundTag paletteEntry) throws BlueprintParseException {
        String name = paletteEntry.getString("id").orElseThrow(() -> new BlueprintParseException("Missing block name"));
        if (name.isBlank()) throw new BlueprintParseException("Empty block name");
        Identifier id = Identifier.tryParse(name);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return name == null ? "" : name;
        }
        return "";
    }

    /** 读取并解压 NBT 数据 */
    private static CompoundTag readCompressed(byte[] data, String fileName) throws BlueprintParseException {
        try {
            return NbtIo.readCompressed(new ByteArrayInputStream(data), NbtAccounter.create(MAX_NBT_BYTES));
        } catch (Exception ex) {
            throw new BlueprintParseException("读取压缩 NBT 蓝图失败: " + fileName, ex);
        }
    }

    /** 读取蓝图尺寸 */
    private static Vec3i readSize(CompoundTag root) throws BlueprintParseException {
        var size = triplet(root, "size");
        if (size.getX() < 1 || size.getY() < 1 || size.getZ() < 1
                || size.getX() > MAX_SIDE || size.getY() > MAX_SIDE || size.getZ() > MAX_SIDE)
            throw new BlueprintParseException("Expected blueprint sides of 1–" + MAX_SIDE + " blocks");
        return size;
    }

    /** 读取方块位置数据 */
    private static BlockPos readPos(CompoundTag blockTag) throws BlueprintParseException {
        return triplet(blockTag, "pos");
    }

    private static BlockPos triplet(CompoundTag root, String name) throws BlueprintParseException {
        var list = requiredList(root, name, 3);
        if (list.size() != 3 || !(list.get(0) instanceof IntTag x) || !(list.get(1) instanceof IntTag y)
                || !(list.get(2) instanceof IntTag z)) throw new BlueprintParseException("Expected three integers: " + name);
        return new BlockPos(x.intValue(), y.intValue(), z.intValue());
    }

    private static ListTag requiredList(CompoundTag tag, String key, int max) throws BlueprintParseException {
        var list = tag.getList(key).orElseThrow(() -> new BlueprintParseException("Missing NBT list: " + key));
        if (list.size() > max) throw new BlueprintParseException("Too many entries in " + key + " (limit " + max + ")");
        return list;
    }

    /** 1.21.1 RTS Building writes Name/Properties; 26.3 structures use id/properties. */
    private static CompoundTag normalizePalette(CompoundTag input) throws BlueprintParseException {
        if (!input.contains("Name") && !input.contains("Properties")) return input;
        if (input.contains("id") || input.contains("properties"))
            throw new BlueprintParseException("A palette entry mixes legacy and current keys");
        var normalized = new CompoundTag();
        normalized.putString("id", input.getString("Name").orElseThrow(() ->
            new BlueprintParseException("Missing legacy block name")));
        if (input.contains("Properties")) normalized.put("properties", input.getCompound("Properties").orElseThrow(() ->
            new BlueprintParseException("Malformed legacy Properties")));
        return normalized;
    }

    private static void validateState(CompoundTag palette, BlockState state) throws BlueprintParseException {
        var encoded = NbtUtils.writeBlockState(state);
        if (!Objects.equals(Identifier.tryParse(encoded.getStringOr("id", "")), Identifier.tryParse(palette.getStringOr("id", ""))))
            throw new BlueprintParseException("Unknown block state");
        if (!palette.contains("properties")) return;
        var requested = palette.getCompound("properties").orElseThrow(() -> new BlueprintParseException("Malformed properties"));
        var actual = encoded.getCompoundOrEmpty("properties");
        for (var key : requested.keySet()) {
            if (requested.getString(key).isEmpty() || !requested.getString(key).equals(actual.getString(key)))
                throw new BlueprintParseException("Unknown or invalid state property: " + key);
        }
    }

    /** 从文件名中提取干净的名称 */
    private static String cleanName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "Blueprint";
        }
        int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        String base = slash >= 0 ? fileName.substring(slash + 1) : fileName;
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    /** 内部调色板条目记录 */
    private record PaletteEntry(BlockState state, String missingBlockId) {
    }
}
