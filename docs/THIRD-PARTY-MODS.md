# 第三方模组与源码复用

适用版本：Schismata **0.1.6 / Minecraft Java 26.3 / Fabric**。在这里记录实际依赖、源码出处、可选集成，以及尚未随版本发布的试验；不要把参考项目列为安装依赖。

## 当前版本实际使用

| 项目 | 版本或来源 | 用途与安装方式 |
| --- | --- | --- |
| [Tandem · Exocutor](https://www.curseforge.com/minecraft/mc-mods/tandem-mod) | 原版 0.2.1，基线 `a8832a8`；[MIT](../LICENSE) | 多会话客户端和切换的源码基础，已纳入本项目 JAR。保留 `tandem` 模组 ID，**不要另装原版 Tandem**。 |
| [Fabric API](https://github.com/FabricMC/fabric-api) | `0.166.2+26.3`，Fabric Loader `0.20.1` | 客户端必需依赖；请单独安装官方 Fabric API。 |
| [Baritone](https://github.com/cabaletta/baritone/releases/tag/v1.20.0) | 上游 `25111daedf1d59e6a8dfb5a3e61885cdb8d953df`，Schismata fork `69d21ac293668b8222a2e30856decc3fc845a139` | 队员寻路。发布包提供独立的 `baritone-schismata-fabric.jar` 和对应源码，**不要另装普通 Baritone**。[构建和许可说明](../baritone-fork/README.md)。 |
| [RTS Building](https://github.com/Hcrab/RTSbuilding/tree/f5944faf879ea0ef33f70e1378b1b88bb77f9fbb) | Fabric 1.21.1 上游 `f5944faf879ea0ef33f70e1378b1b88bb77f9fbb` | 已移植原版 NBT 读图、旋转、材料/放置规划及 Range Hiding 的区域、射线逻辑；嵌入 Schismata JAR，**不用额外装 RTS Building**。相关源码及两份归属说明为 LGPL-3.0-only；未使用上游远程改方块执行器、材质或音频。 [26.3 移植说明](RTSBUILDING-PORT-0.1.6.md)。 |

## 可选集成

| 项目 | 已核对版本 | 用途与边界 |
| --- | --- | --- |
| [In-Game Account Switcher（IAS）](https://modrinth.com/mod/in-game-account-switcher/version/oS3Q4s88) | `9.0.8+26.3-fabric` | 调用 IAS 自己的 Microsoft 账户登录流程，需另外安装官方 JAR；离线角色不需要它。已验证登录入口，真实两账号同时认证尚未验收。[IAS 说明](IAS.md)。 |
| [Mod Menu](https://github.com/TerraformersMC/ModMenu) | 构建引用 `18.0.0` | 提供模组菜单入口；可选，不随发布包分发。 |

## 未随包集成：参考与实验

| 项目 | 用途和目前状态 |
| --- | --- |
| [ViewportCam](https://github.com/wlm3201/viewport-cam) | 参考 `1.0.0` 的镜头设计；不调用、不打包。 |
| [Selective Rendering](https://github.com/wlm3201/selective-rendering) | 参考 `1.0.3` 的遮挡操作；不调用、不复制其代码或资源、不打包。 |
| [Voxy](https://modrinth.com/mod/voxy/version/5tsTC1sY) + [Sodium](https://modrinth.com/mod/sodium/version/WpLMZKBh) | 测过 `0.2.21-beta` + `0.9.4`，有渲染/退出问题，不属于支持配置，不随包分发。 |
| [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) | 仅识别为可选 LOD 环境，未通过兼容验收，不随包分发。 |

独立 RTS Building fork 仍是 1.21.1 的计划入口试验；没有当作 26.3 可安装的完整模组发布。

## 新功能默认流程

1. **先搜 GitHub，再写代码。** 优先找已实现相同或近似功能的模组、库、API；核对许可证、目标游戏或平台版本、加载器和是否仍可维护。
2. **能直接接就直接接。** 若不适配，优先小范围修改上游源码或 fork；记录上游提交、修改范围和许可。许可证不允许的源码或素材不复制。只有没有合适方案时才自写，并记录排除理由。
3. **在这个 Markdown 更新清单。** 记项目和上游链接、版本/提交、借用了什么、类型、许可和验证状态。没有分发的参考或实验继续放在独立一栏。
