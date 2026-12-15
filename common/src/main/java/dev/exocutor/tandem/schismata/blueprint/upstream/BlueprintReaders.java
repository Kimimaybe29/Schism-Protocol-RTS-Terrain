/*
 * SPDX-License-Identifier: LGPL-3.0-only
 * Original RTS Building source by Hcrab and contributors.
 * Origin: https://github.com/Hcrab/RTSbuilding/tree/f5944faf879ea0ef33f70e1378b1b88bb77f9fbb
 * Modified by Schismata maintainers: client-side planning port for Minecraft/Fabric 26.3.
 */
package dev.exocutor.tandem.schismata.blueprint.upstream;

import net.minecraft.core.RegistryAccess;

/**
 * 蓝图读取器门面 —— 根据文件扩展名自动路由到对应的格式解析器。
 * <p>
 * 统一入口，调用方只需传入原始字节数据和文件名，
 * 无需关心底层使用了哪种格式解析引擎。
 */
public final class BlueprintReaders {

    private BlueprintReaders() {
    }

    /**
     * 解析蓝图文件数据并返回统一的 {@link RtsBlueprint} 对象。
     * <p>
     * 根据文件名自动检测格式并委派给对应的解析器。
     *
     * @param data           蓝图文件的原始字节数据
     * @param fileName       文件名（用于格式检测和错误报告）
     * @param registryAccess 注册表访问（用于解析方块状态）
     * @return 解析后的蓝图对象
     * @throws BlueprintParseException 如果解析失败
     */
    public static RtsBlueprint parse(byte[] data, String fileName, RegistryAccess registryAccess)
            throws BlueprintParseException {
        if (data == null || data.length == 0) {
            throw new BlueprintParseException("空的蓝图文件");
        }
        BlueprintFormat format = BlueprintFormat.fromFileName(fileName);
        if (format != BlueprintFormat.VANILLA_NBT || fileName == null
                || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".nbt"))
            throw new BlueprintParseException("Only vanilla / RTS Building .nbt blueprints are supported by this port");
        return VanillaStructureNbtReader.parse(data, fileName, registryAccess);
    }
}
