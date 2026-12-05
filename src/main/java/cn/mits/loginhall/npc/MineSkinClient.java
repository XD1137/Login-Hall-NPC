package cn.mits.loginhall.npc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;

final class MineSkinClient {
    private static final URI ENDPOINT = URI.create("https://api.mineskin.org/v2/generate");
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final String apiKey = System.getenv("MINESKIN_API_KEY");

    CompletableFuture<SignedSkin> generate(String skinUrl) {
        validateSkinUrl(skinUrl);
        JsonObject body = new JsonObject();
        body.addProperty("url", skinUrl);
        body.addProperty("variant", "unknown");
        body.addProperty("visibility", "unlisted");

        HttpRequest.Builder request = HttpRequest.newBuilder(ENDPOINT)
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "Login-Hall-NPC/1.1")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (apiKey != null && !apiKey.isBlank()) request.header("Authorization", "Bearer " + apiKey);

        return client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        throw new CompletionException(new IllegalStateException(
                                "MineSkin HTTP " + response.statusCode() + ": " + response.body()));
                    }
                    try {
                        JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
                        JsonObject data = root.getAsJsonObject("skin").getAsJsonObject("texture").getAsJsonObject("data");
                        String value = data.get("value").getAsString();
                        String signature = data.get("signature").getAsString();
                        if (value.isBlank() || signature.isBlank()) throw new IllegalStateException("MineSkin 未返回有效签名纹理");
                        return new SignedSkin(value, signature);
                    } catch (RuntimeException error) {
                        throw new CompletionException(new IllegalStateException(
                                "无法解析 MineSkin 响应：" + error.getMessage(), error));
                    }
                });
    }

    static void validateSkinUrl(String value) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || uri.getUserInfo() != null || uri.getPort() != -1
                    || host.equalsIgnoreCase("localhost") || host.endsWith(".local")
                    || IPV4.matcher(host).matches() || host.contains(":")) {
                throw new IllegalArgumentException("只允许公网 HTTPS 图片地址，不能使用 IP、localhost 或自定义端口");
            }
            if (value.length() > 2048) throw new IllegalArgumentException("URL 长度不能超过 2048 个字符");
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(error.getMessage() == null ? "URL 格式错误" : error.getMessage());
        }
    }

    static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    record SignedSkin(String value, String signature) { }
}
