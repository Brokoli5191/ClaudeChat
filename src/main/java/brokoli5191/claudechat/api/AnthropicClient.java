package brokoli5191.claudechat.api;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.ChatTurn;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Minimal Anthropic Messages API client (spec 7). One shared {@link HttpClient}, asynchronous,
 * no SDK. The API key never appears in logs, results or exceptions.
 */
public final class AnthropicClient implements ApiClient {

    static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final long MAX_RETRY_AFTER_MS = 5000;
    private static final int MAX_DETAIL = 200;

    /** What the client needs from the config, read on every request so reloads apply. */
    public record Settings(
            String baseUrl,
            String model,
            int maxTokens,
            Duration timeout,
            String effort,
            boolean webSearch,
            int webSearchMaxUses) {

        public static Settings from(PluginConfig c) {
            return new Settings(
                    c.api().baseUrl(),
                    c.model(),
                    c.maxTokens(),
                    Duration.ofSeconds(c.httpTimeoutSeconds()),
                    c.api().effort(),
                    c.webSearch().enabled(),
                    c.webSearch().maxUses());
        }
    }

    /** One request. {@code history} are completed pairs, {@code userTurn} is the final turn. */
    public record Request(UUID playerId, String system, List<ChatTurn> history, String userTurn) {}

    private final HttpClient http;
    private final Supplier<Settings> settings;
    private final Supplier<String> apiKey;
    private final String salt;
    private final Consumer<String> warn;

    private final AtomicBoolean thinkingFallback = new AtomicBoolean();
    private final AtomicBoolean webSearchDisabled = new AtomicBoolean();

    public AnthropicClient(
            HttpClient http,
            Supplier<Settings> settings,
            Supplier<String> apiKey,
            String salt,
            Consumer<String> warn) {
        this.http = http;
        this.settings = settings;
        this.apiKey = apiKey;
        this.salt = salt;
        this.warn = warn;
    }

    /** Whether the runtime fallback to adaptive thinking is active (for /claudechat status). */
    public boolean thinkingFallbackActive() {
        return thinkingFallback.get();
    }

    /** Whether web search was switched off at runtime after an API rejection. */
    public boolean webSearchDisabledAtRuntime() {
        return webSearchDisabled.get();
    }

    /**
     * Stops accepting requests, waits up to {@code wait} for running ones, then cancels the rest.
     * Ends the HttpClient's selector thread, which would otherwise keep the plugin class loader
     * alive after a disable.
     */
    public void shutdown(java.time.Duration wait) {
        http.shutdown();
        try {
            if (!http.awaitTermination(wait)) http.shutdownNow();
        } catch (InterruptedException e) {
            http.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean hasKey() {
        String key = apiKey.get();
        return key != null && !key.isBlank();
    }

    @Override
    public CompletableFuture<ApiResult> send(Request request) {
        String key = apiKey.get();
        if (key == null || key.isBlank()) {
            return CompletableFuture.completedFuture(
                    new ApiResult.Failure(ApiResult.Kind.NO_KEY, "no API key configured", null));
        }
        return attempt(request, key, false);
    }

    private CompletableFuture<ApiResult> attempt(Request request, String key, boolean retried429) {
        Settings s = settings.get();
        boolean tool = s.webSearch() && !webSearchDisabled.get();
        boolean adaptive = thinkingFallback.get();
        HttpRequest http;
        try {
            http =
                    HttpRequest.newBuilder(URI.create(trimSlash(s.baseUrl()) + "/v1/messages"))
                            .timeout(s.timeout())
                            .header("x-api-key", key)
                            .header("anthropic-version", "2023-06-01")
                            .header("content-type", "application/json")
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            buildBody(request, s, tool, adaptive).toString(),
                                            StandardCharsets.UTF_8))
                            .build();
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(
                    new ApiResult.Failure(ApiResult.Kind.NETWORK, "invalid api.base-url", null));
        }
        // HttpRequest.timeout only covers the response headers, so the whole exchange (body
        // included) gets its own deadline. Cancelling aborts the underlying exchange.
        AtomicBoolean timedOut = new AtomicBoolean();
        CompletableFuture<HttpResponse<byte[]>> exchange =
                this.http.sendAsync(
                        http,
                        HttpResponse.BodyHandlers.limiting(
                                HttpResponse.BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES));
        CompletableFuture<Void> deadline =
                CompletableFuture.runAsync(
                        () -> {
                            timedOut.set(true);
                            exchange.cancel(true);
                        },
                        CompletableFuture.delayedExecutor(
                                Math.max(1L, s.timeout().toMillis()), TimeUnit.MILLISECONDS));
        return exchange.handle(
                        (response, error) -> {
                            deadline.cancel(false);
                            if (error != null) {
                                return CompletableFuture.completedFuture(
                                        timedOut.get()
                                                ? new ApiResult.Failure(
                                                        ApiResult.Kind.TIMEOUT, "request timed out", null)
                                                : failure(error, key));
                            }
                            return handle(request, key, response, tool, retried429);
                        })
                .thenCompose(f -> f);
    }

    private CompletableFuture<ApiResult> handle(
            Request request,
            String key,
            HttpResponse<byte[]> response,
            boolean toolSent,
            boolean retried429) {
        int status = response.statusCode();
        String requestId = response.headers().firstValue("request-id").orElse(null);
        String body = new String(response.body(), StandardCharsets.UTF_8);

        if (status == 200) return done(parseSuccess(body, requestId));

        String message = errorMessage(body);
        String detail = scrub("HTTP " + status + (message.isEmpty() ? "" : ": " + message), key);
        switch (status) {
            case 401:
                return done(new ApiResult.Failure(ApiResult.Kind.INVALID_KEY, detail, requestId));
            case 400:
                return badRequest(request, key, toolSent, message, detail, requestId);
            case 429:
                {
                    long wait = retryAfterMs(response);
                    if (!retried429 && wait >= 0 && wait <= MAX_RETRY_AFTER_MS) {
                        return CompletableFuture.supplyAsync(
                                        () -> null,
                                        CompletableFuture.delayedExecutor(wait, TimeUnit.MILLISECONDS))
                                .thenCompose(x -> attempt(request, key, true));
                    }
                    return done(new ApiResult.Failure(ApiResult.Kind.RATE_LIMITED, detail, requestId));
                }
            default:
                if (status == 529 || status >= 500) {
                    return done(new ApiResult.Failure(ApiResult.Kind.OVERLOADED, detail, requestId));
                }
                return done(new ApiResult.Failure(ApiResult.Kind.BAD_REQUEST, detail, requestId));
        }
    }

    private CompletableFuture<ApiResult> badRequest(
            Request request,
            String key,
            boolean toolSent,
            String message,
            String detail,
            String requestId) {
        String m = message.toLowerCase(Locale.ROOT);
        if (m.contains("credit")) {
            return done(new ApiResult.Failure(ApiResult.Kind.NO_CREDIT, detail, requestId));
        }
        boolean mentionsThinking =
                m.contains("thinking") || m.contains("effort") || m.contains("output_config");
        if (mentionsThinking && thinkingFallback.compareAndSet(false, true)) {
            warn.accept(
                    "API rejected thinking/effort settings ("
                            + detail
                            + "). Switching to adaptive thinking for this run.");
            return attempt(request, key, false);
        }
        // Only errors about the web search tool itself count. A bare "tool" would also match
        // unrelated 400s (e.g. about tool_use blocks) and switch search off for the whole run.
        boolean mentionsTool =
                m.contains("web_search")
                        || m.contains("web search")
                        || m.startsWith("tools.")
                        || m.contains(" tools.");
        if (toolSent && mentionsTool && webSearchDisabled.compareAndSet(false, true)) {
            warn.accept(
                    "API rejected the web search tool ("
                            + detail
                            + "). Web search is disabled for this run.");
            return attempt(request, key, false);
        }
        return done(new ApiResult.Failure(ApiResult.Kind.BAD_REQUEST, detail, requestId));
    }

    private ApiResult parseSuccess(String body, String requestId) {
        try {
            JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) {
                return new ApiResult.Failure(ApiResult.Kind.BAD_RESPONSE, "response is not an object", requestId);
            }
            return ResponseParser.parse(root.getAsJsonObject(), requestId);
        } catch (RuntimeException e) {
            return new ApiResult.Failure(ApiResult.Kind.BAD_RESPONSE, "invalid JSON in response", requestId);
        }
    }

    private static ApiResult failure(Throwable error, String key) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof HttpTimeoutException) {
            return new ApiResult.Failure(ApiResult.Kind.TIMEOUT, "request timed out", null);
        }
        String what = cause instanceof IOException ? "connection failed" : "request failed";
        return new ApiResult.Failure(
                ApiResult.Kind.NETWORK, what + " (" + cause.getClass().getSimpleName() + ")", null);
    }

    private static CompletableFuture<ApiResult> done(ApiResult r) {
        return CompletableFuture.completedFuture(r);
    }

    JsonObject buildBody(Request request, Settings s, boolean tool, boolean adaptive) {
        JsonObject body = new JsonObject();
        body.addProperty("model", s.model());
        body.addProperty("max_tokens", s.maxTokens());

        JsonObject systemBlock = new JsonObject();
        systemBlock.addProperty("type", "text");
        systemBlock.addProperty("text", request.system());
        JsonObject cache = new JsonObject();
        cache.addProperty("type", "ephemeral");
        systemBlock.add("cache_control", cache);
        JsonArray system = new JsonArray();
        system.add(systemBlock);
        body.add("system", system);

        JsonArray messages = new JsonArray();
        for (ChatTurn t : request.history()) {
            if (t == null || isBlank(t.user()) || isBlank(t.assistant())) continue;
            messages.add(message("user", t.user()));
            messages.add(message("assistant", t.assistant()));
        }
        messages.add(message("user", request.userTurn()));
        body.add("messages", messages);

        JsonObject thinking = new JsonObject();
        thinking.addProperty("type", adaptive ? "adaptive" : thinkingOff(s.model()));
        body.add("thinking", thinking);
        JsonObject outputConfig = new JsonObject();
        outputConfig.addProperty("effort", s.effort());
        body.add("output_config", outputConfig);

        JsonObject metadata = new JsonObject();
        metadata.addProperty("user_id", hashUserId(salt, request.playerId()));
        body.add("metadata", metadata);

        if (tool) {
            JsonObject search = new JsonObject();
            search.addProperty("type", "web_search_20250305");
            search.addProperty("name", "web_search");
            search.addProperty("max_uses", s.webSearchMaxUses());
            JsonArray tools = new JsonArray();
            tools.add(search);
            body.add("tools", tools);
        }
        return body;
    }

    /**
     * The "thinking off" setting of the model: Claude Sonnet 5.5 rejects {@code disabled} and has
     * {@code between_tools} instead (accepted by no other model), every other model takes {@code
     * disabled} (spec 7).
     */
    static String thinkingOff(String model) {
        return model != null && model.startsWith("claude-sonnet-5-5") ? "between_tools" : "disabled";
    }

    private static JsonObject message(String role, String text) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        m.addProperty("content", text);
        return m;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** SHA-256 hex of {@code salt + uuid}. */
    public static String hashUserId(String salt, UUID id) {
        try {
            byte[] d =
                    MessageDigest.getInstance("SHA-256")
                            .digest((salt + id).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String errorMessage(String body) {
        try {
            JsonElement root = JsonParser.parseString(body);
            if (root.isJsonObject() && root.getAsJsonObject().get("error") instanceof JsonElement err
                    && err.isJsonObject()) {
                JsonElement m = err.getAsJsonObject().get("message");
                if (m != null && m.isJsonPrimitive()) return m.getAsString();
            }
        } catch (RuntimeException ignored) {
            // not JSON, no message
        }
        return "";
    }

    /** Retry-After in milliseconds, or -1 when absent or unparsable. */
    private static long retryAfterMs(HttpResponse<?> response) {
        return response.headers()
                .firstValue("retry-after")
                .map(
                        v -> {
                            try {
                                return (long) (Double.parseDouble(v.trim()) * 1000);
                            } catch (NumberFormatException e) {
                                return -1L;
                            }
                        })
                .orElse(-1L);
    }

    private static String scrub(String text, String key) {
        String out = text.replace(key, "[redacted]");
        return out.length() > MAX_DETAIL ? out.substring(0, MAX_DETAIL) + "..." : out;
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
