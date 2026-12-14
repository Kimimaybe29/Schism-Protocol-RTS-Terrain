# Schism Protocol · 裂解协议

这个项目是一个纯溜溜梅项目，作者刚学python，拿GPT乱玩玩java

之后的readme都是GPT生成的，AI味比较重，见谅




> 我切换到另一个角色时，刚才跳下台阶的那个我，能自己落地吗？

Schism Protocol 是一个基于 [Tandem](https://github.com/releaseofliability/tandem) 的 Minecraft Java 版客户端实验项目。我想在一个窗口里操控一支小队。即使我只看着其中一名玩家，其他人也能继续行动。

这个想法来自我看过的多人协作生存录像。有人探路，有人运送物资，有人留在基地施工。我想试试，一个人能不能也体验到这样的配合，顺便在这个过程中学会读懂和维护 Java 代码。

**当前进度**　[Experiment 01](docs/experiment-01.md) 已在精简 Fabric 26.3 环境中通过双账号移动测试。这个分支还没有发布独立版本，XPlus 整合包兼容性待复测。

## 第一个实验 · 两个人，一个窗口

Tandem 已经能让多个账号同时在线，并在不同维度的玩家之间切换。第一步是验证当输入和镜头交给 B 时，A 的移动能否继续正常同步。

在自己的测试服务器上，用两个账号做一次对照。先让 A 从两格高的平台走下，记录正常落地的表现。第二次在 A 离开平台后立刻切到 B，从 B 的视角观察 A，等几秒再切回。两次都记录服务端看到的 A 的高度。

| 验收项 | 通过条件 |
| --- | --- |
| 后台落地 | 切回 A 之前，B 的画面和服务端坐标都显示 A 已落地 |
| 输入独立 | 操控 B 前后移动时，A 不跟着走 |
| 切换稳定 | 切回 A 时没有突然跳位，也没有继续执行 B 的按键 |
| 退出干净 | 单独断开 B 后 A 仍能游玩，最后退出时客户端不崩溃 |

先在精简环境中复现，再逐个加入地图、动态光源和 Baritone。每次只改变一个条件。用相同视距和场景对比修改前后的帧时间、内存和切换延迟。

## 已观察到的问题

以下记录来自 Tandem `0.2.3+26.3` 与 XPlus 的组合。上游 [构建文件](https://github.com/releaseofliability/tandem/blob/main/build.gradle) 在首次检查时声明的是 `0.2.2+26.3`。复测时请同时记录源码提交号和实际加载的 JAR 版本。

| 场景 | 观察结果 |
| --- | --- |
| 切走正在下落的玩家 | 从另一个账号看，角色会悬空。切回后位置突然变化。还需对照服务端坐标定位原因。 |
| 加入第二个账号 | LambDynamicLights 曾在区块重建调度器为空时崩溃。 |
| 多维度切换与退出 | Xaero 地图曾强制结束旧会话。退出时，大地图和小地图雷达都曾访问已卸载的世界。 |
| Baritone 寻路 | 切换玩家后，寻路控制跟着前台玩家走，日志还显示世界缓存被反复卸载和加载。 |

## 三个项目如何分工

| 项目 | 负责什么 | 进度 |
| --- | --- | --- |
| **Schism Protocol · 裂解协议** | 管理每名玩家的连接、世界、输入和切换。一个账号从连接到断开的这段运行状态称为“会话”。 | 本仓库，先做双账号实验 |
| **Schismata · 裂格** | 分配任务、控制行动。视角模块 Panopticon 负责等距视角、框选和多画面预览。 | 规划中 |
| **Overthinker** | 可选的 AI 规划模块，把长期目标拆成小队任务。 | 规划中 |

第一轮实验无需安装 Schismata、Overthinker 或 Baritone。先验证两个玩家能独立行动，再决定是否需要独立进程。

## 从哪里读代码

可以带着三个问题读，不必从头通读整个仓库。

1. **一个玩家拥有哪些状态？** 打开 [Session.java](common/src/main/java/dev/exocutor/tandem/Session.java)，找出玩家、世界和网络连接分别存在哪里。
2. **切换玩家时，哪些对象发生了变化？** 在 [Tandem.java](common/src/main/java/dev/exocutor/tandem/Tandem.java) 中对比 `select()` 和 `inSession()`。前者交出控制权，后者临时进入指定会话执行一段逻辑。
3. **没有选中的玩家还在做什么？** 在同一文件的 `tick()` 中跟踪一次后台更新，看看重置输入、更新实体和调用 `sendChanges()` 的先后顺序。

## 在本地构建 Fabric 版

准备 JDK 25。在仓库根目录运行 Gradle 包装脚本，首次构建需要下载依赖。

**Windows PowerShell**

```powershell
.\gradlew.bat :fabric:build
```

**macOS / Linux**

```sh
./gradlew :fabric:build
```

构建产物位于 `fabric/build/libs/`。使用单独的 Minecraft 26.3 测试实例，安装 Fabric Loader 0.20.1 或更新版本及对应的 Fabric API。当前沿用上游模组 ID `tandem`，测试构建和原版 Tandem 只装其中一个。

使用微软账号时，通过 [In-Game Account Switcher](https://modrinth.com/mod/in-game-account-switcher) 添加账号。进入服务器后，按 **Ctrl + F6** 管理连接，按 **Z** 轮换玩家，按 **F6** 选择玩家。请只在允许多账号测试的环境中使用。

## 上游与许可

感谢 Exocutor 开发的 [Tandem](https://github.com/releaseofliability/tandem)。完整的安装、账号设置、快捷键和兼容性说明见[上游 README](https://github.com/releaseofliability/tandem#readme)。

上游代码采用 [MIT 许可](LICENSE)。Copyright (c) 2026 Exocutor.
