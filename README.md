# Login-Hall-NPC

为 [Login-Hall](https://github.com/XD1137/Login-Hall) 提供原生大厅 NPC。NPC 使用 Minecraft 1.21.9+ 的 Mannequin 实体，不创建假玩家连接，也不会作为玩家出现在 Tab 列表中。

## 功能

- 支持中文 NPC 名称。
- NPC 位置、名称、正版皮肤玩家名和 URL 皮肤持久化，重启后自动恢复。
- 支持正版 Minecraft 玩家名皮肤。
- 支持通过 PNG 图片 URL 设置自定义皮肤，MineSkin 负责生成 Minecraft 客户端可识别的签名纹理。
- 原生命令：创建、移除、列表、传送、设置皮肤、显示控制和基础动作姿态。
- 管理命令通过 NekoGate LobbyBridge 校验登录状态与 `loginhall.admintools` 权限。

## 构建

需要 JDK 25 和 Gradle 9.1：

```sh
gradle clean build
```

产物：`build/libs/Login-Hall-NPC.jar`

## 安装

将 JAR 放入 `plugins/Login-Hall/extensions/Login-Hall-NPC.jar`。

同时确保 NekoGate LobbyBridge 已安装并生成 `plugins/NekoGate/lobby-bridge.properties`。NPC 扩展默认从该路径读取桥接凭据；如果运行环境使用自定义路径，可通过 JVM 参数覆盖：

```text
-Dnekogate.lobbyBridge.config=/absolute/path/to/lobby-bridge.properties
```

该参数必须在启动 Login-Hall 所在的 Java 进程时设置。

## 命令

所有命令均要求执行者已登录 NekoGate，且拥有 `loginhall.admintools` 权限：

- `/npc create <名称>`：在执行者当前位置创建 NPC。
- `/npc remove <名称|UUID>`：移除 NPC。
- `/npc list`：列出大厅 NPC 和当前皮肤来源。
- `/npc tp <名称|UUID>`：传送到 NPC 的创建位置。
- `/npc skin <NPC名称> <正版玩家名>`：使用正版玩家皮肤。
- `/npc skin <NPC名称> url <PNG图片URL>`：使用 URL 图片设置自定义皮肤。
- `/npc skin <NPC名称> reset`：恢复默认 Steve 皮肤。
- `/npc display <NPC名称> <主标题|副标题>`：使用独立的 Text Display 实体显示多行说明，`|` 分隔行，最多 4 行。
- `/npc distance <NPC名称> <1-128>`：设置 NPC 可见距离，单位为方块，默认 64。
- `/npc permission <NPC名称> <权限节点|none>`：仅允许拥有指定 NekoGate 权限的玩家看到 NPC；`none` 表示所有玩家可见。
- `/npc rotate <NPC名称> <-180~180>`：调整 NPC 朝向。
- `/npc look <NPC名称> <on|off> [1-64格]`：开启或关闭自动注视附近玩家，默认注视距离 8 格。
- `/npc pose <NPC名称> <standing|sitting>`：切换站立或坐下姿态。
- `/npc wave <NPC名称>`：播放挥手动作。
- `/npc item <NPC名称> <物品ID|none>`：设置主手物品，例如 `minecraft:stick`；`none` 清空手持物品。

NPC 名称可包含空格；URL 模式中的 `url` 是固定关键字。图片 URL 必须是公网 HTTPS 地址，图片应为 Minecraft 标准皮肤 PNG（64×64，或旧版 64×32）。MineSkin 会校验图片并生成签名纹理，生成过程异步执行，不会阻塞大厅主线程。

### MineSkin API

URL 皮肤通过 MineSkin API 生成 Minecraft 官方客户端可识别的签名纹理。匿名请求受服务端限流；建议在大厅服务进程环境变量中设置 `MINESKIN_API_KEY`。不要把 API Key 写进仓库或公开配置文件。MineSkin 的 API Key 可在 https://account.mineskin.org/keys 获取。

## 数据

NPC 数据保存在 `plugins/Login-Hall-NPC/npcs.properties`。URL、生成后的纹理值和签名、多行说明、可见距离及可见权限都会持久化；多行说明由独立 Text Display 实体逐行渲染；自动注视、姿态和手持物品也会持久化；旧数据会自动兼容。权限检查通过异步缓存执行，不会在实体可见性判断中同步等待 LobbyBridge。请勿在大厅运行时手动编辑该文件。


## Build

Publish the Login-Hall SPI API 1.1.0 artifact to Maven local from the current `Login-Hall` checkout:

```sh
gradle -p ../Login-Hall publishToMavenLocal
```

Then build this extension:

```sh
gradle clean build
```

The extension compiles against `cn.mits:login-hall-api:1.1.0`; the parent Login-Hall classloader supplies the API at runtime, and the API classes are not bundled in this JAR.

