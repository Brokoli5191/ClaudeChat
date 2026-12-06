package brokoli5191.claudechat.api;

import static org.junit.jupiter.api.Assertions.*;

import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.model.UsageRecord;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnthropicClientTest {

    private static final String KEY = "sk-test-secret-key";
    private static final UUID PLAYER = UUID.fromString("11111111-2222-3333-4444-555555555555");

    record Scripted(int status, String body, Map<String, String> headers, long delayMs) {}

    record Seen(Map<String, String> headers, JsonObject body) {}

    private HttpServer server;
    private final Deque<Scripted> script = new ArrayDeque<>();
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private AnthropicClient.Settings settings;
    private final List<String> warnings = new ArrayList<>();
    private String key = KEY;
    private AnthropicClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/messages", this::handle);
        server.start();
        settings = settings(true, Duration.ofSeconds(5));
        client =
                new AnthropicClient(
                        HttpClient.newHttpClient(), () -> settings, () -> key, "salt", warnings::add);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private AnthropicClient.Settings settings(boolean webSearch, Duration timeout) {
        return settings(webSearch, timeout, "claude-haiku-5-5");
    }

    private AnthropicClient.Settings settings(boolean webSearch, Duration timeout, String model) {
        return new AnthropicClient.Settings(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                model,
                1024,
                timeout,
                "low",
                webSearch,
                2);
    }

    private void handle(HttpExchange ex) throws IOException {
        byte[] in = ex.getRequestBody().readAllBytes();
        Map<String, String> h = new java.util.HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.get(0)));
        seen.add(
                new Seen(h, JsonParser.parseString(new String(in, StandardCharsets.UTF_8)).getAsJsonObject()));
        Scripted s = script.poll();
        if (s == null) s = new Scripted(500, "{}", Map.of(), 0);
        if (s.delayMs() > 0) {
            try {
                Thread.sleep(s.delayMs());
            } catch (InterruptedException ignored) {
                // fall through
            }
        }
        byte[] out = s.body().getBytes(StandardCharsets.UTF_8);
        s.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
        ex.getResponseHeaders().add("request-id", "req_test");
        try {
            ex.sendResponseHeaders(s.status(), out.length == 0 ? -1 : out.length);
            if (out.length > 0) ex.getResponseBody().write(out);
        } catch (IOException ignored) {
            // client gave up (timeout test)
        } finally {
            ex.close();
        }
    }

    private void respond(int status, String body) {
        script.add(new Scripted(status, body, Map.of(), 0));
    }

    private static String ok(String stop, String... textBlocks) {
        StringBuilder content = new StringBuilder("[");
        for (int i = 0; i < textBlocks.length; i++) {
            if (i > 0) content.append(',');
            content.append("{\"type\":\"text\",\"text\":")
                    .append(new com.google.gson.Gson().toJson(textBlocks[i]))
                    .append('}');
        }
        content.append(']');
        return "{\"content\":"
                + content
                + ",\"stop_reason\":\""
                + stop
                + "\",\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}";
    }

    private static String error(String type, String message) {
        return "{\"type\":\"error\",\"error\":{\"type\":\""
                + type
                + "\",\"message\":\""
                + message
                + "\"}}";
    }

    private ApiResult call() throws Exception {
        return call(List.of());
    }

    private ApiResult call(List<ChatTurn> history) throws Exception {
        return client.send(new AnthropicClient.Request(PLAYER, "SYSTEM", history, "[mode: ANSWER]\nhi"))
                .get(20, TimeUnit.SECONDS);
    }

    private static ApiResult.Failure failure(ApiResult r) {
        return assertInstanceOf(ApiResult.Failure.class, r);
    }

    private static ApiResult.Success success(ApiResult r) {
        return assertInstanceOf(ApiResult.Success.class, r);
    }

    // ---- request shape ----

    @Test
    void requestBodyFollowsSpec() throws Exception {
        respond(200, ok("end_turn", "na"));
        List<ChatTurn> history =
                List.of(
                        new ChatTurn("q1", "a1"),
                        new ChatTurn("q2", null),
                        new ChatTurn("", "a3"),
                        new ChatTurn("q4", "a4"));
        success(call(history));

        Seen s = seen.get(0);
        assertEquals(KEY, s.headers().get("x-api-key"));
        assertEquals("2023-06-01", s.headers().get("anthropic-version"));
        assertTrue(s.headers().get("content-type").startsWith("application/json"));

        JsonObject b = s.body();
        assertEquals("claude-haiku-5-5", b.get("model").getAsString());
        assertEquals(1024, b.get("max_tokens").getAsInt());
        assertEquals("disabled", b.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("low", b.getAsJsonObject("output_config").get("effort").getAsString());
        for (String forbidden : List.of("temperature", "top_p", "top_k")) {
            assertFalse(b.has(forbidden), forbidden);
        }
        assertEquals(
                AnthropicClient.hashUserId("salt", PLAYER),
                b.getAsJsonObject("metadata").get("user_id").getAsString());
        assertEquals(64, b.getAsJsonObject("metadata").get("user_id").getAsString().length());

        JsonObject tool = b.getAsJsonArray("tools").get(0).getAsJsonObject();
        assertEquals("web_search_20250305", tool.get("type").getAsString());
        assertEquals("web_search", tool.get("name").getAsString());
        assertEquals(2, tool.get("max_uses").getAsInt());

        JsonObject system = b.getAsJsonArray("system").get(0).getAsJsonObject();
        assertEquals("SYSTEM", system.get("text").getAsString());
        assertEquals("ephemeral", system.getAsJsonObject("cache_control").get("type").getAsString());

        JsonArray m = b.getAsJsonArray("messages");
        assertEquals(5, m.size());
        String[] roles = {"user", "assistant", "user", "assistant", "user"};
        for (int i = 0; i < roles.length; i++) {
            assertEquals(roles[i], m.get(i).getAsJsonObject().get("role").getAsString(), "index " + i);
        }
        assertEquals("q1", m.get(0).getAsJsonObject().get("content").getAsString());
        assertEquals("a4", m.get(3).getAsJsonObject().get("content").getAsString());
        assertEquals("[mode: ANSWER]\nhi", m.get(4).getAsJsonObject().get("content").getAsString());
    }

    @Test
    void noToolWhenWebSearchDisabled() throws Exception {
        settings = settings(false, Duration.ofSeconds(5));
        respond(200, ok("end_turn", "na"));
        success(call());
        assertFalse(seen.get(0).body().has("tools"));
    }

    // ---- response parsing ----

    @Test
    void assemblesOnlyTextBlocksByType() throws Exception {
        respond(
                200,
                """
                {"content":[
                  {"type":"thinking","thinking":"hmm","signature":"x"},
                  {"type":"server_tool_use","id":"s1","name":"web_search","input":{"query":"q"}},
                  {"type":"web_search_tool_result","tool_use_id":"s1","content":[{"type":"text","text":"LEAK"}]},
                  {"type":"text","text":"auf hoehe 15","citations":[{"type":"web_search_result_location"}]},
                  {"type":"text","text":"\\nbitte sehr"}
                ],"stop_reason":"end_turn",
                 "usage":{"input_tokens":100,"output_tokens":20,"cache_read_input_tokens":80,
                          "cache_creation_input_tokens":7,"server_tool_use":{"web_search_requests":1}}}
                """);
        ApiResult.Success r = success(call());
        assertEquals("auf hoehe 15\nbitte sehr", r.text());
        assertFalse(r.localRefusal());
        assertEquals("req_test", r.requestId());
        assertEquals(new UsageRecord(100, 20, 80, 7, 1), r.usage());
    }

    private static final String SEARCH_BLOCKS =
            """
            {"type":"server_tool_use","id":"srvtoolu_01","name":"web_search","input":{"query":"minecraft java neueste version"}},
            {"type":"web_search_tool_result","tool_use_id":"srvtoolu_01","content":[
              {"type":"web_search_result","url":"https://example.org/v","title":"Version","encrypted_content":"abc","page_age":"April 30, 2025"}]},
            """;

    private static String searchReply(String before, String... after) {
        StringBuilder sb = new StringBuilder("{\"content\":[");
        sb.append("{\"type\":\"text\",\"text\":").append(new com.google.gson.Gson().toJson(before)).append("},");
        sb.append(SEARCH_BLOCKS);
        for (int i = 0; i < after.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(after[i]);
        }
        sb.append("],\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":10,\"output_tokens\":5,"
                + "\"server_tool_use\":{\"web_search_requests\":1}}}");
        return sb.toString();
    }

    private static String text(String t) {
        return "{\"type\":\"text\",\"text\":" + new com.google.gson.Gson().toJson(t) + "}";
    }

    private static String citedText(String t) {
        return "{\"type\":\"text\",\"text\":" + new com.google.gson.Gson().toJson(t)
                + ",\"citations\":[{\"type\":\"web_search_result_location\",\"url\":\"https://example.org/v\","
                + "\"title\":\"Version\",\"encrypted_index\":\"Eo8B\",\"cited_text\":\"Java 26.3\"}]}";
    }

    private List<String> playerLines(ApiResult r) {
        brokoli5191.claudechat.output.Humanizer h =
                new brokoli5191.claudechat.output.Humanizer(
                        new brokoli5191.claudechat.config.PluginConfig.Humanize(true, 1.0, 1.0, 0.0, 0.0),
                        new java.util.Random(1),
                        List::of);
        List<String> out = new ArrayList<>();
        for (String l : new brokoli5191.claudechat.output.OutputSplitter(2, 100).split(success(r).text())) {
            out.add(h.humanize(l));
        }
        return out;
    }

    @Test
    void onlyTextAfterTheLastSearchBlockCounts() throws Exception {
        respond(200, searchReply("ich such kurz", text("java 26.3 ist die neueste")));
        assertEquals("java 26.3 ist die neueste", success(call()).text());
    }

    @Test
    void textBetweenTwoSearchesIsDroppedToo() throws Exception {
        respond(
                200,
                "{\"content\":[" + text("erste suche") + "," + SEARCH_BLOCKS + text("noch eine suche") + ","
                        + SEARCH_BLOCKS + text("fertig") + "],\"stop_reason\":\"end_turn\",\"usage\":{}}");
        assertEquals("fertig", success(call()).text());
    }

    @Test
    void theRealCaseShowsOnlyTheAnswerLineToThePlayer() throws Exception {
        respond(
                200,
                searchReply(
                        "ich schau kurz nach welche version aktuell die neueste ist.",
                        text("claude: java 26.3 ist die neueste")));
        assertEquals(List.of("java 26.3 ist die neueste"), playerLines(call()));
    }

    @Test
    void aCitationSplitSentenceStaysOneLine() throws Exception {
        respond(
                200,
                searchReply(
                        "suche",
                        text("Based on the search results, "),
                        citedText("Claude Shannon was born on April 30, 1916, in Petoskey, Michigan")));
        assertEquals(
                "Based on the search results, Claude Shannon was born on April 30, 1916, in Petoskey, Michigan",
                success(call()).text());
    }

    @Test
    void twoPlainTextBlocksAfterTheSearchAreTwoLines() throws Exception {
        respond(200, searchReply("suche", text("erste zeile"), text("zweite zeile")));
        assertEquals(List.of("erste zeile", "zweite zeile"), playerLines(call()));
    }

    @Test
    void textBlocksWithoutSearchAreJoinedWithANewline() throws Exception {
        respond(200, ok("end_turn", "eins", "zwei"));
        assertEquals("eins\nzwei", success(call()).text());
    }

    @Test
    void aCitationBlockFollowedByAPlainBlockIsAlsoGlued() throws Exception {
        respond(200, searchReply("x", citedText("a "), text("b")));
        assertEquals("a b", success(call()).text());
    }

    @Test
    void maxTokensDropsIncompleteLastLine() throws Exception {
        respond(200, ok("max_tokens", "erste zeile\nzweite zeile\ndritte abgesch"));
        ApiResult.Success r = success(call());
        assertEquals("erste zeile\nzweite zeile", r.text());
        assertFalse(r.localRefusal());
    }

    @Test
    void maxTokensKeepsTextEndingWithNewline() throws Exception {
        respond(200, ok("max_tokens", "komplett\n"));
        assertEquals("komplett", success(call()).text());
    }

    @Test
    void maxTokensWithNothingLeftUsesLocalRefusal() throws Exception {
        respond(200, ok("max_tokens", "nur ein abgeschnittener satz"));
        ApiResult.Success r = success(call());
        assertTrue(r.localRefusal());
    }

    @Test
    void pauseTurnUsesExistingTextWithoutContinuation() throws Exception {
        respond(200, ok("pause_turn", "kurz"));
        ApiResult.Success r = success(call());
        assertEquals("kurz", r.text());
        assertFalse(r.localRefusal());
        assertEquals(1, seen.size());
    }

    @Test
    void pauseTurnWithoutTextUsesLocalRefusal() throws Exception {
        respond(
                200,
                "{\"content\":[{\"type\":\"server_tool_use\",\"id\":\"s\",\"name\":\"web_search\",\"input\":{}}],"
                        + "\"stop_reason\":\"pause_turn\",\"usage\":{}}");
        assertTrue(success(call()).localRefusal());
        assertEquals(1, seen.size());
    }

    @Test
    void refusalStopReasonUsesLocalRefusal() throws Exception {
        respond(200, ok("refusal", "sorry"));
        ApiResult.Success r = success(call());
        assertTrue(r.localRefusal());
        assertEquals("", r.text());
    }

    @Test
    void unknownStopReasonIsAnError() throws Exception {
        respond(200, ok("tool_use", "x"));
        assertEquals(ApiResult.Kind.BAD_RESPONSE, failure(call()).kind());
    }

    @Test
    void emptyEndTurnUsesLocalRefusal() throws Exception {
        respond(200, "{\"content\":[],\"stop_reason\":\"end_turn\"}");
        assertTrue(success(call()).localRefusal());
    }

    // ---- errors ----

    @Test
    void status401IsInvalidKeyAndNeverLeaksTheKey() throws Exception {
        respond(401, error("authentication_error", "invalid x-api-key " + KEY));
        ApiResult.Failure f = failure(call());
        assertEquals(ApiResult.Kind.INVALID_KEY, f.kind());
        assertFalse(f.detail().contains(KEY));
        assertEquals("req_test", f.requestId());
    }

    @Test
    void missingKeyFailsWithoutRequest() throws Exception {
        key = null;
        assertEquals(ApiResult.Kind.NO_KEY, failure(call()).kind());
        key = "  ";
        assertEquals(ApiResult.Kind.NO_KEY, failure(call()).kind());
        assertTrue(seen.isEmpty());
    }

    @Test
    void status400CreditBalance() throws Exception {
        respond(
                400,
                error("invalid_request_error", "Your credit balance is too low to access the API."));
        assertEquals(ApiResult.Kind.NO_CREDIT, failure(call()).kind());
        assertEquals(1, seen.size());
    }

    @Test
    void status400ThinkingFallsBackToAdaptiveOnceAndSticks() throws Exception {
        respond(400, error("invalid_request_error", "thinking: disabled is not supported"));
        respond(200, ok("end_turn", "na"));
        respond(200, ok("end_turn", "na"));
        success(call());
        assertEquals(2, seen.size());
        assertEquals("disabled", seen.get(0).body().getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("adaptive", seen.get(1).body().getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("low", seen.get(1).body().getAsJsonObject("output_config").get("effort").getAsString());
        assertEquals(1, warnings.size());
        assertTrue(client.thinkingFallbackActive());

        success(call());
        assertEquals("adaptive", seen.get(2).body().getAsJsonObject("thinking").get("type").getAsString());
        assertEquals(1, warnings.size());
    }

    @Test
    void sonnet55SendsBetweenToolsAndNoOtherThinkingField() throws Exception {
        settings = settings(true, Duration.ofSeconds(5), "claude-sonnet-5-5");
        respond(200, ok("end_turn", "na"));
        success(call());
        JsonObject b = seen.get(0).body();
        assertEquals("claude-sonnet-5-5", b.get("model").getAsString());
        assertEquals("between_tools", b.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals(1, b.getAsJsonObject("thinking").size());
        assertEquals("low", b.getAsJsonObject("output_config").get("effort").getAsString());
    }

    @Test
    void sonnet55WithASuffixAlsoSendsBetweenTools() throws Exception {
        settings = settings(true, Duration.ofSeconds(5), "claude-sonnet-5-5-20261201");
        respond(200, ok("end_turn", "na"));
        success(call());
        assertEquals(
                "between_tools",
                seen.get(0).body().getAsJsonObject("thinking").get("type").getAsString());
    }

    @Test
    void otherModelsSendDisabled() throws Exception {
        for (String model : List.of("claude-haiku-5-5", "claude-sonnet-4-5", "claude-opus-5-5")) {
            seen.clear();
            settings = settings(true, Duration.ofSeconds(5), model);
            respond(200, ok("end_turn", "na"));
            success(call());
            assertEquals(
                    "disabled",
                    seen.get(0).body().getAsJsonObject("thinking").get("type").getAsString(),
                    model);
        }
    }

    @Test
    void sonnet55ThinkingRejectionFallsBackToAdaptive() throws Exception {
        settings = settings(true, Duration.ofSeconds(5), "claude-sonnet-5-5");
        respond(400, error("invalid_request_error", "thinking: between_tools is not supported"));
        respond(200, ok("end_turn", "na"));
        success(call());
        assertEquals("between_tools", seen.get(0).body().getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("adaptive", seen.get(1).body().getAsJsonObject("thinking").get("type").getAsString());
        assertTrue(client.thinkingFallbackActive());
    }

    @Test
    void thinkingBlockBetweenSearchResultAndTextIsDropped() throws Exception {
        respond(
                200,
                """
                {"content":[
                  {"type":"server_tool_use","id":"s1","name":"web_search","input":{"query":"q"}},
                  {"type":"web_search_tool_result","tool_use_id":"s1","content":[]},
                  {"type":"thinking","thinking":"ich fasse zusammen","signature":"x"},
                  {"type":"text","text":"java 26.3"}
                ],"stop_reason":"end_turn","usage":{"input_tokens":10,"output_tokens":5}}
                """);
        assertEquals("java 26.3", success(call()).text());
    }

    @Test
    void repeatedThinkingRejectionDoesNotLoop() throws Exception {
        respond(400, error("invalid_request_error", "thinking is broken"));
        respond(400, error("invalid_request_error", "thinking is still broken"));
        assertEquals(ApiResult.Kind.BAD_REQUEST, failure(call()).kind());
        assertEquals(2, seen.size());
    }

    @Test
    void status400ToolDisablesWebSearchAndRetriesWithoutTool() throws Exception {
        respond(400, error("invalid_request_error", "tools.0: web_search is not enabled for this organization"));
        respond(200, ok("end_turn", "na"));
        respond(200, ok("end_turn", "na"));
        success(call());
        assertTrue(seen.get(0).body().has("tools"));
        assertFalse(seen.get(1).body().has("tools"));
        assertEquals(1, warnings.size());
        assertTrue(client.webSearchDisabledAtRuntime());
        success(call());
        assertFalse(seen.get(2).body().has("tools"));
    }

    @Test
    void unrelated400MentioningToolDoesNotDisableWebSearch() throws Exception {
        respond(400, error("invalid_request_error", "messages.1: tool_use ids must be unique"));
        assertEquals(ApiResult.Kind.BAD_REQUEST, failure(call()).kind());
        assertEquals(1, seen.size());
        assertFalse(client.webSearchDisabledAtRuntime());
        assertTrue(warnings.isEmpty());
    }

    @Test
    void otherBadRequestIsReported() throws Exception {
        respond(400, error("invalid_request_error", "messages: something odd"));
        ApiResult.Failure f = failure(call());
        assertEquals(ApiResult.Kind.BAD_REQUEST, f.kind());
        assertEquals(1, seen.size());
    }

    @Test
    void status429WithShortRetryAfterRetriesOnce() throws Exception {
        script.add(new Scripted(429, error("rate_limit_error", "slow down"), Map.of("retry-after", "0"), 0));
        respond(200, ok("end_turn", "na"));
        success(call());
        assertEquals(2, seen.size());
    }

    @Test
    void status429IsRetriedAtMostOnce() throws Exception {
        for (int i = 0; i < 3; i++) {
            script.add(new Scripted(429, error("rate_limit_error", "slow down"), Map.of("retry-after", "0"), 0));
        }
        assertEquals(ApiResult.Kind.RATE_LIMITED, failure(call()).kind());
        assertEquals(2, seen.size());
    }

    @Test
    void status429WithLongOrMissingRetryAfterDoesNotRetry() throws Exception {
        script.add(new Scripted(429, error("rate_limit_error", "x"), Map.of("retry-after", "30"), 0));
        assertEquals(ApiResult.Kind.RATE_LIMITED, failure(call()).kind());
        script.add(new Scripted(429, error("rate_limit_error", "x"), Map.of(), 0));
        assertEquals(ApiResult.Kind.RATE_LIMITED, failure(call()).kind());
        assertEquals(2, seen.size());
    }

    @Test
    void status529And5xxAreOverloaded() throws Exception {
        respond(529, error("overloaded_error", "Overloaded"));
        assertEquals(ApiResult.Kind.OVERLOADED, failure(call()).kind());
        respond(500, error("api_error", "boom"));
        assertEquals(ApiResult.Kind.OVERLOADED, failure(call()).kind());
        respond(503, "");
        assertEquals(ApiResult.Kind.OVERLOADED, failure(call()).kind());
    }

    @Test
    void timeoutIsReported() throws Exception {
        settings = settings(true, Duration.ofMillis(300));
        script.add(new Scripted(200, ok("end_turn", "na"), Map.of(), 2000));
        assertEquals(ApiResult.Kind.TIMEOUT, failure(call()).kind());
    }

    @Test
    void connectionFailureIsNetwork() throws Exception {
        int port = server.getAddress().getPort();
        server.stop(0);
        settings =
                new AnthropicClient.Settings(
                        "http://127.0.0.1:" + port, "m", 10, Duration.ofSeconds(2), "low", false, 2);
        ApiResult.Failure f = failure(call());
        assertTrue(f.kind() == ApiResult.Kind.NETWORK || f.kind() == ApiResult.Kind.TIMEOUT);
        assertFalse(f.detail().contains(KEY));
    }

    @Test
    void brokenJsonIsBadResponse() throws Exception {
        respond(200, "{\"content\": [ {oops");
        assertEquals(ApiResult.Kind.BAD_RESPONSE, failure(call()).kind());
        respond(200, "[1,2,3]");
        assertEquals(ApiResult.Kind.BAD_RESPONSE, failure(call()).kind());
        respond(200, "");
        assertEquals(ApiResult.Kind.BAD_RESPONSE, failure(call()).kind());
    }

    @Test
    void oversizedResponseIsCutAndRejected() throws Exception {
        String huge = "x".repeat(AnthropicClient.MAX_RESPONSE_BYTES + 1000);
        respond(200, ok("end_turn", huge));
        // Depending on timing the cut-off body is either invalid JSON or an aborted transfer.
        ApiResult.Kind kind = failure(call()).kind();
        assertTrue(kind == ApiResult.Kind.BAD_RESPONSE || kind == ApiResult.Kind.NETWORK, kind.name());
    }

    @Test
    void stalledBodyAfterHeadersTimesOut() throws Exception {
        try (java.net.ServerSocket raw = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            Thread t =
                    new Thread(
                            () -> {
                                try (java.net.Socket sock = raw.accept()) {
                                    sock.getInputStream().read(new byte[8192]);
                                    sock.getOutputStream()
                                            .write(
                                                    ("HTTP/1.1 200 OK\r\ncontent-type: application/json\r\n"
                                                                    + "content-length: 1000\r\n\r\n{")
                                                            .getBytes(StandardCharsets.UTF_8));
                                    sock.getOutputStream().flush();
                                    Thread.sleep(15_000);
                                } catch (Exception ignored) {
                                    // test over
                                }
                            });
            t.setDaemon(true);
            t.start();
            settings =
                    new AnthropicClient.Settings(
                            "http://127.0.0.1:" + raw.getLocalPort(),
                            "m",
                            10,
                            Duration.ofSeconds(1),
                            "low",
                            false,
                            2);
            long start = System.nanoTime();
            ApiResult r =
                    client.send(new AnthropicClient.Request(PLAYER, "S", List.of(), "hi"))
                            .get(8, TimeUnit.SECONDS);
            assertEquals(ApiResult.Kind.TIMEOUT, failure(r).kind());
            assertTrue((System.nanoTime() - start) / 1_000_000L < 5000);
        }
    }

    @Test
    void shutdownLetsARunningRequestFinishThenClosesTheHttpClient() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        AnthropicClient c =
                new AnthropicClient(http, () -> settings, () -> key, "salt", warnings::add);
        script.add(new Scripted(200, ok("end_turn", "spaet"), Map.of(), 300));
        var future = c.send(new AnthropicClient.Request(PLAYER, "sys", List.of(), "hi"));
        while (seen.isEmpty()) Thread.sleep(5);
        c.shutdown(Duration.ofSeconds(5));
        assertTrue(http.isTerminated(), "the HttpClient must be closed");
        assertInstanceOf(ApiResult.Success.class, future.get(1, TimeUnit.SECONDS));
    }

    @Test
    void shutdownGivesUpAfterTheBoundAndCancelsTheRequest() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        AnthropicClient c =
                new AnthropicClient(http, () -> settings, () -> key, "salt", warnings::add);
        script.add(new Scripted(200, ok("end_turn", "viel zu spaet"), Map.of(), 3000));
        var future = c.send(new AnthropicClient.Request(PLAYER, "sys", List.of(), "hi"));
        while (seen.isEmpty()) Thread.sleep(5);
        long t0 = System.nanoTime();
        c.shutdown(Duration.ofMillis(200));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 2000, "bounded wait, took " + ms + " ms");
        assertInstanceOf(ApiResult.Failure.class, future.get(5, TimeUnit.SECONDS));
    }
}
