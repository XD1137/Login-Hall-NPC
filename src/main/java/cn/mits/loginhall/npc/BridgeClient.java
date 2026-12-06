package cn.mits.loginhall.npc;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Properties;

/** Uses the same loopback-only NekoGate permission protocol as Login-Hall-AdminTools. */
final class BridgeClient {
    private static final Path CONFIG = Path.of(System.getProperty(
            "nekogate.lobbyBridge.config", "plugins/NekoGate/lobby-bridge.properties"));
    private static final String ADMIN_PERMISSION = "loginhall.admintools";

    boolean isAuthorized(String playerName) {
        return hasPermission(playerName, ADMIN_PERMISSION);
    }

    boolean hasPermission(String playerName, String permission) {
        if (playerName == null || playerName.isBlank()) return false;
        try {
            Properties config = new Properties();
            try (var input = Files.newInputStream(CONFIG)) {
                config.load(input);
            }
            String host = config.getProperty("host", "");
            if (!"127.0.0.1".equals(host)) return false;
            int port = Integer.parseInt(config.getProperty("port", "0"));
            String token = config.getProperty("token", "");
            if (port < 1 || port > 65535 || token.length() < 32) return false;

            String name = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(playerName.getBytes(StandardCharsets.UTF_8));
            if (permission == null || permission.isBlank() || permission.length() > 128) return false;
            String encodedPermission = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(permission.getBytes(StandardCharsets.UTF_8));
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(InetAddress.getByName(host), port), 750);
                socket.setSoTimeout(750);
                try (BufferedWriter writer = new BufferedWriter(new java.io.OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.UTF_8));
                     BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(
                             socket.getInputStream(), StandardCharsets.UTF_8))) {
                    writer.write(token + "\t" + name + "\t" + encodedPermission);
                    writer.newLine();
                    writer.flush();
                    return "ALLOW".equals(reader.readLine());
                }
            }
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }
}
