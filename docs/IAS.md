# Schismata：使用 IAS 登录其他正版账号

Minecraft Java **26.3 + Fabric** 安装原作者发布的 [IAS 9.0.8+26.3-fabric](https://modrinth.com/version/oS3Q4s88)，和 Schismata 一起放到当前 Minecraft 实例的 `mods/`。IAS 是单独的可选模组，没有打包到 Schismata JAR。不要安装另一份 Tandem。

1. 加载游戏后打开 **Ctrl+F6** 管理玩家，填入你有权限使用的多人服务器地址。
2. 点 **通过 IAS 添加微软账号**。游戏打开 IAS 自己的微软添加界面；保留 IAS 的加密选项，在它打开的微软页面由账号所有者登录并授权。不要把设备码、账号密码、Cookie 或 Token 发到聊天或粘贴给 Schismata。
3. 返回管理玩家后，点 `玩家名［微软／IAS］` 那一行。Schismata 让 IAS 刷新这一个微软档案，然后为这个玩家建立单独的正常 Java 连接。若账户在 IAS 中有本地保险库密码，游戏内只会为解锁 IAS 该档案提示；这不是微软账号密码。
4. 用 **Z／F6** 切换已连接的玩家。已添加的 IAS 账号会显示在这个列表；不需要在 IAS 的总账号界面把前台客户端全局切换成那个账号。

同一个在线服务器的不同玩家必须使用不同的、拥有 Minecraft Java 的正版账号，并符合服务器的登录与权限规则。离线昵称不会变成微软账号，也不能代替正常在线验证。若之前使用的账号令牌过期，重新点该 IAS 行或通过官方界面重新添加。IAS 缺失、禁用或版本不合时，原有离线与已登录启动器账号入口仍可用。

## 实现与边界

- [IAS 上游 9.0.8 发布](https://github.com/The-Fireplace-Minecraft-Mods/In-Game-Account-Switcher/releases/tag/9.0.8) 和 [固定版本 Add／保存路径](https://github.com/The-Fireplace-Minecraft-Mods/In-Game-Account-Switcher/blob/3217f4f30b4d75f32b5a6f76eb49aee2e8483fa7/src/main/java/ru/vidtu/ias/screen/AccountList.java)。
- IAS 自己处理微软认证、加密选项、凭据保存与刷新。Schismata 不另存访问令牌、不接收外部粘贴的令牌。它只在内存将刚登录的 Java `User` 绑定到目标连接。会话切换不会让后台握手借用当前前台账号。登录取消或返回旧画面后，不会临时注册另一条连接。
- 可无凭据验证：在没有已有账号缓存的运行配置中加载 IAS，打开 Ctrl+F6，点微软添加按钮，确认出现 IAS 的原生加密选择弹窗，然后取消。这个测试不等于微软账号登录成功；实际在线账号和线上服务器功能需要账号所有者手动授权验证。
