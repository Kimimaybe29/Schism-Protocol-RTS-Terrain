# Schismata 0.1.0 + Schism Protocol：实机验收

2026-12-15，Windows 11 / JDK 25 / Minecraft 26.3 / Fabric Loader 0.20.1 / Fabric API 0.166.2+26.3 / OpenGL。配套的 Baritone 从官方 v1.20.0 源码 fork 构建，最终实测版本为 `1.20.0-3-g69d21ac`（SHA-256 `E2E842A9C8CBAE57B5C45F1B4851B8D9C32B9325EE9BE46298F460F05CDEE55D`）。

| 检查 | 结果 |
| --- | --- |
| 单客户端 | 同一次客户端启动内，两个后台队员和一个操作角色，以三个独立连接加入隔离本机服。 |
| RTS | R 打开斜俯视界面；通过实际名单选人和右键地面，把任务分给正确角色。 |
| 实时画中画 | 验证连续 GPU 预览、RTS 界面和普通 HUD 均能显示。实机截图显示队员视角里的地面和方块破坏粒子，与前台视角不同。 |
| 独立寻路 | 两名队员从 X=0.5 同时出发。服务器最后看到 A=(20.4141, 184, 3.5)，B=(23.2686, 184, -2.7602)。B 绕过 X=12 的墙进入目标区。 |
| 手动接管 | 接管 A 时任务暂停且停止自动移动；切回操作角色后，A 继续原队列，其余角色不被接管。 |
| 并行任务与挖掘 | A 在到达后执行排队的挖掘任务；服务器确认测试土块 (22, 184, 3) 已变成空气。前台角色也独立看到了两个队员的最终位置。 |
| 切换和关闭 | 原有 Z 切换、F6 选择窗口、前台相机和已固定的小窗通过测试；三个连接正常断开，客户端和本机测试服正常退出，脚本返回 0。 |

简要证据（这不是现有服务器的原始日志）：

```text
00:36:40  RTS roster selected one player; right-click queued a real BlockPos
00:36:42  Manual takeover paused A; returning to observer resumes its pending queue
00:36:46  SCHISM_MINING_VERIFIED
00:36:46  SCHISM_POSITIONS_VERIFIED
00:36:47  All three test sessions disconnected
00:36:48  Isolated server stopped and saved
```

早期构建的 Mixin 注册错误和退出时的 Baritone 缓存线程问题已修复；最终运行未重现。之前还有一次 Windows JVM 原生崩溃，最终使用不含飞行 JNI 的 fork 和标准 Loom 启动测试通过，不能据此断言那次崩溃有唯一原因。以上是受控地形上的离线回归测试，不代表正版在线多账号、跨维度预览、任意复杂地形或长时间压力测试已经通过。现有 25565 服务端的世界和账号设置没有改动。

操作和复现步骤见 [README](../README.md) 和 [smoke 说明](../smoke/README.md)。
