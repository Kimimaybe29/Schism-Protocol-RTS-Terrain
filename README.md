此为实验性的溜溜梅许愿项目，不建议用于生产环境

# Schismata（裂格）＋ Schism Protocol（裂解协议）

**0.1.6：** [蓝图派工、逐格地下剖切、安装与测试](docs/RTSBUILDING-PORT-0.1.6.md)

**0.1.5：** [普通采矿修复与验证](docs/MINING-HOTFIX-0.1.5.md)

**0.1.4：** [地下定位、剖切、实时小窗和同类方块采矿](docs/RTS-CAVES-0.1.4.md)

**0.1.3：** [远地形、等距风格、地下剖切和快捷键](docs/RTS-TERRAIN-0.1.3.md) · [原版实机验证](docs/VALIDATION-0.1.3.md) · [0.1.2 四人、任务与按种类取样](docs/RTS-TASKS-0.1.2.md)

一个 Minecraft 窗口操控一支小队。这一版以 Native / Tandem 的玩家会话为底层，没有通过隐藏、重启或轮流打开多个 Minecraft 客户端来模拟切换。每个队员有自己的服务器连接、玩家、世界和游戏操作状态。客户端只开一次；进入游戏后可以继续加入队员或在队员之间切换。

[第三方模组、源码出处与新功能复用流程](docs/THIRD-PARTY-MODS.md)

## 安装与联机

- 建议新建独立的 **Minecraft Java 26.3 / Fabric 0.20.1 / JDK 25** 游戏实例。装入对应的 Fabric API、`schismata-protocol-fabric-…jar` 和配套的 **`baritone-schismata-fabric.jar`**。
- 本版保留原 Tandem 的模组 ID，不要同时放入原版 Tandem、Native、A–D 或普通 Baritone。配套寻路 JAR 来自本地源码 fork，不是从现成的 Baritone JAR 改名。
- **离线队员：**先进入允许离线身份的自有或获准测试的服务器，按 **Ctrl+F6** 打开账号管理，再添加不同的离线名字。
- **正版队员：**在同一个 Fabric 实例额外装官方 [IAS 9.0.8+26.3 Fabric](https://modrinth.com/mod/in-game-account-switcher/version/oS3Q4s88)，在 **Ctrl+F6** 里点 **通过 IAS 添加微软账号**，由自己在 IAS 打开的微软官方流程完成验证。返回后选中该微软账号，让它作为单独队员连接；不会使用 IAS 自带的全局切换登录来替换当前角色。没有 IAS 时，离线和启动器身份仍可使用。
- 真实在线双账号登录需要账号所有者操作，并用开启正版认证的服务器验证。见 [IAS 在线验收步骤](docs/IAS-ONLINE-VERIFY.md)。不支持其他 Mod 兼容性验证。
- **Z** 轮换角色，**F6** 打开角色选择。普通游戏界面接管角色会暂停该角色的自动任务；在 RTS 里可以指挥当前角色，退出 RTS 后它会暂停并交还键鼠。连接同一个服务器和同一个维度的其他队员，才能从当前 RTS 画面给他们点地发令。

## 快捷键

| 操作 | 用法 |
| --- | --- |
| 开关 RTS | **R**，也可用 Esc 退出 |
| 移动视角 | WASD / 方向键平移，Q/E 旋转，滚轮缩放，Home 回到角色 |
| 选队员 | 点名单、点世界标记或拖框；Shift 添加/取消；Ctrl+A 选同世界队员（含当前角色） |
| 派发任务 | 右键地面移动；**M** 切换到挖掘模式，再右键目标方块 |
| 排队 / 取消 | Shift+右键追加，不按 Shift 替换；**X** 停止并清空所选队员的任务 |
| 实时小窗 | 普通 HUD 显示所有后台玩家；RTS 显示全部玩家（包括当前角色）。每个 RTS 小窗右下角的 **接管** 按钮可切到对应角色的第一人称。右键名单或按 **P** 可置顶一个小窗 |
| 接管 | 双击队员名单，或退出 RTS 使用 Tandem 的 **Z / F6** |

小窗轮流更新各队员头部方向的真实游戏画面，不会每帧为全部队员重复渲染。普通 HUD 切换时会移除当前角色的小窗，补上刚放手的角色；RTS 里全部角色始终平权。未就绪或渲染不可用时不把旧画面标成新画面。

## 任务 AI 不用模型

[SchismataOrders.java](common/src/main/java/dev/exocutor/tandem/schismata/SchismataOrders.java) 给每名玩家维护一个 FIFO。任务有目标、维度和动作：`Move`、`Mine`、`Attack`。详情见 [0.1.2 战术任务和同种取样](docs/RTS-TASKS-0.1.2.md)。轮到任务时先检查玩家是否活着、是否被手动接管；移动交给真正的 [Baritone 26.3 上游源码](https://github.com/cabaletta/baritone/tree/v1.20.0) 的本地修改版，挖掘交给该角色自己的原版游戏模式逻辑。默认不为了走路自动挖路或搭桥。挖掘仅尝试选中的一个方块，要符合生存模式的视线和距离。没路、没加载区块、玩家换维度或超时都会在任务状态里区分，不会无限发送输入。

- [SchismRuntime.java](common/src/main/java/dev/exocutor/tandem/api/SchismRuntime.java)：把任务输入交给指定玩家，并保留正常手动接管。
- [SchismNavigation.java](common/src/main/java/dev/exocutor/tandem/schismata/nav/SchismNavigation.java)：将 Baritone 的寻路执行状态绑定到角色，而不是让所有队员共享主玩家寻路状态。
- [RTS UI](docs/RTS_UI.md)：视角、操作和界面约定。
- [原 Native 的落地实验](docs/experiment-01.md)：项目原先的游戏逻辑验证，不是这次 RTS 的验收。

暂不实现容器管理、材料/建筑规划、跨维度下达坐标任务、自动探索或高阶生成式 AI。不以第三方 Mod、光影或整合包兼容为目标。

## 源码构建

先按 [Baritone 源码构建说明](baritone-fork/README.md)生成 `libs/baritone-schismata-fabric.jar`，再用 JDK 25 运行：

```powershell
.\gradlew.bat :fabric:build
```

输出在 `fabric/build/libs/`。Baritone fork 的可复现源码修改和许可证随项目保存；Tandem 原代码的 MIT 声明保留在 [LICENSE](LICENSE)。实机 smoke 使用一个客户端和一个隔离的同版本 localhost 服务端，不写入已有世界。查看 [0.1.1 原服和 IAS 实测](docs/VALIDATION-0.1.1.md)、[0.1.0 隔离服实测](docs/VALIDATION.md) 与 [复现步骤](smoke/README.md)。
