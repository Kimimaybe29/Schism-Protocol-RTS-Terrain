# 0.1.3：远区块、等距风格和地下剖切

## 操作

- **R** 打开 RTS，WASD／中键可以平移镜头，不再受当前角色附近半径限制。**Ctrl+左键点名单**只移动观测镜头到该玩家，不接管；右上角小窗的 **接管** 才会切换玩家。
- **I** 在原来的斜俯视和 ViewportCam 风格的等距透视之间切换。新预设使用约 35.26° 的下倾角和更窄视场角，仍是透视投影，不是正交或严格等距。
- **K** 切换原版地下剖切。**Page Up / Page Down** 以 16 格为单位调高或调低天花板。剖切范围在镜头附近，隐藏较高的原版地形区段，不改碰撞、真实方块或队员第一人称小窗。原版区段遮挡仍生效；完全封闭洞穴的面未必可见，方块实体和 LOD 不在这一刀的范围里。不是连续半透明材质。
- **Esc** 退出 RTS 后暂停当前玩家的自动任务并保留队列，交回正常键鼠；其他玩家继续任务。**Ctrl+X** 清空当前角色任务；**Ctrl+Shift+X** 清空所有角色任务。两个快捷键不拦截聊天框或菜单里的输入；RTS 的 **X** 仍只清空框选队员的任务。

## 实时区块与 LOD

同服、同维度的队员各自通过原版服务器连接加载自己的区块。RTS 焦点落入队友已经加载的范围时，借用该队友的地形渲染和精确投影做选点，不改变前台角色。每帧只绘制一个有效来源的区块，并非把所有世界缓存拼成一张地图。区块是否存在用真实客户端缓存判断；未知区块不当成空气。没有实时区块覆盖时，不允许下达需要精确地形、方块或实体的命令。

可选 LOD 只作为既有缓存的远景背景。尝试验证的是官方 [Voxy 0.2.21-beta（26.3 Fabric）](https://modrinth.com/mod/voxy/version/5tsTC1sY) + Sodium 0.9.4、OpenGL、不装 Iris；不捆绑第三方模组。远景不是服务器真实区块，不能用于挖掘、攻击、实体判断或碰撞。Voxy 的 [26.3 脱离玩家摄像机修复](https://github.com/MCRcortex/voxy/pull/724) 仍未合并，不能把加载模组或通过界面测试等同于实现完整 LOD 兼容。安装外部地形渲染器时，本版禁用原版剖切以免叠加不一致的显示规则。

## 参考来源与遮挡策略

镜头交互参考 [ViewportCam 1.0.0](https://www.curseforge.com/minecraft/mc-mods/viewportcam/files/9458537)（[MIT](https://github.com/wlm3201/viewport-cam/blob/main/LICENSE)），保持 Schismata 自己的控制与按键，不需要同时装 ViewportCam。遮挡设计参考 [Selective Rendering 1.0.3](https://www.curseforge.com/minecraft/mc-mods/selective-rendering/files/9458299)（CC BY-NC 4.0）。该模组的公开选区修改会写入历史和配置，而且 [透明网格缓存不分会话](https://github.com/wlm3201/selective-rendering/blob/79772e8fef9d6bd51812b56e17064a53b48ecd49/src/client/java/com/selectiverendering/render/hiding/TerrainTranslucency.java#L30-L33)。本版不调用、不抄入、不附带它的代码；使用独立、渲染时生效的原版剖切规则，离开 RTS 后不留遮挡状态。
