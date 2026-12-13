package cn.mits.loginhall.npc;

import cn.mits.loginhall.api.LobbyExtension;
import cn.mits.loginhall.api.LobbyExtensionContext;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.EntityPose;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.entity.metadata.other.ArmorStandMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.component.DataComponents;
import net.minestom.server.network.player.ResolvableProfile;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.SetPassengersPacket;
import net.minestom.server.network.packet.server.play.EntityRotationPacket;
import net.minestom.server.network.packet.server.play.EntityHeadLookPacket;
import net.minestom.server.network.packet.server.common.TransferPacket;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.player.PlayerEntityInteractEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;
import java.util.regex.Pattern;

public final class NpcExtension implements LobbyExtension {
    private static final String PREFIX = "[Login-Hall-NPC] ";
    private static final int MAX_NAME_LENGTH = 64;
    private static final String DEFAULT_SKIN = "Steve";
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private final Path dataFile = Path.of("plugins", "Login-Hall-NPC", "npcs.properties");
    private final BridgeClient bridge = new BridgeClient();
    private volatile LobbyExtensionContext lobbyContext;
    private final MineSkinClient mineSkin = new MineSkinClient();
    private final Map<UUID, String> pendingSkinUrls = new ConcurrentHashMap<>();
    private final Map<UUID, NpcRecord> records = new ConcurrentHashMap<>();
    private final Map<UUID, Entity> entities = new ConcurrentHashMap<>();
    private final Map<UUID, Entity> poseSeats = new ConcurrentHashMap<>();
    private final Map<UUID, List<Entity>> descriptionEntities = new ConcurrentHashMap<>();
    private final Map<UUID, Instance> entityInstances = new ConcurrentHashMap<>();
    private final Map<UUID, NpcActionSettings> actionSettings = new ConcurrentHashMap<>();
    private final Map<String, PermissionSnapshot> permissionCache = new ConcurrentHashMap<>();
    private final java.util.Set<String> pendingPermissionChecks = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> interactionCooldowns = new ConcurrentHashMap<>();
    private EventNode<Event> interactionNode;
    private Task permissionRefreshTask;
    private Task lookAtTask;
    private Instance lobbyInstance;
    private Command command;

    @Override
    public void onEnable(LobbyExtensionContext context) throws Exception {
        this.lobbyContext = context;
        onEnable();
    }

    @Override
    public void onEnable() throws Exception {
        LobbyApiCompatibility.verify();
        this.lobbyInstance = MinecraftServer.getInstanceManager().getInstances().stream()
                .filter(InstanceContainer.class::isInstance)
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "No Login-Hall InstanceContainer is registered; cannot spawn lobby NPCs."));
        load();
        this.records.values().forEach(this::spawn);
        this.interactionNode = EventNode.all("login-hall-npc-interactions");
        this.interactionNode.addListener(PlayerEntityInteractEvent.class, this::handleNpcInteract);
        MinecraftServer.getGlobalEventHandler().addChild(this.interactionNode);
        this.permissionRefreshTask = MinecraftServer.getSchedulerManager().buildTask(this::refreshPermissions).repeat(TaskSchedule.seconds(5)).schedule();
        this.lookAtTask = MinecraftServer.getSchedulerManager().buildTask(this::updateNpcLookTargets).repeat(TaskSchedule.tick(5)).schedule();
        this.command = createCommand();
        MinecraftServer.getCommandManager().register(this.command);
        System.out.println(PREFIX + "Loaded " + this.records.size()
                + " NPC(s); registered /npc management and interaction commands.");
    }

    @Override
    public void onDisable() {
        if (this.command != null) {
            var manager = MinecraftServer.getCommandManager();
            Command registered = manager.getCommand("npc");
            if (registered != null) manager.unregister(registered);
            this.command = null;
        }
        if (this.interactionNode != null) {
            MinecraftServer.getGlobalEventHandler().removeChild(this.interactionNode);
            this.interactionNode = null;
        }
        this.interactionCooldowns.clear();
        this.lobbyContext = null;
        this.poseSeats.values().forEach(Entity::remove);
        this.poseSeats.clear();
        this.entities.values().forEach(Entity::remove);
        this.descriptionEntities.values().forEach(list -> list.forEach(Entity::remove));
        this.entities.clear();
        this.descriptionEntities.clear();
        this.entityInstances.clear();
        this.pendingSkinUrls.clear();
        if (this.permissionRefreshTask != null) this.permissionRefreshTask.cancel();
        if (this.lookAtTask != null) this.lookAtTask.cancel();
        this.actionSettings.clear();
        this.permissionCache.clear();
        this.pendingPermissionChecks.clear();
    }

    private Command createCommand() {
        Command root = new Command("npc");
        var createName = ArgumentType.StringArray("name");
        var target = ArgumentType.StringArray("target");
        var skinArgs = ArgumentType.StringArray("args");

        root.setDefaultExecutor((sender, context) -> sender.sendMessage(Component.text(
                "用法：/npc create|remove|list|tp|skin|display|distance|permission|rotate|look|pose|wave|item|action|actionperm|cooldown ...")));

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            String name = String.join(" ", context.get(createName)).trim();
            if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
                player.sendMessage(Component.text("NPC 名称不能为空，且不能超过 " + MAX_NAME_LENGTH + " 个字符。"));
                return;
            }
            if (this.records.values().stream().anyMatch(record ->
                    record.name().equalsIgnoreCase(name))) {
                player.sendMessage(Component.text("已经存在同名 NPC，请先移除旧 NPC。"));
                return;
            }
            Instance instance = player.getInstance();
            UUID id = UUID.randomUUID();
            NpcRecord record = new NpcRecord(id, name, player.getPosition(), null, 64, null, DEFAULT_SKIN, null, null, null);
            this.records.put(id, record);
            spawn(record, instance);
            save();
            player.sendMessage(Component.text("已创建 NPC「" + name + "」，ID：" + shortId(id)));
        }, ArgumentType.Literal("create"), createName);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            String key = String.join(" ", context.get(target)).trim();
            NpcRecord record = find(key);
            if (record == null) {
                player.sendMessage(Component.text("找不到 NPC：「" + key + "」。"));
                return;
            }
            this.records.remove(record.id());
            this.pendingSkinUrls.remove(record.id());
            removeSittingSeat(record.id());
            Entity entity = this.entities.remove(record.id());
            if (entity != null) entity.remove();
            List<Entity> description = this.descriptionEntities.remove(record.id());
            if (description != null) description.forEach(Entity::remove);
            this.entityInstances.remove(record.id());
            this.actionSettings.remove(record.id());
            this.interactionCooldowns.keySet().removeIf(cooldownKey -> cooldownKey.startsWith(record.id() + "|"));
            save();
            player.sendMessage(Component.text("已移除 NPC「" + record.name() + "」。"));
        }, ArgumentType.Literal("remove"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            if (this.records.isEmpty()) {
                player.sendMessage(Component.text("大厅中还没有 NPC。"));
                return;
            }
            player.sendMessage(Component.text("大厅 NPC（" + this.records.size() + "）："));
            this.records.values().forEach(record -> player.sendMessage(Component.text(
                    "• " + record.name() + "  [皮肤：" + skinLabel(record) + "]  [" + shortId(record.id()) + "]")));
        }, ArgumentType.Literal("list"));

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            String key = String.join(" ", context.get(target)).trim();
            NpcRecord record = find(key);
            if (record == null) {
                player.sendMessage(Component.text("找不到 NPC：「" + key + "」。"));
                return;
            }
            player.teleport(record.position());
            player.sendMessage(Component.text("已传送到 NPC「" + record.name() + "」旁边。"));
        }, ArgumentType.Literal("tp"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            String[] args = context.get(skinArgs);
            if (args.length < 2) {
                player.sendMessage(Component.text("用法：/npc skin <NPC名称> <正版玩家名|reset> 或 /npc skin <NPC名称> url <PNG图片URL>"));
                return;
            }
            // Minestom's StringArray may group the NPC name and the "url" keyword
            // into one element when the URL is the final argument (e.g. ["关于 url", URL]).
            // Parse the trailing URL first, then remove the final standalone "url" token
            // from the preceding text so Chinese and multi-word NPC names remain intact.
            String joinedArgs = String.join(" ", args).trim();
            int urlSeparator = joinedArgs.toLowerCase(java.util.Locale.ROOT).lastIndexOf(" url ");
            if (urlSeparator > 0 && args[args.length - 1].matches("https?://\\S+")) {
                String key = joinedArgs.substring(0, urlSeparator).trim();
                String url = args[args.length - 1];
                NpcRecord record = find(key);
                if (record == null) {
                    player.sendMessage(Component.text("找不到 NPC：「" + key + "」。"));
                    return;
                }
                try {
                    MineSkinClient.validateSkinUrl(url);
                } catch (IllegalArgumentException error) {
                    player.sendMessage(Component.text("皮肤 URL 无效：" + error.getMessage()));
                    return;
                }
                this.pendingSkinUrls.put(record.id(), url);
                player.sendMessage(Component.text("正在通过 MineSkin 生成皮肤纹理，请稍候……"));
                this.mineSkin.generate(url).whenComplete((skin, error) ->
                        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                            if (!this.pendingSkinUrls.remove(record.id(), url)) return;
                            NpcRecord current = this.records.get(record.id());
                            if (current == null) return;
                            if (error != null) {
                                player.sendMessage(Component.text("皮肤生成失败：" + MineSkinClient.rootMessage(error)));
                                return;
                            }
                            NpcRecord updated = new NpcRecord(record.id(), record.name(), record.position(), record.description(), record.viewDistance(), record.permission(),
                                    record.skinUsername(), url, skin.value(), skin.signature());
                            this.records.put(record.id(), updated);
                            Entity entity = this.entities.get(record.id());
                            if (entity != null) {
                                ((MannequinMeta) entity.getEntityMeta()).setProfile(textureProfile(skin.value(), skin.signature()));
                            }
                            save();
                            if (player.isOnline()) player.sendMessage(Component.text(
                                    "已将 NPC「" + record.name() + "」设置为 URL 自定义皮肤。"));
                        }));
                return;
            }

            String skinUsername = args[args.length - 1];
            String key = String.join(" ", java.util.Arrays.copyOf(args, args.length - 1)).trim();
            NpcRecord record = find(key);
            if (record == null) {
                player.sendMessage(Component.text("找不到 NPC：「" + key + "」。"));
                return;
            }
            if (skinUsername.equalsIgnoreCase("reset")) {
                skinUsername = DEFAULT_SKIN;
            } else if (!PLAYER_NAME.matcher(skinUsername).matches()) {
                player.sendMessage(Component.text("正版 Minecraft 玩家名格式无效（只能包含 3-16 位字母、数字和下划线）。"));
                return;
            }

            this.pendingSkinUrls.remove(record.id());
            NpcRecord updated = new NpcRecord(record.id(), record.name(), record.position(), record.description(), record.viewDistance(), record.permission(),
                    skinUsername, null, null, null);
            this.records.put(record.id(), updated);
            Entity entity = this.entities.get(record.id());
            if (entity != null) {
                ((MannequinMeta) entity.getEntityMeta()).setProfile(profile(skinUsername));
            }
            save();
            player.sendMessage(Component.text("已将 NPC「" + record.name() + "」的皮肤设置为 " + skinUsername
                    + "。"));
        }, ArgumentType.Literal("skin"), skinArgs);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc display <NPC名称> <主标题|副标题>")); return; }
            String description = setting.value().replace('|', '\n').trim();
            if (description.length() > 256 || description.lines().count() > 4) { player.sendMessage(Component.text("显示文字最多 256 个字符、4 行。")); return; }
            NpcRecord old = setting.record();
            NpcRecord updated = new NpcRecord(old.id(), old.name(), old.position(), description, old.viewDistance(), old.permission(), old.skinUsername(), old.skinUrl(), old.textureValue(), old.textureSignature());
            this.records.put(old.id(), updated);
            refreshEntityDisplay(updated);
            save();
            player.sendMessage(Component.text("已更新 NPC「" + old.name() + "」的多行显示文字。"));
        }, ArgumentType.Literal("display"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc distance <NPC名称> <1-128>")); return; }
            double distance;
            try { distance = Double.parseDouble(setting.value()); } catch (NumberFormatException error) { player.sendMessage(Component.text("显示距离必须是 1 到 128 之间的数字。")); return; }
            if (!Double.isFinite(distance) || distance < 1 || distance > 128) { player.sendMessage(Component.text("显示距离必须是 1 到 128 之间的数字。")); return; }
            NpcRecord old = setting.record();
            NpcRecord updated = new NpcRecord(old.id(), old.name(), old.position(), old.description(), distance, old.permission(), old.skinUsername(), old.skinUrl(), old.textureValue(), old.textureSignature());
            this.records.put(old.id(), updated);
            applyViewableRule(updated);
            save();
            player.sendMessage(Component.text("已将 NPC「" + old.name() + "」的显示距离设置为 " + distance + " 格。"));
        }, ArgumentType.Literal("distance"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc permission <NPC名称> <权限节点|none>")); return; }
            String permission = setting.value().equalsIgnoreCase("none") ? null : setting.value();
            if (permission != null && !permission.matches("[A-Za-z0-9._-]{1,128}")) { player.sendMessage(Component.text("权限节点格式无效。")); return; }
            NpcRecord old = setting.record();
            NpcRecord updated = new NpcRecord(old.id(), old.name(), old.position(), old.description(), old.viewDistance(), permission, old.skinUsername(), old.skinUrl(), old.textureValue(), old.textureSignature());
            this.records.put(old.id(), updated);
            applyViewableRule(updated);
            refreshPermissions();
            save();
            player.sendMessage(Component.text(permission == null ? "已将 NPC「" + old.name() + "」设为所有玩家可见。" : "已将 NPC「" + old.name() + "」的可见权限设置为 " + permission + "。"));
        }, ArgumentType.Literal("permission"), target);
        registerActionCommands(root, target);
        return root;
    }

    private void registerActionCommands(Command root, net.minestom.server.command.builder.arguments.ArgumentStringArray target) {
        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc rotate <NPC名称> <-180~180>")); return; }
            float yaw;
            try { yaw = Float.parseFloat(setting.value()); }
            catch (NumberFormatException error) { player.sendMessage(Component.text("朝向必须是 -180 到 180 之间的数字。")); return; }
            if (!Float.isFinite(yaw) || yaw < -180 || yaw > 180) { player.sendMessage(Component.text("朝向必须是 -180 到 180 之间的数字。")); return; }
            NpcRecord old = setting.record();
            Pos position = new Pos(old.position().x(), old.position().y(), old.position().z(), yaw, old.position().pitch());
            NpcRecord updated = new NpcRecord(old.id(), old.name(), position, old.description(), old.viewDistance(), old.permission(), old.skinUsername(), old.skinUrl(), old.textureValue(), old.textureSignature());
            this.records.put(old.id(), updated);
            Entity entity = this.entities.get(old.id());
            if (entity != null) entity.setView(yaw, position.pitch());
            save();
            player.sendMessage(Component.text("已调整 NPC「" + old.name() + "」的朝向。"));
        }, ArgumentType.Literal("rotate"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc look <NPC名称> <on|off> [1-64格]")); return; }
            String[] args = setting.value().split("\\s+", 2);
            boolean enabled = args[0].equalsIgnoreCase("on");
            if (!enabled && !args[0].equalsIgnoreCase("off")) { player.sendMessage(Component.text("请使用 on 或 off。")); return; }
            NpcActionSettings old = this.actionSettings.getOrDefault(setting.record().id(), NpcActionSettings.DEFAULT);
            double range = old.lookRange();
            if (args.length > 1) {
                try { range = Double.parseDouble(args[1]); }
                catch (NumberFormatException error) { player.sendMessage(Component.text("注视距离必须是 1 到 64 格。")); return; }
            }
            if (!Double.isFinite(range) || range < 1 || range > 64) { player.sendMessage(Component.text("注视距离必须是 1 到 64 格。")); return; }
            NpcActionSettings updated = new NpcActionSettings(enabled, range, old.pose(), old.heldItem(), old.interactionType(), old.interactionValue(), old.interactionPermission(), old.cooldownSeconds());
            this.actionSettings.put(setting.record().id(), updated);
            save();
            player.sendMessage(Component.text(enabled ? "已开启 NPC「" + setting.record().name() + "」自动注视玩家。" : "已关闭 NPC「" + setting.record().name() + "」自动注视。"));
        }, ArgumentType.Literal("look"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc pose <NPC名称> <standing|sitting>")); return; }
            String pose = setting.value().toLowerCase(java.util.Locale.ROOT);
            if (pose.equals("sit")) pose = "sitting";
            if (pose.equals("stand")) pose = "standing";
            if (!pose.equals("standing") && !pose.equals("sitting")) { player.sendMessage(Component.text("姿态仅支持 standing 或 sitting。")); return; }
            NpcActionSettings old = this.actionSettings.getOrDefault(setting.record().id(), NpcActionSettings.DEFAULT);
            NpcActionSettings updated = new NpcActionSettings(old.lookAtPlayers(), old.lookRange(), pose, old.heldItem(), old.interactionType(), old.interactionValue(), old.interactionPermission(), old.cooldownSeconds());
            this.actionSettings.put(setting.record().id(), updated);
            applyActionSettings(setting.record().id(), updated);
            save();
            player.sendMessage(Component.text("已将 NPC「" + setting.record().name() + "」设置为 " + pose + " 姿态。"));
        }, ArgumentType.Literal("pose"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc item <NPC名称> <物品ID|none>")); return; }
            String itemId = setting.value().equalsIgnoreCase("none") ? "minecraft:air" : setting.value().toLowerCase(java.util.Locale.ROOT);
            if (!itemId.contains(":")) itemId = "minecraft:" + itemId;
            Material material = Material.fromKey(itemId);
            if (material == null) { player.sendMessage(Component.text("找不到物品：「" + itemId + "」。请使用 minecraft:stick 这样的物品 ID。")); return; }
            NpcActionSettings old = this.actionSettings.getOrDefault(setting.record().id(), NpcActionSettings.DEFAULT);
            NpcActionSettings updated = new NpcActionSettings(old.lookAtPlayers(), old.lookRange(), old.pose(), itemId, old.interactionType(), old.interactionValue(), old.interactionPermission(), old.cooldownSeconds());
            this.actionSettings.put(setting.record().id(), updated);
            applyActionSettings(setting.record().id(), updated);
            save();
            player.sendMessage(Component.text(itemId.equals("minecraft:air") ? "已清空 NPC 手持物品。" : "已设置 NPC「" + setting.record().name() + "」手持 " + itemId + "。"));
        }, ArgumentType.Literal("item"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc action <NPC名称> <none|message|command|transfer|start> [内容]")); return; }
            String raw = setting.value();
            int separator = raw.indexOf(' ');
            String type = (separator < 0 ? raw : raw.substring(0, separator)).toLowerCase(java.util.Locale.ROOT);
            String value = separator < 0 ? "" : raw.substring(separator + 1).trim();
            if (!java.util.Set.of("none", "message", "command", "transfer", "start").contains(type)) {
                player.sendMessage(Component.text("动作类型仅支持 none、message、command、transfer 或 start。")); return;
            }
            if (java.util.Set.of("message", "command", "transfer").contains(type) && value.isBlank()) {
                player.sendMessage(Component.text("该动作类型需要填写内容。")); return;
            }
            if (type.equals("none") || type.equals("start")) value = "";
            if (type.equals("message") && value.length() > 256) { player.sendMessage(Component.text("对话内容最多 256 个字符。")); return; }
            if (type.equals("command")) {
                if (value.startsWith("/")) value = value.substring(1);
                if (value.isBlank() || value.length() > 256) { player.sendMessage(Component.text("命令长度必须为 1 到 256 个字符。")); return; }
            }
            if (type.equals("transfer") && !NpcInteractionTargets.validTransferTarget(value)) { player.sendMessage(Component.text("服务器地址格式无效，请使用 host:port，端口范围 1-65535。")); return; }
            NpcActionSettings old = this.actionSettings.getOrDefault(setting.record().id(), NpcActionSettings.DEFAULT);
            NpcActionSettings updated = new NpcActionSettings(old.lookAtPlayers(), old.lookRange(), old.pose(), old.heldItem(), type, value, old.interactionPermission(), old.cooldownSeconds());
            this.actionSettings.put(setting.record().id(), updated);
            save();
            player.sendMessage(Component.text("已设置 NPC「" + setting.record().name() + "」的右键动作：" + type + "。"));
        }, ArgumentType.Literal("action"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc actionperm <NPC名称> <权限节点|none>")); return; }
            String permission = setting.value().equalsIgnoreCase("none") ? null : setting.value();
            if (permission != null && !permission.matches("[A-Za-z0-9._-]{1,128}")) { player.sendMessage(Component.text("权限节点格式无效。")); return; }
            NpcActionSettings old = this.actionSettings.getOrDefault(setting.record().id(), NpcActionSettings.DEFAULT);
            this.actionSettings.put(setting.record().id(), new NpcActionSettings(old.lookAtPlayers(), old.lookRange(), old.pose(), old.heldItem(), old.interactionType(), old.interactionValue(), permission, old.cooldownSeconds()));
            refreshPermissions();
            save();
            player.sendMessage(Component.text(permission == null ? "已取消 NPC「" + setting.record().name() + "」的交互权限限制。" : "已设置 NPC「" + setting.record().name() + "」的交互权限：" + permission));
        }, ArgumentType.Literal("actionperm"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            NpcSetting setting = findSetting(String.join(" ", context.get(target)).trim());
            if (setting == null) { player.sendMessage(Component.text("用法：/npc cooldown <NPC名称> <0-3600秒>")); return; }
            long seconds;
            try { seconds = Long.parseLong(setting.value()); } catch (NumberFormatException error) { player.sendMessage(Component.text("冷却时间必须是 0 到 3600 秒。")); return; }
            if (seconds < 0 || seconds > 3600) { player.sendMessage(Component.text("冷却时间必须是 0 到 3600 秒。")); return; }
            NpcActionSettings old = this.actionSettings.getOrDefault(setting.record().id(), NpcActionSettings.DEFAULT);
            this.actionSettings.put(setting.record().id(), new NpcActionSettings(old.lookAtPlayers(), old.lookRange(), old.pose(), old.heldItem(), old.interactionType(), old.interactionValue(), old.interactionPermission(), seconds));
            this.interactionCooldowns.keySet().removeIf(key -> key.startsWith(setting.record().id() + "|"));
            save();
            player.sendMessage(Component.text("已将 NPC「" + setting.record().name() + "」的交互冷却设置为 " + seconds + " 秒。"));
        }, ArgumentType.Literal("cooldown"), target);

        root.addSyntax((sender, context) -> {
            Player player = requireAuthorized(sender);
            if (player == null) return;
            String key = String.join(" ", context.get(target)).trim();
            NpcRecord record = find(key);
            if (record == null) { player.sendMessage(Component.text("找不到 NPC：「" + key + "」。")); return; }
            Entity entity = this.entities.get(record.id());
            if (!(entity instanceof LivingEntity living)) { player.sendMessage(Component.text("NPC 尚未就绪。")); return; }
            living.swingMainHand();
            player.sendMessage(Component.text("已让 NPC「" + record.name() + "」挥手。"));
        }, ArgumentType.Literal("wave"), target);
    }

    private void handleNpcInteract(PlayerEntityInteractEvent event) {
        Entity target = event.getTarget();
        Map.Entry<UUID, Entity> matched = this.entities.entrySet().stream()
                .filter(entry -> entry.getValue() == target).findFirst().orElse(null);
        if (matched == null) return;
        NpcRecord record = this.records.get(matched.getKey());
        if (record == null) return;
        Player player = event.getPlayer();
        if (!player.isOnline() || player.getInstance() != target.getInstance()
                || target.getDistanceSquared(player) > 36.0) return;
        NpcActionSettings settings = this.actionSettings.getOrDefault(record.id(), NpcActionSettings.DEFAULT);
        if (settings.interactionType().equals("none")) return;
        if (settings.interactionPermission() != null) {
            PermissionSnapshot permission = this.permissionCache.get(player.getUuid() + "|" + settings.interactionPermission());
            if (permission == null || System.currentTimeMillis() - permission.checkedAt() >= 15_000) {
                player.sendMessage(Component.text("正在验证交互权限，请稍后再试。"));
                return;
            }
            if (!permission.allowed()) return;
        }
        String cooldownKey = record.id() + "|" + player.getUuid();
        long now = System.nanoTime();
        long cooldownNanos = settings.cooldownSeconds() * 1_000_000_000L;
        Long previous = this.interactionCooldowns.get(cooldownKey);
        if (cooldownNanos > 0 && previous != null && now - previous < cooldownNanos) return;
        if (cooldownNanos > 0) this.interactionCooldowns.put(cooldownKey, now);
        String message = settings.interactionValue().replace("{player}", player.getUsername())
                .replace("{npc}", record.name());
        switch (settings.interactionType()) {
            case "message" -> player.sendMessage(Component.text(message));
            case "command" -> {
                String command = settings.interactionValue().replace("{player}", player.getUsername())
                        .replace("{npc}", quoteCommandArgument(record.name()));
                MinecraftServer.getCommandManager().executeServerCommand(command);
            }
            case "start" -> {
                LobbyExtensionContext context = this.lobbyContext;
                if (context == null || !context.transferToGame(player.getUuid())) {
                    player.sendMessage(Component.text("无法启动转服：当前玩家没有可用的大厅代理连接。"));
                }
            }
            case "transfer" -> {
                String targetAddress = settings.interactionValue();
                int separator = targetAddress.lastIndexOf(':');
                String host = targetAddress.substring(0, separator);
                if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
                int port = Integer.parseInt(targetAddress.substring(separator + 1));
                player.sendPacket(new TransferPacket(host, port));
            }
            default -> { }
        }
    }

    private static String quoteCommandArgument(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private void applyActionSettings(UUID id, NpcActionSettings settings) {
        Entity entity = this.entities.get(id);
        if (!(entity instanceof LivingEntity living)) return;

        // The vanilla player renderer derives its seated model from the passenger
        // relationship, not from EntityPose.SITTING alone. Use an invisible marker
        // armor stand as a seat so Mannequin NPCs visibly sit on the client.
        if (settings.pose().equals("sitting")) {
            // Keep the mannequin standing until its seat/passenger relationship
            // exists. Minestom suppresses unchanged metadata values, so setting
            // SITTING before spawn would make the later SITTING update a no-op
            // and the client would never refresh its seated model.
            living.setPose(living.getInstance() == null
                    ? EntityPose.STANDING : EntityPose.SITTING);
            ensureSittingSeat(id);
        } else {
            removeSittingSeat(id);
            living.setPose(EntityPose.STANDING);
        }

        Material material = Material.fromKey(settings.heldItem());
        living.setEquipment(EquipmentSlot.MAIN_HAND, material == null ? ItemStack.AIR : ItemStack.of(material));
    }

    private void ensureSittingSeat(UUID id) {
        Entity mannequin = this.entities.get(id);
        if (mannequin == null || mannequin.getInstance() == null || this.poseSeats.containsKey(id)) return;

        Entity seat = new SittingSeat();
        ArmorStandMeta meta = (ArmorStandMeta) seat.getEntityMeta();
        meta.setMarker(true);
        seat.setInvisible(true);
        seat.setNoGravity(true);
        seat.setHasPhysics(false);
        this.poseSeats.put(id, seat);

        seat.setInstance(mannequin.getInstance(), mannequin.getPosition()).whenComplete((ignored, error) -> {
            if (error != null) {
                this.poseSeats.remove(id, seat);
                System.err.println(PREFIX + "Failed to create sitting seat for NPC " + id + ": " + error);
                return;
            }
            NpcActionSettings current = this.actionSettings.getOrDefault(id, NpcActionSettings.DEFAULT);
            if (this.poseSeats.get(id) != seat || this.entities.get(id) != mannequin
                    || !current.pose().equals("sitting")) {
                this.poseSeats.remove(id, seat);
                seat.remove();
                return;
            }
            seat.addPassenger(mannequin);
            mannequin.setPose(EntityPose.SITTING);

            // Reassert the passenger relationship after the next metadata cycle.
            // This avoids the initial spawn packet sequence leaving the mannequin
            // visually standing until /npc pose is executed again.
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                NpcActionSettings latest = this.actionSettings.getOrDefault(id, NpcActionSettings.DEFAULT);
                if (this.poseSeats.get(id) != seat || this.entities.get(id) != mannequin
                        || !latest.pose().equals("sitting")
                        || seat.getInstance() != mannequin.getInstance()) return;
                if (mannequin.getVehicle() != seat) seat.addPassenger(mannequin);
                mannequin.setPose(EntityPose.SITTING);
            });
        });
    }

    private void removeSittingSeat(UUID id) {
        Entity seat = this.poseSeats.remove(id);
        Entity mannequin = this.entities.get(id);
        if (seat != null) {
            if (mannequin != null && seat.getInstance() != null && mannequin.getVehicle() == seat) {
                seat.removePassenger(mannequin);
            }
            seat.remove();
        }
        if (mannequin != null) {
            mannequin.setPose(EntityPose.STANDING);
            NpcRecord record = this.records.get(id);
            if (record != null && mannequin.getInstance() != null) {
                mannequin.teleport(record.position());
            }
        }
    }

    private void updateNpcLookTargets() {
        List<Player> players = MinecraftServer.getConnectionManager().getOnlinePlayers().stream()
                .filter(Player::isOnline).toList();
        for (var entry : this.actionSettings.entrySet()) {
            NpcActionSettings settings = entry.getValue();
            if (!settings.lookAtPlayers()) continue;
            Entity entity = this.entities.get(entry.getKey());
            if (entity == null) continue;
            Player nearest = null;
            double nearestDistance = settings.lookRange() * settings.lookRange();
            for (Player candidate : players) {
                if (candidate.getInstance() != entity.getInstance()) continue;
                double distance = entity.getDistanceSquared(candidate);
                if (distance <= nearestDistance) {
                    nearestDistance = distance;
                    nearest = candidate;
                }
            }
            if (nearest == null) continue;
            // A mounted mannequin's server-side position includes Minestom's passenger
            // offset. The seat remains at the NPC's configured anchor, so use it as
            // the sitting model's visual origin when calculating the look direction.
            Entity seat = this.poseSeats.get(entry.getKey());
            boolean sittingPassenger = seat != null && entity.getVehicle() == seat;
            Pos lookOrigin = sittingPassenger ? seat.getPosition() : entity.getPosition();

            double dx = nearest.getPosition().x() - lookOrigin.x();
            double dz = nearest.getPosition().z() - lookOrigin.z();
            double horizontalDistance = Math.hypot(dx, dz);

            // Aim from the rendered model's eye line to the player's eyes. Do not
            // include the passenger offset in the sitting mannequin's eye origin.
            double sourceEyeY = lookOrigin.y()
                    + (sittingPassenger ? SittingMannequin.SITTING_EYE_HEIGHT : entity.getEyeHeight());
            double targetEyeY = nearest.getPosition().y() + nearest.getEyeHeight();
            double dy = targetEyeY - sourceEyeY;

            // Minecraft pitch is negative when looking up and positive when looking down.
            float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontalDistance));
            pitch = Math.max(-90.0f, Math.min(90.0f, pitch));

            float yaw = lookOrigin.yaw();
            if (horizontalDistance > 1.0E-6) {
                yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            }

            // Minestom derives a passenger's rotation from its vehicle when the
            // vehicle position is refreshed. Keep both rotations aligned so the
            // sitting mannequin does not snap back to the seat's stale rotation.
            if (sittingPassenger) {
                seat.setView(yaw, pitch);
                entity.setView(yaw, pitch);
                synchronizeSittingLook(entity);
            } else {
                entity.setView(yaw, pitch);
            }
        }
    }

    /**
     * Passenger position updates in Minestom can reset a passenger's head rotation
     * to the vehicle yaw. Re-send the mannequin's final body and head rotations
     * after updating both entities so sitting NPCs keep looking at the target.
     */
    private static void synchronizeSittingLook(Entity mannequin) {
        Pos position = mannequin.getPosition();
        EntityRotationPacket bodyRotation = new EntityRotationPacket(
                mannequin.getEntityId(), position.yaw(), position.pitch(), mannequin.isOnGround());
        EntityHeadLookPacket headRotation = new EntityHeadLookPacket(
                mannequin.getEntityId(), mannequin.getHeadRotation());
        for (Player viewer : mannequin.getViewers()) {
            viewer.sendPacket(bodyRotation);
            viewer.sendPacket(headRotation);
        }
    }

    private Player requireAuthorized(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("此命令只能由玩家执行。"));
            return null;
        }
        if (!this.bridge.isAuthorized(player.getUsername())) {
            player.sendMessage(Component.text("你需要先登录 NekoGate，并拥有 OP 权限才能管理 NPC。"));
            return null;
        }
        return player;
    }

    private NpcRecord find(String key) {
        if (key == null || key.isBlank()) return null;
        try {
            UUID id = UUID.fromString(key);
            return this.records.get(id);
        } catch (IllegalArgumentException ignored) {
            List<NpcRecord> matches = this.records.values().stream()
                    .filter(record -> record.name().equalsIgnoreCase(key))
                    .toList();
            return matches.size() == 1 ? matches.getFirst() : null;
        }
    }

    private void spawn(NpcRecord record) {
        spawn(record, this.lobbyInstance);
    }

    private void spawn(NpcRecord record, Instance instance) {
        LivingEntity mannequin = new SittingMannequin();
        MannequinMeta meta = (MannequinMeta) mannequin.getEntityMeta();
        meta.setProfile(record.skinUrl() != null && record.textureValue() != null
                ? textureProfile(record.textureValue(), record.textureSignature()) : profile(record.skinUsername()));
        meta.setCustomNameVisible(true);
        meta.setImmovable(true);
        // Multiline text is rendered by separate Text Display entities.
        meta.setDescription(null);
        mannequin.set(DataComponents.CUSTOM_NAME, Component.text(record.name()));
        mannequin.setNoGravity(true);
        if (record.skinUrl() != null && record.textureValue() == null) {
            this.mineSkin.generate(record.skinUrl()).whenComplete((skin, error) ->
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        if (error != null) {
                            System.err.println(PREFIX + "Could not restore URL skin for " + record.name() + ": " + MineSkinClient.rootMessage(error));
                            return;
                        }
                        NpcRecord current = this.records.get(record.id());
                        if (current == null || !record.skinUrl().equals(current.skinUrl())) return;
                        NpcRecord updated = new NpcRecord(record.id(), record.name(), record.position(), record.description(), record.viewDistance(), record.permission(),
                                record.skinUsername(), record.skinUrl(), skin.value(), skin.signature());
                        this.records.put(record.id(), updated);
                        ((MannequinMeta) mannequin.getEntityMeta()).setProfile(textureProfile(skin.value(), skin.signature()));
                        save();
                    }));
        }
        this.entities.put(record.id(), mannequin);
        this.entityInstances.put(record.id(), instance);
        applyActionSettings(record.id(), this.actionSettings.getOrDefault(record.id(), NpcActionSettings.DEFAULT));
        applyViewableRule(record);
        mannequin.setInstance(instance, record.position()).whenComplete((ignored, error) -> {
            if (error != null) {
                this.entities.remove(record.id(), mannequin);
                this.entityInstances.remove(record.id(), instance);
                System.err.println(PREFIX + "Failed to spawn NPC " + record.name() + ": " + error);
                return;
            }
            // Entity spawning and the first metadata update are asynchronous. Wait
            // until the mannequin has been tracked for a couple of ticks before
            // creating its optional sitting seat and applying the saved pose.
            MinecraftServer.getSchedulerManager().scheduleNextTick(() ->
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        NpcRecord current = this.records.get(record.id());
                        if (current == null || this.entities.get(record.id()) != mannequin
                                || mannequin.getInstance() != instance) return;
                        applyActionSettings(record.id(),
                                this.actionSettings.getOrDefault(record.id(), NpcActionSettings.DEFAULT));
                        createDescriptionDisplays(current, instance);
                    }));
        });
    }

    private static ResolvableProfile profile(String username) {
        // A partial profile asks the Minecraft client to resolve the official account skin.
        return new ResolvableProfile(new ResolvableProfile.Partial(username, null, List.of()));
    }

    private static ResolvableProfile textureProfile(String value, String signature) {
        return new ResolvableProfile(new ResolvableProfile.Partial(null, null,
                List.of(new GameProfile.Property("textures", value, signature))));
    }

    private static String skinLabel(NpcRecord record) {
        return record.skinUrl() == null ? record.skinUsername() : "URL 自定义";
    }

    private void load() throws IOException {
        this.records.clear();
        if (!Files.exists(this.dataFile)) return;
        Properties properties = new Properties();
        try (var input = Files.newInputStream(this.dataFile)) {
            properties.load(input);
        }
        Map<UUID, Map<String, String>> entries = new LinkedHashMap<>();
        for (String key : properties.stringPropertyNames()) {
            if (!key.startsWith("npc.")) continue;
            String rest = key.substring(4);
            int separator = rest.indexOf('.');
            if (separator <= 0) continue;
            try {
                UUID id = UUID.fromString(rest.substring(0, separator));
                entries.computeIfAbsent(id, ignored -> new LinkedHashMap<>())
                        .put(rest.substring(separator + 1), properties.getProperty(key));
            } catch (IllegalArgumentException ignored) {
                System.err.println(PREFIX + "Ignoring invalid NPC UUID in " + key);
            }
        }
        for (var entry : entries.entrySet()) {
            Map<String, String> value = entry.getValue();
            try {
                String name = value.get("name");
                double x = Double.parseDouble(value.get("x"));
                double y = Double.parseDouble(value.get("y"));
                double z = Double.parseDouble(value.get("z"));
                float yaw = Float.parseFloat(value.get("yaw"));
                float pitch = Float.parseFloat(value.get("pitch"));
                String description = value.get("description");
                double viewDistance = Double.parseDouble(value.getOrDefault("viewDistance", "64"));
                if (!Double.isFinite(viewDistance) || viewDistance < 1 || viewDistance > 128) viewDistance = 64;
                String permission = value.get("permission");
                if (permission != null && !permission.matches("[A-Za-z0-9._-]{1,128}")) permission = null;
                String skinUsername = value.getOrDefault("skin", DEFAULT_SKIN);
                if (!PLAYER_NAME.matcher(skinUsername).matches()) skinUsername = DEFAULT_SKIN;
                String skinUrl = value.get("skinUrl");
                String textureValue = value.get("textureValue");
                String textureSignature = value.get("textureSignature");
                if (skinUrl != null) MineSkinClient.validateSkinUrl(skinUrl);
                if (textureValue == null || textureSignature == null) { textureValue = null; textureSignature = null; }
                if (name == null || name.isBlank() || !Double.isFinite(x) || !Double.isFinite(y)
                        || !Double.isFinite(z) || !Float.isFinite(yaw) || !Float.isFinite(pitch)) continue;
                this.records.put(entry.getKey(), new NpcRecord(entry.getKey(), name,
                        new Pos(x, y, z, yaw, pitch), description, viewDistance, permission,
                        skinUsername, skinUrl, textureValue, textureSignature));
                boolean lookAtPlayers = Boolean.parseBoolean(value.getOrDefault("lookAtPlayers", "false"));
                double lookRange = Double.parseDouble(value.getOrDefault("lookRange", "8"));
                if (!Double.isFinite(lookRange) || lookRange < 1 || lookRange > 64) lookRange = 8;
                String pose = value.getOrDefault("pose", "standing").toLowerCase(java.util.Locale.ROOT);
                if (!pose.equals("standing") && !pose.equals("sitting")) pose = "standing";
                String heldItem = value.getOrDefault("heldItem", "minecraft:air");
                if (Material.fromKey(heldItem) == null) heldItem = "minecraft:air";
                String interactionType = value.getOrDefault("interactionType", "none").toLowerCase(java.util.Locale.ROOT);
                if (!java.util.Set.of("none", "message", "command", "transfer", "start").contains(interactionType)) interactionType = "none";
                String interactionValue = value.getOrDefault("interactionValue", "");
                if ((java.util.Set.of("none", "start").contains(interactionType) && !interactionValue.isEmpty())
                        || (java.util.Set.of("message", "command", "transfer").contains(interactionType) && interactionValue.isBlank())
                        || interactionValue.length() > 256
                        || (interactionType.equals("transfer") && !NpcInteractionTargets.validTransferTarget(interactionValue))) {
                    interactionType = "none";
                    interactionValue = "";
                }
                String interactionPermission = value.get("interactionPermission");
                if (interactionPermission != null && !interactionPermission.matches("[A-Za-z0-9._-]{1,128}")) interactionPermission = null;
                long cooldownSeconds;
                try { cooldownSeconds = Long.parseLong(value.getOrDefault("cooldownSeconds", "0")); } catch (NumberFormatException error) { cooldownSeconds = 0; }
                if (cooldownSeconds < 0 || cooldownSeconds > 3600) cooldownSeconds = 0;
                this.actionSettings.put(entry.getKey(), new NpcActionSettings(lookAtPlayers, lookRange, pose, heldItem, interactionType, interactionValue, interactionPermission, cooldownSeconds));
            } catch (RuntimeException error) {
                System.err.println(PREFIX + "Ignoring malformed NPC " + entry.getKey() + ": " + error.getMessage());
            }
        }
    }

    private void save() {
        Properties properties = new Properties();
        this.records.values().forEach(record -> {
            String prefix = "npc." + record.id() + ".";
            properties.setProperty(prefix + "name", record.name());
            properties.setProperty(prefix + "x", Double.toString(record.position().x()));
            properties.setProperty(prefix + "y", Double.toString(record.position().y()));
            properties.setProperty(prefix + "z", Double.toString(record.position().z()));
            properties.setProperty(prefix + "yaw", Float.toString(record.position().yaw()));
            properties.setProperty(prefix + "pitch", Float.toString(record.position().pitch()));
            if (record.description() != null) properties.setProperty(prefix + "description", record.description());
            properties.setProperty(prefix + "viewDistance", Double.toString(record.viewDistance()));
            if (record.permission() != null) properties.setProperty(prefix + "permission", record.permission());
            properties.setProperty(prefix + "skin", record.skinUsername());
            if (record.skinUrl() != null) properties.setProperty(prefix + "skinUrl", record.skinUrl());
            if (record.textureValue() != null) properties.setProperty(prefix + "textureValue", record.textureValue());
            if (record.textureSignature() != null) properties.setProperty(prefix + "textureSignature", record.textureSignature());
            NpcActionSettings actions = this.actionSettings.getOrDefault(record.id(), NpcActionSettings.DEFAULT);
            properties.setProperty(prefix + "lookAtPlayers", Boolean.toString(actions.lookAtPlayers()));
            properties.setProperty(prefix + "lookRange", Double.toString(actions.lookRange()));
            properties.setProperty(prefix + "pose", actions.pose());
            properties.setProperty(prefix + "heldItem", actions.heldItem());
            properties.setProperty(prefix + "interactionType", actions.interactionType());
            properties.setProperty(prefix + "interactionValue", actions.interactionValue());
            if (actions.interactionPermission() != null) properties.setProperty(prefix + "interactionPermission", actions.interactionPermission());
            properties.setProperty(prefix + "cooldownSeconds", Long.toString(actions.cooldownSeconds()));
        });
        try {
            Files.createDirectories(this.dataFile.getParent());
            try (var output = Files.newOutputStream(this.dataFile, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                properties.store(output, "Login-Hall NPC locations, names and skin settings");
            }
        } catch (IOException error) {
            System.err.println(PREFIX + "Could not save NPC data: " + error.getMessage());
        }
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    /**
     * Minestom can make a passenger visible before its vehicle (or vice versa).
     * In that case the normal EntityView chain may not resend the passenger link
     * to a newly tracking client. Re-send the link whenever either half becomes
     * visible, but only after both entities have spawned for that viewer.
     */
    private static void synchronizeVisiblePassengers(Entity vehicle, Player viewer) {
        if (!vehicle.isViewer(viewer)) return;
        List<Integer> visiblePassengers = vehicle.getPassengers().stream()
                .filter(passenger -> passenger.isViewer(viewer))
                .map(Entity::getEntityId)
                .toList();
        if (!visiblePassengers.isEmpty()) {
            viewer.sendPacket(new SetPassengersPacket(vehicle.getEntityId(), visiblePassengers));
        }
    }

    private static final class SittingSeat extends Entity {
        private SittingSeat() {
            super(EntityType.ARMOR_STAND);
        }

        @Override
        public void updateNewViewer(Player player) {
            super.updateNewViewer(player);
            synchronizeVisiblePassengers(this, player);
        }
    }

    private static final class SittingMannequin extends LivingEntity {
        // Vanilla's seated player pose uses a 0.6-block-tall model; the eye point
        // is 85% of that height. 1.27 was the crouching eye height, not sitting,
        // and made seated NPCs aim from well above their rendered head.
        private static final double SITTING_EYE_HEIGHT = 0.51;

        private SittingMannequin() {
            super(EntityType.MANNEQUIN);
        }

        @Override
        public double getEyeHeight() {
            return getPose() == EntityPose.SITTING ? SITTING_EYE_HEIGHT : super.getEyeHeight();
        }

        @Override
        public void updateNewViewer(Player player) {
            super.updateNewViewer(player);
            Entity vehicle = getVehicle();
            if (vehicle != null) synchronizeVisiblePassengers(vehicle, player);
        }
    }

    private record NpcRecord(UUID id, String name, Pos position, String description,
                             double viewDistance, String permission, String skinUsername,
                             String skinUrl, String textureValue, String textureSignature) { }

    private record NpcSetting(NpcRecord record, String value) { }
    private record NpcActionSettings(boolean lookAtPlayers, double lookRange, String pose, String heldItem,
                                     String interactionType, String interactionValue,
                                     String interactionPermission, long cooldownSeconds) {
        private static final NpcActionSettings DEFAULT = new NpcActionSettings(false, 8, "standing", "minecraft:air", "none", "", null, 0);
    }
    private record PermissionSnapshot(boolean allowed, long checkedAt) { }

    private NpcSetting findSetting(String input) {
        return this.records.values().stream()
                .filter(record -> input.regionMatches(true, 0, record.name() + " ", 0, record.name().length() + 1))
                .max(java.util.Comparator.comparingInt(record -> record.name().length()))
                .map(record -> new NpcSetting(record, input.substring(record.name().length()).trim()))
                .filter(setting -> !setting.value().isEmpty()).orElse(null);
    }

    private void refreshEntityDisplay(NpcRecord record) {
        Instance instance = this.entityInstances.get(record.id());
        if (instance != null) createDescriptionDisplays(record, instance);
        applyViewableRule(record);
    }

    private void createDescriptionDisplays(NpcRecord record, Instance instance) {
        List<Entity> previous = this.descriptionEntities.remove(record.id());
        if (previous != null) previous.forEach(Entity::remove);
        if (record.description() == null || record.description().isBlank()) return;

        EntityType textDisplayType = EntityType.fromKey("minecraft:text_display");
        if (textDisplayType == null) {
            System.err.println(PREFIX + "TEXT_DISPLAY entity type is unavailable; cannot render multiline NPC text.");
            return;
        }
        Entity mannequin = this.entities.get(record.id());
        if (mannequin == null) return;
        String[] lines = record.description().split("\\R", -1);
        List<Entity> displays = new java.util.ArrayList<>(lines.length);
        double topY = record.position().y() + 2.45 + Math.max(0, lines.length - 1) * 0.25;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isEmpty()) continue;
            Entity display = new Entity(textDisplayType);
            TextDisplayMeta meta = (TextDisplayMeta) display.getEntityMeta();
            meta.setText(Component.text(lines[i]));
            meta.setAlignment(TextDisplayMeta.Alignment.CENTER);
            meta.setBillboardRenderConstraints(net.minestom.server.entity.metadata.display.AbstractDisplayMeta.BillboardConstraints.CENTER);
            meta.setShadow(true);
            meta.setSeeThrough(true);
            meta.setUseDefaultBackground(false);
            meta.setBackgroundColor(0);
            meta.setTextOpacity((byte) 0xFF);
            meta.setLineWidth(300);
            display.setNoGravity(true);
            display.updateViewableRule(player -> canView(player, record, mannequin));
            Pos linePosition = new Pos(record.position().x(), topY - i * 0.25, record.position().z());
            displays.add(display);
            display.setInstance(instance, linePosition).whenComplete((ignored, error) -> {
                if (error != null) System.err.println(PREFIX + "Failed to spawn NPC text line: " + error);
            });
        }
        this.descriptionEntities.put(record.id(), List.copyOf(displays));
    }

    private void applyViewableRule(NpcRecord record) {
        Entity mannequin = this.entities.get(record.id());
        if (mannequin == null) return;
        mannequin.updateViewableRule(player -> canView(player, record, mannequin));
        for (Entity display : this.descriptionEntities.getOrDefault(record.id(), List.of())) {
            display.updateViewableRule(player -> canView(player, record, mannequin));
        }
    }

    private boolean canView(Player player, NpcRecord record, Entity mannequin) {
        if (mannequin.getDistanceSquared(player) > record.viewDistance() * record.viewDistance()) return false;
        if (record.permission() == null) return true;
        PermissionSnapshot snapshot = this.permissionCache.get(player.getUuid() + "|" + record.permission());
        return snapshot != null && snapshot.allowed() && System.currentTimeMillis() - snapshot.checkedAt() < 15_000;
    }

    private void refreshPermissions() {
        for (NpcRecord record : this.records.values()) {
            NpcActionSettings actions = this.actionSettings.getOrDefault(record.id(), NpcActionSettings.DEFAULT);
            java.util.Set<String> permissions = new java.util.HashSet<>();
            if (record.permission() != null) permissions.add(record.permission());
            if (actions.interactionPermission() != null) permissions.add(actions.interactionPermission());
            for (String permissionNode : permissions) {
                for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
                    String key = player.getUuid() + "|" + permissionNode;
                    PermissionSnapshot snapshot = this.permissionCache.get(key);
                    if (snapshot != null && System.currentTimeMillis() - snapshot.checkedAt() < 10_000) continue;
                    if (!this.pendingPermissionChecks.add(key)) continue;
                    CompletableFuture.runAsync(() -> {
                        boolean allowed = this.bridge.hasPermission(player.getUsername(), permissionNode);
                        this.permissionCache.put(key, new PermissionSnapshot(allowed, System.currentTimeMillis()));
                        this.pendingPermissionChecks.remove(key);
                        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                            NpcRecord current = this.records.get(record.id());
                            if (current != null) applyViewableRule(current);
                        });
                    });
                }
            }
        }
    }
}
