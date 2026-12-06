package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.api.AnthropicClient;
import brokoli5191.claudechat.api.ApiResult;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.storage.SQLiteStorage;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** fix-4: empty history parts never reach the API and are cleaned out of history.db. */
class EmptyHistoryPairsTest {

    @TempDir Path dir;
    private final UUID max = UUID.randomUUID();
    private final List<String> warnings = new ArrayList<>();

    private MemoryService service(Path db) throws Exception {
        PluginConfig.Memory mem = new PluginConfig.Memory(100, 0);
        return new MemoryService(new SQLiteStorage(db), () -> mem, warnings::add);
    }

    private void insertRaw(Path db, UUID who, String user, String assistant) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
                PreparedStatement ps =
                        c.prepareStatement(
                                "INSERT INTO turns (uuid, user_text, assistant_text, created_at)"
                                        + " VALUES (?, ?, ?, ?)")) {
            ps.setString(1, who.toString());
            ps.setString(2, user);
            ps.setString(3, assistant);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    private int rowCount(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = c.createStatement();
                var rs = st.executeQuery("SELECT count(*) FROM turns")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void promptBuilderSkipsPairsWithAnEmptyOrBlankPart() {
        List<ChatTurn> history =
                List.of(
                        new ChatTurn("a", "b"),
                        new ChatTurn("frage", ""),
                        new ChatTurn("  \n", "antwort"),
                        new ChatTurn("x", " \t "),
                        new ChatTurn("c", "d"));
        assertEquals(
                List.of(new ChatTurn("a", "b"), new ChatTurn("c", "d")),
                PromptBuilder.fitHistory("sys", history, "turn"));
    }

    @Test
    void memoryServiceRefusesToStoreEmptyParts() throws Exception {
        Path db = dir.resolve("history.db");
        try (MemoryService s = service(db)) {
            s.record(max, "Max", "frage", "").get(5, TimeUnit.SECONDS);
            s.record(max, "Max", "frage", "  \n").get(5, TimeUnit.SECONDS);
            s.record(max, "Max", " ", "antwort").get(5, TimeUnit.SECONDS);
            s.record(max, "Max", "", "").get(5, TimeUnit.SECONDS);
            assertEquals(List.of(), s.history(max).get(5, TimeUnit.SECONDS));
            s.record(max, "Max", "frage", "antwort").get(5, TimeUnit.SECONDS);
            assertEquals(1, s.history(max).get(5, TimeUnit.SECONDS).size());
        }
    }

    @Test
    void startupCleanupRemovesEmptyPairsOnceAndASecondStartRemovesNothing() throws Exception {
        Path db = dir.resolve("history.db");
        try (MemoryService s = service(db)) {
            s.record(max, "Max", "gut", "ja").get(5, TimeUnit.SECONDS);
        }
        insertRaw(db, max, "frage", "");
        insertRaw(db, max, "frage2", "   ");
        insertRaw(db, max, "", "x");
        insertRaw(db, max, "gut2", "ja2");
        assertEquals(5, rowCount(db));
        try (MemoryService s = service(db)) {
            assertEquals(3, s.cleanupEmptyPairs().get(5, TimeUnit.SECONDS));
            assertEquals(
                    List.of(new ChatTurn("gut", "ja"), new ChatTurn("gut2", "ja2")),
                    s.history(max).get(5, TimeUnit.SECONDS));
        }
        insertRaw(db, max, "wieder", ""); // not touched again: the cleanup ran once
        try (MemoryService s = service(db)) {
            assertEquals(0, s.cleanupEmptyPairs().get(5, TimeUnit.SECONDS));
        }
        assertEquals(3, rowCount(db));
    }

    @Test
    void anEmptyPairInHistoryDbNeverReachesTheRequestBody() throws Exception {
        Path db = dir.resolve("history.db");
        try (MemoryService s = service(db)) {
            s.record(max, "Max", "erste frage", "erste antwort").get(5, TimeUnit.SECONDS);
        }
        insertRaw(db, max, "leere frage", "");
        insertRaw(db, max, "blank frage", "  \n");
        try (MemoryService s = service(db)) {
            s.record(max, "Max", "dritte frage", "dritte antwort").get(5, TimeUnit.SECONDS);
            List<JsonObject> bodies = new CopyOnWriteArrayList<>();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/v1/messages",
                    ex -> {
                        bodies.add(
                                JsonParser.parseString(
                                                new String(
                                                        ex.getRequestBody().readAllBytes(),
                                                        StandardCharsets.UTF_8))
                                        .getAsJsonObject());
                        byte[] out =
                                ("{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],"
                                                + "\"stop_reason\":\"end_turn\","
                                                + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}")
                                        .getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().add("content-type", "application/json");
                        ex.sendResponseHeaders(200, out.length);
                        ex.getResponseBody().write(out);
                        ex.close();
                    });
            server.start();
            try {
                AnthropicClient client =
                        new AnthropicClient(
                                HttpClient.newHttpClient(),
                                () ->
                                        new AnthropicClient.Settings(
                                                "http://127.0.0.1:" + server.getAddress().getPort(),
                                                "claude-haiku-5-5",
                                                1024,
                                                Duration.ofSeconds(5),
                                                "low",
                                                false,
                                                2),
                                () -> "sk-test",
                                "salt",
                                warnings::add);
                // The same path ChatService.sendToApi takes: memory, then PromptBuilder, then client.
                List<ChatTurn> history = s.history(max).get(5, TimeUnit.SECONDS);
                String turn = "[mode: ANSWER]\nhi";
                ApiResult r =
                        client.send(
                                        new AnthropicClient.Request(
                                                max,
                                                "SYSTEM",
                                                PromptBuilder.fitHistory("SYSTEM", history, turn),
                                                turn))
                                .get(10, TimeUnit.SECONDS);
                assertInstanceOf(ApiResult.Success.class, r);
            } finally {
                server.stop(0);
            }
            JsonArray messages = bodies.get(0).getAsJsonArray("messages");
            assertEquals(5, messages.size(), messages.toString());
            for (int i = 0; i < messages.size(); i++) {
                JsonObject m = messages.get(i).getAsJsonObject();
                assertEquals(i % 2 == 0 ? "user" : "assistant", m.get("role").getAsString());
                assertFalse(textOf(m.get("content")).isBlank(), "blank message " + i);
            }
            assertFalse(messages.toString().contains("leere frage"));
            assertFalse(messages.toString().contains("blank frage"));
            assertTrue(messages.toString().contains("dritte antwort"));
        }
    }

    private static String textOf(JsonElement content) {
        if (content.isJsonPrimitive()) return content.getAsString();
        StringBuilder sb = new StringBuilder();
        for (JsonElement e : content.getAsJsonArray()) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("text")) sb.append(o.get("text").getAsString());
        }
        return sb.toString();
    }
}
