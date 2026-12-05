# Login-Hall-NPC

为 [Login-Hall](https://github.com/XD1137/Login-Hall) 提供原生大厅 NPC。NPC 使用 Minecraft 1.21.9+ 的 Mannequin 实体，不创建假玩家连接，也不会作为玩家出现在 Tab 列表中。

## 功能

- 支持中文 NPC 名称。
- NPC 位置和名称持久化，重启大厅后自动恢复。
- 原生命令：创建、移除、列表、传送。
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
- `/npc list`：列出大厅 NPC。
- `/npc tp <名称|UUID>`：传送到 NPC 的创建位置。

## 数据

NPC 数据保存在 `plugins/Login-Hall-NPC/npcs.properties`。请勿在大厅运行时手动编辑该文件。

当前版本使用 Mannequin 默认外观；自定义皮肤和交互动作不属于首版范围。
