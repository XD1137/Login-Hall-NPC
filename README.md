# Login-Hall-NPC

为 [Login-Hall](https://github.com/XD1137/Login-Hall) 提供原生大厅 NPC。NPC 使用 Minecraft 1.21.9+ 的 Mannequin 实体，不创建假玩家连接，也不会作为玩家出现在 Tab 列表中。

## 功能

- 支持中文 NPC 名称。
- NPC 位置、名称和皮肤玩家名持久化，重启大厅后自动恢复。
- 可通过正版 Minecraft 玩家名设置 NPC 皮肤，由 Minecraft 客户端解析对应账号的皮肤资料。
- 原生命令：创建、移除、列表、传送、设置皮肤。
- 管理命令通过 NekoGate LobbyBridge 校验登录状态与 `loginhall.admintools` 权限。
- NPC 固定在创建位置，不需要额外的假玩家账号或客户端连接。

## 构建

需要 JDK 25 和 Gradle 9.1：

```sh
gradle clean build
```

产物：`build/libs/Login-Hall-NPC.jar`

## 安装

将 JAR 放入：

```
plugins/Login-Hall/extensions/Login-Hall-NPC.jar
```

同时确保 NekoGate LobbyBridge 已安装并生成：

```
plugins/NekoGate/lobby-bridge.properties
```

## 命令

所有命令均要求执行者已登录 NekoGate，且拥有 `loginhall.admintools` 权限：

- `/npc create <名称>`：在执行者当前位置创建 NPC，名称支持中文和空格。
- `/npc remove <名称|UUID>`：移除 NPC。
- `/npc list`：列出大厅 NPC 和当前皮肤账号。
- `/npc tp <名称|UUID>`：传送到 NPC 的创建位置。
- `/npc skin <NPC名称> <正版玩家名>`：将 NPC 皮肤设置为指定正版 Minecraft 玩家。
- `/npc skin <NPC名称> reset`：恢复默认 Steve 皮肤。

设置皮肤时，NPC 名称可包含空格，最后一个参数作为玩家名。皮肤通过 Mannequin 的部分玩家资料交由 Minecraft 客户端解析；不需要安装或修改现有玩家 Skin 插件。

## 数据

NPC 数据保存在 `plugins/Login-Hall-NPC/npcs.properties`。皮肤账号保存在每个 NPC 的 `skin` 字段。旧版本数据没有该字段时会自动使用 Steve，不需要手动迁移。请勿在大厅运行时手动编辑该文件。
