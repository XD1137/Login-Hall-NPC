package cn.mits.loginhall.npc;

import cn.mits.loginhall.api.LobbyExtension;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.component.DataComponents;
import net.minestom.server.network.player.ResolvableProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class NpcExtension implements LobbyExtension {
    private static final String PREFIX = "[Login-Hall-NPC] ";
    private static final int MAX_NAME_LENGTH = 64;

    private final Path dataFile = Path.of("plugins", "Login-Hall-NPC", "npcs.properties");
    private final BridgeClient bridge = new BridgeClient();
    private final Map<UUID, NpcRecord> records = new LinkedHashMap<>();
    private final Map<UUID, Entity> entities = new ConcurrentHashMap<>();
    private Instance lobbyInstance;
    private Command command;

    @Override
    public void onEnable() throws Exception {
        this.lobbyInstance = MinecraftServer.getInstanceManager().getInstances().stream()
                .filter(InstanceContainer.class::isInstance)
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "No Login-Hall InstanceContainer is registered; cannot spawn lobby NPCs."));
        load();
        this.records.values().forEach(this::spawn);
        this.command = createCommand();
        MinecraftServer.getCommandManager().register(this.command);
        System.out.println(PREFIX + "Loaded " + this.records.size()
                + " NPC(s); registered /npc create|remove|list|tp.");
    }

    @Override
    public void onDisable() {
        if (this.command != null) {
            var manager = MinecraftServer.getCommandManager();
            Command registered = manager.getCommand("npc");
            if (registered != null) manager.unregister(registered);
            this.command = null;
        }
        this.entities.values().forEach(Entity::remove);
        this.entities.clear();
    }

    private Command createCommand() {
        Command root = new Command("npc");
        var createName = ArgumentType.StringArray("name");
        var target = ArgumentType.StringArray("target");

        root.setDefaultExecutor((sender, context) -> sender.sendMessage(Component.text(
                "用法：/npc create <名称>、/npc remove <名称|UUID>、/npc list、/npc tp <名称|UUID>")));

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
            Instance instance = player.getInstance().orElse(this.lobbyInstance);
            UUID id = UUID.randomUUID();
            NpcRecord record = new NpcRecord(id, name, player.getPosition());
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
            Entity entity = this.entities.remove(record.id());
            if (entity != null) entity.remove();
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
                    "• " + record.name() + "  [" + shortId(record.id()) + "]")));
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
        return root;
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
        LivingEntity mannequin = new LivingEntity(EntityType.MANNEQUIN);
        MannequinMeta meta = (MannequinMeta) mannequin.getEntityMeta();
        meta.setProfile(new ResolvableProfile(
                new ResolvableProfile.Partial("Steve", null, List.of())));
        meta.setCustomNameVisible(true);
        meta.setImmovable(true);
        mannequin.set(DataComponents.CUSTOM_NAME, Component.text(record.name()));
        mannequin.setNoGravity(true);
        this.entities.put(record.id(), mannequin);
        mannequin.setInstance(instance, record.position()).whenComplete((ignored, error) -> {
            if (error != null) {
                this.entities.remove(record.id(), mannequin);
                System.err.println(PREFIX + "Failed to spawn NPC " + record.name() + ": " + error);
            }
        });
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
                if (name == null || name.isBlank() || !Double.isFinite(x) || !Double.isFinite(y)
                        || !Double.isFinite(z) || !Float.isFinite(yaw) || !Float.isFinite(pitch)) continue;
                this.records.put(entry.getKey(), new NpcRecord(entry.getKey(), name, new Pos(x, y, z, yaw, pitch)));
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
        });
        try {
            Files.createDirectories(this.dataFile.getParent());
            try (var output = Files.newOutputStream(this.dataFile, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                properties.store(output, "Login-Hall NPC locations and names");
            }
        } catch (IOException error) {
            System.err.println(PREFIX + "Could not save NPC data: " + error.getMessage());
        }
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    private record NpcRecord(UUID id, String name, Pos position) { }
}
