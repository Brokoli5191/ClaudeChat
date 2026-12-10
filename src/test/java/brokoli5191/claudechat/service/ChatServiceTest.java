package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import brokoli5191.claudechat.TestClock;
import brokoli5191.claudechat.api.AnthropicClient;
import brokoli5191.claudechat.api.ApiClient;
import brokoli5191.claudechat.api.ApiResult;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.event.EventFeed;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.model.UsageRecord;
import brokoli5191.claudechat.mood.LinePool;
import brokoli5191.claudechat.mood.MoodService;
import brokoli5191.claudechat.storage.SQLiteStorage;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Plays whole requests through {@link ChatService} with a fake server, a fake scheduler with
 * virtual time, a scripted random source and a fake API client. Real SQLite (temp file) behind the
 * memory service. No network, no Bukkit runtime.
 */
class ChatServiceTest {

    // ---- fakes ----------------------------------------------------------------------------

    /** Returns the queued rolls in order. Fails when asked for more, so "no dice" is testable. */
    static final class ScriptedRandom implements RandomGenerator {
        final Deque<Double> rolls = new ArrayDeque<>();

        @Override
        public long nextLong() {
            throw new UnsupportedOperationException();
        }

        @Override
        public double nextDouble() {
            Double d = rolls.pollFirst();
            if (d == null) fail("mood rolled the dice although no roll was scripted");
            return d;
        }

        @Override
        public int nextInt(int bound) {
            return 0;
        }
    }

    /** A message that reached a player, with the tick (virtual time) it was sent at. */
    record Sent(long tick, UUID to, Component component) {
        String plain() {
            if (component instanceof TranslatableComponent t) {
                // Vanilla whisper: the second argument is the text.
                return t.key() + "|" + PlainTextComponentSerializer.plainText().serialize(t.arguments().get(1).asComponent());
            }
            return PlainTextComponentSerializer.plainText().serialize(component);
        }
    }

    static final class FakeHost implements ChatHost {
        final Thread main = Thread.currentThread();
        final Object wake = new Object();
        final ConcurrentLinkedQueue<Runnable> mainQueue = new ConcurrentLinkedQueue<>();
        final List<long[]> timedDue = new ArrayList<>();
        final List<Runnable> timedTasks = new ArrayList<>();
        long tick;
        final Map<UUID, String> online = new java.util.LinkedHashMap<>();
        final Map<UUID, Set<String>> permissions = new java.util.HashMap<>();
        /** Players whose claudechat.use is revoked. Everybody has it by default (plugin.yml). */
        final Set<UUID> noUse = new java.util.HashSet<>();
        final List<Sent> toPlayers = new ArrayList<>();
        final List<Sent> broadcasts = new ArrayList<>();
        final List<Component> toAdmins = new ArrayList<>();

        @Override
        public boolean isPrimaryThread() {
            return Thread.currentThread() == main;
        }

        @Override
        public void runMain(Runnable task) {
            mainQueue.add(task);
            synchronized (wake) {
                wake.notifyAll();
            }
        }

        @Override
        public synchronized void runLater(Runnable task, long ticks) {
            timedDue.add(new long[] {tick + Math.max(ticks, 0), timedTasks.size()});
            timedTasks.add(task);
        }

        @Override
        public boolean isOnline(UUID player) {
            return online.containsKey(player);
        }

        @Override
        public boolean hasPermission(UUID player, String permission) {
            if ("claudechat.use".equals(permission)) return !noUse.contains(player);
            return permissions.getOrDefault(player, Set.of()).contains(permission);
        }

        @Override
        public List<String> onlineNames() {
            return List.copyOf(online.values());
        }

        @Override
        public void send(UUID player, Component message) {
            if (online.containsKey(player)) toPlayers.add(new Sent(tick, player, message));
        }

        @Override
        public void broadcast(Component message) {
            broadcasts.add(new Sent(tick, null, message));
        }

        @Override
        public void sendToAdmins(Component message) {
            toAdmins.add(message);
        }

        boolean runMainTasks() {
            boolean any = false;
            Runnable r;
            while ((r = mainQueue.poll()) != null) {
                r.run();
                any = true;
            }
            return any;
        }

        /** Runs the earliest scheduled task and moves virtual time to its due tick. */
        synchronized Runnable pollTimed() {
            if (timedDue.isEmpty()) return null;
            long[] best = timedDue.get(0);
            for (long[] d : timedDue) if (d[0] < best[0]) best = d;
            timedDue.remove(best);
            tick = Math.max(tick, best[0]);
            return timedTasks.get((int) best[1]);
        }
    }

    static final class FakeApi implements ApiClient {
        final List<AnthropicClient.Request> requests = new ArrayList<>();
        final Deque<CompletableFuture<ApiResult>> script = new ArrayDeque<>();
        boolean key = true;

        public boolean hasKey() {
            return key;
        }

        void willReturn(ApiResult r) {
            script.add(CompletableFuture.completedFuture(r));
        }

        CompletableFuture<ApiResult> willHold() {
            CompletableFuture<ApiResult> f = new CompletableFuture<>();
            script.add(f);
            return f;
        }

        @Override
        public synchronized CompletableFuture<ApiResult> send(AnthropicClient.Request request) {
            requests.add(request);
            CompletableFuture<ApiResult> f = script.pollFirst();
            if (f == null) fail("unexpected API call: " + request.userTurn());
            return f;
        }
    }

    static ApiResult.Success reply(String text) {
        return new ApiResult.Success(text, false, new UsageRecord(100, 20, 0, 0, 0), "req_1");
    }

    // ---- fixture --------------------------------------------------------------------------

    @TempDir Path dir;

    private final TestClock clock = new TestClock(Instant.parse("2026-12-05T12:00:00Z"));
    private final FakeHost host = new FakeHost();
    private final FakeApi api = new FakeApi();
    private DiagnosticsService diagnostics;
    private final ScriptedRandom dice = new ScriptedRandom();
    private final List<String> warnings = new ArrayList<>();
    private YamlConfiguration overrides = new YamlConfiguration();
    private PluginConfig config;
    private MemoryService memory;
    private UsageService usage;
    private LimitService limits;
    private MoodService mood;
    private ConversationWindows windows;
    private ChatService chat;
    private SQLiteStorage storage;

    private String refusalLine = "na";
    private final UUID max = UUID.randomUUID();
    private final UUID anna = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        host.online.put(max, "Max");
        host.online.put(anna, "Anna");
        // Defaults for all tests: no cooldown and no typos. Single tests override.
        overrides.set("limits.cooldown-seconds", 0);
        overrides.set("humanize.enabled", false);
    }

    @AfterEach
    void tearDown() {
        if (memory != null) memory.close();
    }

    private void start() throws Exception {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var r =
                new InputStreamReader(
                        ChatServiceTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            defaults.load(r);
        }
        // A price missing in the user's file is unknown (fail closed), so tests carry the prices.
        for (String key : defaults.getConfigurationSection("pricing").getKeys(false)) {
            if (!overrides.contains("pricing." + key)) {
                overrides.set("pricing." + key, defaults.get("pricing." + key));
            }
        }
        config = PluginConfig.from(overrides, defaults);
        storage = new SQLiteStorage(dir.resolve("history.db"));
        memory = new MemoryService(storage, config::memory, warnings::add);
        usage =
                new UsageService(
                        config::limits,
                        config::pricing,
                        clock,
                        warnings::add,
                        (d, u, c) -> memory.addDailyUsage(d, u, c));
        limits = new LimitService(config::limits, clock);
        windows = new ConversationWindows(config::conversation, clock);
        mood =
                new MoodService(
                        config::mood, config::redirect, host::onlineNames, dice, clock);
        LinePool refusals = new LinePool(List.of(refusalLine), new java.util.Random(1));
        LinePool redirects = new LinePool(List.of("frag {alias}"), new java.util.Random(1));
        chat =
                new ChatService(
                        host,
                        new ChatService.Sources(() -> config, () -> "SYSTEM", () -> refusals, () -> redirects),
                        api,
                        memory,
                        new ChannelContext(config::publicContext, clock),
                        new EventFeed(config::events, clock),
                        mood,
                        windows,
                        limits,
                        usage,
                        (diagnostics = new DiagnosticsService(clock, usage::zone)),
                        Logger.getAnonymousLogger(),
                        new java.util.Random(1));
    }

    private void ask(UUID who, Channel channel, String text) {
        chat.handle(new ClaudeRequest(who, host.online.get(who), text, channel));
    }

    /** Runs main-thread tasks and scheduled lines until the server is idle again. */
    private void settle() throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            boolean progressed = host.runMainTasks();
            Runnable timed = host.pollTimed();
            if (timed != null) {
                timed.run();
                continue;
            }
            if (!progressed && limits.inFlightPlayers().isEmpty() && host.mainQueue.isEmpty()) return;
            if (!progressed) {
                synchronized (host.wake) {
                    if (host.mainQueue.isEmpty()) host.wake.wait(5);
                }
            }
            if (System.currentTimeMillis() > deadline) fail("server did not become idle");
        }
    }

    /**
     * Runs main-thread tasks as they arrive from the SQLite thread until the condition holds. Waits
     * on the host queue (woken by every new task) instead of sleeping.
     */
    private void awaitUntil(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("condition not reached");
            host.runMainTasks();
            if (condition.getAsBoolean()) return;
            synchronized (host.wake) {
                if (host.mainQueue.isEmpty() && !condition.getAsBoolean()) host.wake.wait(5);
            }
        }
    }

    /** Public chat lines as plain text, without the "[ᴀɪ] Claude » " prefix. */
    private List<String> publicLines() {
        return host.broadcasts.stream()
                .map(s -> s.plain().replaceFirst("^\\[\u1d00\u026a\\] Claude \u00bb ", ""))
                .toList();
    }

    private List<String> whispers(UUID to) {
        return host.toPlayers.stream().filter(s -> s.to().equals(to)).map(Sent::plain).toList();
    }

    private List<String> greyNotices(UUID to) {
        return host.toPlayers.stream()
                .filter(s -> s.to().equals(to) && !(s.component() instanceof TranslatableComponent))
                .map(Sent::plain)
                .toList();
    }

    /** Request-log rows as "MODE/outcome", oldest first. */
    private List<String> logRows() throws Exception {
        memory.dbSizeBytes().join(); // barrier: all queued writes are done
        List<String> rows = new ArrayList<>();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("history.db"));
                var st = c.createStatement();
                var rs = st.executeQuery("SELECT mode, outcome FROM request_log ORDER BY id")) {
            while (rs.next()) rows.add(rs.getString(1) + "/" + rs.getString(2));
        }
        return rows;
    }

    private List<ChatTurn> history(UUID who) {
        return memory.history(who).join();
    }

    private static final String Q = "claude wie bekomm ich netherite";

    // ---- modes ----------------------------------------------------------------------------

    @Test
    void refuseAnswersLocallyAndSetsTheFlag() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();

        assertEquals(List.of("na"), publicLines());
        assertTrue(api.requests.isEmpty(), "REFUSE must not call the API");
        assertEquals(List.of(new ChatTurn(Q, "na")), history(max));
        assertEquals(List.of("REFUSE/local"), logRows());
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag());
        assertEquals(3, limits.availableGlobal(), "a local mode never takes a global slot");
    }

    @Test
    void refuseIsFollowedByAnAnswerWithoutRolling() throws Exception {
        start();
        dice.rolls.add(0.05); // refuse; no further roll is scripted, a roll would fail the test
        ask(max, Channel.PUBLIC, Q);
        settle();

        clock.now = clock.now.plusSeconds(3 * 3600); // the flag never expires
        api.willReturn(reply("höhe 15 im nether"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();

        String turn = api.requests.get(0).userTurn();
        assertTrue(turn.startsWith("[mode: ANSWER]"), turn);
        assertFalse(turn.contains("original question"), turn);
        assertEquals(List.of(new ChatTurn(Q, "na")), api.requests.get(0).history(), "refuse pair is in the history");
        assertEquals(List.of("na", "höhe 15 im nether"), publicLines());
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.flag() != null), "flag consumed");
        assertEquals(List.of("REFUSE/local", "ANSWER/ok"), logRows());
    }

    @Test
    void refuseIsBlockedUntilTheCooldownAfterTheLastRefuseIsOver() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        api.willReturn(reply("jo"));
        ask(max, Channel.PUBLIC, "claude noch was"); // consumes the flag
        settle();
        dice.rolls.add(0.05); // would refuse, but the cooldown runs
        api.willReturn(reply("jo2"));
        ask(max, Channel.PUBLIC, "claude und noch was");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
        clock.now = clock.now.plusSeconds(10 * 60);
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, "claude jetzt aber");
        settle();
        assertEquals(List.of("na", "jo", "jo2", "na"), publicLines());
    }

    @Test
    void redirectThenTheNextRequestIsAnsweredWithoutRolling() throws Exception {
        UUID sanax = UUID.randomUUID();
        host.online.put(sanax, "_Sanax");
        start();
        dice.rolls.add(0.15); // redirect band
        dice.rolls.add(0.0); // alias: joe
        ask(max, Channel.PUBLIC, Q);
        settle();

        // The alias is one of the configured nicknames (map order decides which one a roll hits).
        String redirect = publicLines().get(0);
        assertTrue(redirect.matches("frag (joe|sanax)"), redirect);
        assertEquals(1, publicLines().size());
        assertTrue(api.requests.isEmpty());
        assertEquals(List.of(new ChatTurn(Q, redirect)), history(max));
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag());

        // No roll is scripted: the dice would fail the test.
        api.willReturn(reply("joe weiss des nd"));
        ask(max, Channel.PUBLIC, "claude ernsthaft jetzt");
        settle();

        AnthropicClient.Request second = api.requests.get(0);
        assertTrue(second.userTurn().startsWith("[mode: ANSWER]"), second.userTurn());
        assertTrue(second.userTurn().endsWith("claude ernsthaft jetzt"));
        assertEquals(List.of(new ChatTurn(Q, redirect)), second.history());
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.flag() != null));
        assertEquals(List.of("REDIRECT/local", "ANSWER/ok"), logRows());
    }

    @Test
    void redirectNeverHappensWhenTheTargetIsOffline() throws Exception {
        start(); // _Sanax is not online
        dice.rolls.add(0.15);
        api.willReturn(reply("keine ahnung"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertTrue(api.requests.get(0).userTurn().startsWith("[mode: ANSWER]"));
    }

    @Test
    void derailCallsTheApiInDerailMode() throws Exception {
        start();
        dice.rolls.add(0.22);
        api.willReturn(reply("hast du das neue video von dem typ gesehen"));
        ask(max, Channel.PUBLIC, Q);
        settle();

        assertTrue(api.requests.get(0).userTurn().startsWith("[mode: DERAIL]"));
        assertEquals(List.of("hast du das neue video von dem typ gesehen"), publicLines());
        assertEquals(List.of("DERAIL/ok"), logRows());
    }

    @Test
    void answerSendsEveryLineDelayedAndHoldsTheSlotUntilTheLastLine() throws Exception {
        overrides.set("output.max-lines", 3);
        start();
        dice.rolls.add(0.9);
        api.willReturn(reply("auf höhe 15 im nether\nbitte sehr\nnervst"));
        ask(max, Channel.PUBLIC, Q);
        host.runMainTasks();
        // Wait for the async history load and the API call to come back.
        awaitUntil(() -> !host.broadcasts.isEmpty());
        assertEquals(1, host.broadcasts.size(), "first line goes out at once");
        assertEquals(0, host.broadcasts.get(0).tick());
        assertTrue(limits.inFlight(max), "still typing: slot held until the last line");

        // The same player writes again while typing: a typing line, no API call, no extra answer.
        ask(max, Channel.PUBLIC, "claude hallo?");
        host.runMainTasks();
        settle();

        assertEquals(
                List.of("auf höhe 15 im nether", "bitte sehr", "nervst"),
                publicLines().subList(0, 3).stream().toList());
        long t1 = host.broadcasts.get(1).tick();
        long t2 = host.broadcasts.get(2).tick();
        assertTrue(t1 > 0 && t2 > t1, "lines are delayed one after another: " + t1 + ", " + t2);
        // "bitte sehr" is 10 chars: 500 + 40 * 10 = 900 ms = 18 ticks.
        assertEquals(18, t1);
        assertEquals(1, api.requests.size(), "the typing answer costs no API call");
        assertTrue(config.messages().typing().contains(publicLines().get(3)));
        assertFalse(limits.inFlight(max));
        assertEquals(3, limits.availableGlobal());
        assertEquals(List.of("ANSWER/ok"), logRows());
        assertEquals(
                new ChatTurn(Q, "auf höhe 15 im nether\nbitte sehr\nnervst"), history(max).get(0));
        // The system prompt and the history go to the client, the humanizer is not involved.
        assertEquals("SYSTEM", api.requests.get(0).system());
    }

    @Test
    void privateAnswerIsEchoedAndWhisperedBack() throws Exception {
        start();
        dice.rolls.add(0.9);
        api.willReturn(reply("jo"));
        ask(max, Channel.PRIVATE, "claude hi");
        settle();

        assertTrue(host.broadcasts.isEmpty());
        assertEquals(
                List.of(
                        "commands.message.display.outgoing|claude hi",
                        "commands.message.display.incoming|jo"),
                whispers(max));
        assertTrue(api.requests.get(0).userTurn().contains("[private message from Max]"));
    }

    // ---- turned away: budget, capacity, block, cooldown -----------------------------------

    @Test
    void budgetReachedBlocksWithoutRollingOrCooldownAndTellsAdminsOnce() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        usage.record(new UsageRecord(2_000_000, 0, 0, 0, 0)); // 4 USD at 2.0 per MTok
        assertTrue(usage.blocked());

        ask(max, Channel.PRIVATE, Q);
        ask(anna, Channel.PRIVATE, Q);
        settle();

        assertTrue(api.requests.isEmpty());
        assertEquals(List.of(config.messages().budget()), greyNotices(max));
        assertEquals(List.of(config.messages().budget()), greyNotices(anna));
        assertEquals(1, host.toAdmins.size(), "admins hear about it once per day");
        String notice = PlainTextComponentSerializer.plainText().serialize(host.toAdmins.get(0));
        assertTrue(notice.contains("4.00 von 3.00 USD"), notice);
        assertEquals(0, limits.cooldownRemaining(max, false), "a budget rejection costs no cooldown");
        assertTrue(limits.inFlightPlayers().isEmpty());
        assertTrue(logRows().isEmpty());
        // The dice stayed untouched (an unscripted roll would have failed the test).
        assertTrue(mood.snapshot().isEmpty());
    }

    @Test
    void atCapacityApiModesAreTurnedAwayWithoutCooldownAndWithoutMoodSideEffects() throws Exception {
        overrides.set("limits.max-concurrent", 1);
        overrides.set("limits.cooldown-seconds", 5);
        start();
        // Max gets refused locally: the next request of his is an ANSWER without rolling.
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        clock.now = clock.now.plusSeconds(10);

        // Anna's request occupies the only slot.
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(anna, Channel.PRIVATE, "claude hallo");
        awaitUntil(() -> !api.requests.isEmpty());
        assertEquals(1, api.requests.size());
        assertEquals(0, limits.availableGlobal());

        // Max asks while everything is busy: ANSWER needs the API, so he gets the busy notice.
        ask(max, Channel.PRIVATE, "claude bitte");
        host.runMainTasks();
        assertEquals(List.of(config.messages().busy()), greyNotices(max));
        assertEquals(1, api.requests.size());
        assertEquals(0, limits.cooldownRemaining(max, false), "no cooldown for a rejected request");
        assertFalse(limits.inFlight(max));
        assertEquals(
                MoodService.Flag.REFUSED,
                mood.snapshot().get(0).flag(),
                "the request never reached the model, the flag stays");

        // Free the slot and try again at once: still answered without a roll.
        held.complete(reply("hi"));
        settle();
        api.willReturn(reply("na gut"));
        ask(max, Channel.PRIVATE, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
        assertEquals(List.of("REFUSE/local", "ANSWER/ok", "ANSWER/ok"), logRows());
    }

    @Test
    void anAnswerAfterARedirectSurvivesACapacityRejection() throws Exception {
        UUID sanax = UUID.randomUUID();
        host.online.put(sanax, "_Sanax");
        overrides.set("limits.max-concurrent", 1);
        start();
        dice.rolls.add(0.15);
        dice.rolls.add(0.0);
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag());

        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(anna, Channel.PUBLIC, "claude hallo");
        awaitUntil(() -> !api.requests.isEmpty());
        ask(max, Channel.PUBLIC, "claude nochmal");
        host.runMainTasks();
        assertEquals(List.of(config.messages().busy()), greyNotices(max));
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag(), "the flag must still be there");
        held.complete(reply("hi"));
        settle();
    }

    @Test
    void cooldownStartsOnlyForAcceptedRequests() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        dice.rolls.add(0.9);
        api.willReturn(reply("jo"));
        ask(max, Channel.PRIVATE, Q);
        settle();
        // Accepted: now in cooldown. Public is ignored silently, private gets a grey notice.
        int before = host.broadcasts.size();
        ask(max, Channel.PUBLIC, "claude noch was");
        ask(max, Channel.PRIVATE, "claude noch was");
        settle();
        assertEquals(before, host.broadcasts.size());
        assertEquals(1, api.requests.size());
        assertEquals(List.of("Kurz warten, 5s."), greyNotices(max));
        clock.now = clock.now.plusSeconds(6);
        dice.rolls.add(0.9);
        api.willReturn(reply("na gut"));
        ask(max, Channel.PRIVATE, "claude jetzt");
        settle();
        assertEquals(2, api.requests.size());
    }

    @Test
    void localRefuseAlsoStartsTheCooldown() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PRIVATE, Q);
        settle();
        assertEquals(5, limits.cooldownRemaining(max, false));
    }

    @Test
    void bypassPermissionSkipsTheCooldown() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        host.permissions.put(max, Set.of("claudechat.bypass.cooldown"));
        dice.rolls.add(0.9);
        api.willReturn(reply("eins\nzwei"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(0, limits.cooldownRemaining(max, false));
    }

    @Test
    void aStillTypingAnswerDoesNotRestartTheCooldown() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PUBLIC, Q);
        awaitUntil(() -> !api.requests.isEmpty());
        clock.now = clock.now.plusSeconds(6); // cooldown over, but the first answer is still pending
        ask(max, Channel.PUBLIC, "claude hallo?");
        host.runMainTasks();
        host.runMainTasks();
        assertEquals(0, limits.cooldownRemaining(max, false));
        held.complete(reply("fertig"));
        settle();
        assertEquals(1, api.requests.size());
    }

    @Test
    void blockedPlayersAreIgnoredPubliclyAndToldPrivately() throws Exception {
        start();
        memory.block(max, "Max").join();
        ask(max, Channel.PUBLIC, Q);
        ask(max, Channel.PRIVATE, Q);
        settle();
        assertTrue(api.requests.isEmpty());
        assertTrue(host.broadcasts.isEmpty());
        assertEquals(List.of(config.messages().blocked()), greyNotices(max));
    }

    // ---- claudechat.use (fix-2, spec 9) ---------------------------------------------------

    @Test
    void publicTriggerWithoutUseIsIgnoredSilently() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        host.noUse.add(max);
        // No roll is scripted: a mood roll would fail the test.
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertTrue(api.requests.isEmpty(), "no API call");
        assertTrue(host.broadcasts.isEmpty(), "no reply and no typing line");
        assertTrue(host.toPlayers.isEmpty(), "not even a grey notice");
        assertEquals(0, limits.cooldownRemaining(max, false), "no cooldown");
        assertEquals(0.0, usage.spentToday(), 1e-12, "no budget");
        assertEquals(List.of(), logRows());
    }

    @Test
    void privateMessageWithoutUseGetsTheBlockedNotice() throws Exception {
        start();
        host.noUse.add(max);
        ask(max, Channel.PRIVATE, Q);
        settle();
        assertTrue(api.requests.isEmpty());
        assertEquals(List.of(config.messages().blocked()), greyNotices(max));
        assertEquals(0, limits.cooldownRemaining(max, false));
    }

    @Test
    void replyAfterLosingUseGetsTheBlockedNotice() throws Exception {
        // /r goes through the same PRIVATE path as /msg. The permission can be revoked between.
        start();
        dice.rolls.add(0.9);
        api.willReturn(reply("hi"));
        ask(max, Channel.PRIVATE, Q);
        settle();
        host.toPlayers.clear();
        host.noUse.add(max);
        ask(max, Channel.PRIVATE, "und weiter?");
        settle();
        assertEquals(1, api.requests.size());
        assertEquals(List.of(config.messages().blocked()), greyNotices(max));
    }

    @Test
    void playerWithUseIsUnaffected() throws Exception {
        start();
        host.noUse.add(anna);
        dice.rolls.add(0.9);
        api.willReturn(reply("jo"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(List.of("jo"), publicLines());
        assertEquals(1, api.requests.size());
    }

    // ---- public reply survives logout (fix-2 C7) -------------------------------------------

    @Test
    void publicReplyIsStillSentWhenTheAskerLeftDuringTheCall() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PUBLIC, Q);
        awaitUntil(() -> !api.requests.isEmpty());
        host.online.remove(max);
        held.complete(reply("eins\nzwei"));
        settle();
        assertEquals(List.of("eins", "zwei"), publicLines());
        assertFalse(limits.inFlight(max));
        assertEquals(List.of(new ChatTurn(Q, "eins\nzwei")), history(max));
        assertEquals(3, limits.availableGlobal());
    }

    @Test
    void privateReplyIsStillDroppedWhenTheAskerLeftDuringTheCall() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PRIVATE, Q);
        awaitUntil(() -> !api.requests.isEmpty());
        host.online.remove(max);
        held.complete(reply("geheim"));
        settle();
        assertTrue(host.toPlayers.isEmpty());
        assertTrue(host.broadcasts.isEmpty());
        assertFalse(limits.inFlight(max));
        assertEquals(3, limits.availableGlobal());
    }

    // ---- clean shutdown (fix-2 A7) ---------------------------------------------------------

    private double dailyUsageCost() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("history.db"));
                var st = c.createStatement();
                var rs = st.executeQuery("SELECT COALESCE(SUM(cost_usd), 0) FROM daily_usage")) {
            return rs.next() ? rs.getDouble(1) : 0.0;
        }
    }

    @Test
    void costOfARequestThatFinishesDuringShutdownIsStored() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PUBLIC, Q);
        awaitUntil(() -> !api.requests.isEmpty());
        Thread late =
                new Thread(
                        () -> {
                            try {
                                Thread.sleep(200);
                            } catch (InterruptedException ignored) {
                            }
                            held.complete(reply("zu spaet"));
                        });
        late.start();
        // The plugin's onDisable sequence: chat first, then the database.
        chat.shutdown(java.time.Duration.ofSeconds(5));
        memory.close();
        late.join();
        assertTrue(dailyUsageCost() > 0, "the cost must have landed in daily_usage");
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void nothingIsSentOrScheduledAfterShutdown() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PUBLIC, Q);
        awaitUntil(() -> !api.requests.isEmpty());
        chat.shutdown(java.time.Duration.ZERO); // gives up waiting at once
        held.complete(reply("eins\nzwei"));
        memory.dbSizeBytes().join();
        assertTrue(host.mainQueue.isEmpty(), "nothing scheduled on the main thread");
        host.runMainTasks();
        assertTrue(host.broadcasts.isEmpty());
        assertTrue(host.timedTasks.isEmpty());
        // The usage write still happens: it does not need the main thread.
        memory.dbSizeBytes().join();
        assertTrue(dailyUsageCost() > 0);
    }

    @Test
    void requestsAfterShutdownAreDropped() throws Exception {
        start();
        chat.shutdown(java.time.Duration.ZERO);
        ask(max, Channel.PRIVATE, Q);
        host.runMainTasks();
        assertTrue(api.requests.isEmpty());
        assertTrue(host.toPlayers.isEmpty());
    }

    // ---- failures, refusals, role breaks --------------------------------------------------

    @Test
    void apiFailureGivesAGreyNoticeNoPairAndAnOutcomeRow() throws Exception {
        start();
        dice.rolls.add(0.9);
        api.willReturn(new ApiResult.Failure(ApiResult.Kind.TIMEOUT, "request timed out", null));
        ask(max, Channel.PRIVATE, Q);
        settle();

        assertEquals(List.of(config.messages().error()), greyNotices(max));
        assertTrue(whispers(max).stream().noneMatch(w -> w.contains("incoming")));
        assertTrue(history(max).isEmpty());
        assertEquals(List.of("ANSWER/error_timeout"), logRows());
        assertFalse(limits.inFlight(max));
        assertEquals(3, limits.availableGlobal());
    }

    @Test
    void invalidKeyAndNoKeyShowTheOfflineNotice() throws Exception {
        start();
        dice.rolls.add(0.9);
        dice.rolls.add(0.9);
        api.willReturn(new ApiResult.Failure(ApiResult.Kind.INVALID_KEY, "HTTP 401", null));
        api.willReturn(new ApiResult.Failure(ApiResult.Kind.NO_KEY, "no API key", null));
        ask(max, Channel.PRIVATE, Q);
        settle();
        ask(max, Channel.PRIVATE, Q);
        settle();
        assertEquals(
                List.of(config.messages().offline(), config.messages().offline()), greyNotices(max));
        assertEquals(List.of("ANSWER/error_invalid_key", "ANSWER/error_no_key"), logRows());
    }

    @Test
    void apiRefusalUsesAPoolLineAndLeavesNoPair() throws Exception {
        start();
        dice.rolls.add(0.9);
        api.willReturn(new ApiResult.Success("", true, new UsageRecord(50, 0, 0, 0, 0), "req_r"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(List.of("na"), publicLines());
        assertTrue(history(max).isEmpty());
        assertEquals(List.of("ANSWER/api_refusal"), logRows());
    }

    @Test
    void roleBreakIsReplacedByAPoolLineAndTheReplacementIsStored() throws Exception {
        start();
        dice.rolls.add(0.9);
        api.willReturn(reply("als KI kann ich dir dabei leider nicht helfen"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(List.of("na"), publicLines());
        assertEquals(List.of(new ChatTurn(Q, "na")), history(max));
        assertEquals(List.of("ANSWER/role_break"), logRows());
    }

    @Test
    void twoPlayersAtOnceGetTheirOwnAnswersWithoutInterleaving() throws Exception {
        start();
        dice.rolls.add(0.9);
        dice.rolls.add(0.9);
        api.willReturn(reply("max eins\nmax zwei"));
        api.willReturn(reply("anna eins\nanna zwei"));
        ask(max, Channel.PUBLIC, "claude a");
        ask(anna, Channel.PUBLIC, "claude b");
        settle();
        List<String> lines = publicLines();
        assertEquals(4, lines.size());
        // Each answer is complete before the next one starts.
        assertTrue(
                lines.equals(List.of("max eins", "max zwei", "anna eins", "anna zwei"))
                        || lines.equals(List.of("anna eins", "anna zwei", "max eins", "max zwei")),
                lines.toString());
        assertEquals("claude a", history(max).get(0).user());
        assertEquals("claude b", history(anna).get(0).user());
        assertEquals("anna eins\nanna zwei", history(anna).get(0).assistant());
    }

    // ---- audit fixes ----------------------------------------------------------------------

    private static ApiResult.Failure overloaded() {
        return new ApiResult.Failure(ApiResult.Kind.OVERLOADED, "HTTP 529", null);
    }

    @Test
    void redirectThenFailedFollowUpStillGetsAnAnswerNext() throws Exception {
        UUID sanax = UUID.randomUUID();
        host.online.put(sanax, "_Sanax");
        start();
        dice.rolls.add(0.15);
        dice.rolls.add(0.0);
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag());

        api.willReturn(overloaded());
        ask(max, Channel.PUBLIC, "claude nochmal");
        settle();
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag(), "no answer came, the flag stays");

        // No roll is scripted: the next request must be answered without rolling.
        api.willReturn(reply("na gut"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
    }

    @Test
    void failedAnswerAfterARefuseKeepsTheFlag() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        api.willReturn(new ApiResult.Failure(ApiResult.Kind.TIMEOUT, "request timed out", null));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag());
        // Still no roll: the next request is answered.
        api.willReturn(reply("na gut"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
    }

    @Test
    void failedUnexpectedErrorAlsoKeepsTheFlag() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        api.script.add(CompletableFuture.failedFuture(new IllegalStateException("boom")));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag());
    }

    @Test
    void noKeyGetsTheOfflineNoticeBeforeTheMoodRoll() throws Exception {
        start();
        api.key = false;
        // Rolls that would be REFUSE and REDIRECT are scripted: none may be consumed.
        for (int i = 0; i < 10; i++) {
            dice.rolls.add(i % 2 == 0 ? 0.05 : 0.2);
        }
        for (int i = 0; i < 10; i++) {
            ask(max, i % 2 == 0 ? Channel.PUBLIC : Channel.PRIVATE, Q);
            settle();
        }
        assertEquals(10, dice.rolls.size(), "the mood must not roll without a key");
        assertEquals(10, greyNotices(max).size());
        assertTrue(greyNotices(max).stream().allMatch(config.messages().offline()::equals));
        assertTrue(mood.snapshot().isEmpty());
        assertTrue(publicLines().isEmpty());
        assertTrue(history(max).isEmpty());
        assertTrue(api.requests.isEmpty());
        assertFalse(limits.inFlight(max));
        assertEquals(3, limits.availableGlobal());
        assertEquals(java.util.Collections.nCopies(10, "ANSWER/error_no_key"), logRows());
    }

    @Test
    void noKeyDoesNotStartTheCooldown() throws Exception {
        overrides.set("limits.cooldown-seconds", 30);
        start();
        api.key = false;
        ask(max, Channel.PRIVATE, Q);
        ask(max, Channel.PRIVATE, Q);
        settle();
        assertEquals(List.of(config.messages().offline(), config.messages().offline()), greyNotices(max));
    }

    @Test
    void typingLineIsSentOncePerInFlightRequest() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PUBLIC, Q);
        awaitUntil(() -> !api.requests.isEmpty());
        for (int i = 0; i < 5; i++) ask(max, Channel.PUBLIC, "claude hallo " + i);
        host.runMainTasks();
        long typing =
                publicLines().stream().filter(config.messages().typing()::contains).count();
        assertEquals(1, typing);
        held.complete(reply("fertig"));
        settle();
        // A new request gets a new typing line again.
        dice.rolls.add(0.9);
        held = api.willHold();
        ask(max, Channel.PUBLIC, Q);
        awaitUntil(() -> api.requests.size() == 2);
        ask(max, Channel.PUBLIC, "claude hallo");
        host.runMainTasks();
        held.complete(reply("fertig 2"));
        settle();
        assertEquals(
                2, publicLines().stream().filter(config.messages().typing()::contains).count());
    }

    @Test
    void typingLinesNeverPushPaidAnswersOutOfTheQueue() throws Exception {
        List<UUID> others = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            UUID p = UUID.randomUUID();
            host.online.put(p, "P" + i);
            others.add(p);
        }
        overrides.set("limits.max-concurrent", 10);
        start();
        for (int i = 0; i < 7; i++) dice.rolls.add(0.9);
        // Anna's answer is playing, so everything else waits in the public queue.
        api.willReturn(reply("anna eins\nanna zwei"));
        ask(anna, Channel.PUBLIC, "claude a");
        awaitUntil(() -> !host.broadcasts.isEmpty());
        for (int i = 0; i < 5; i++) {
            api.willReturn(reply("antwort " + (i + 1)));
            ask(others.get(i), Channel.PUBLIC, "claude frage " + i);
        }
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PUBLIC, "claude frage max");
        awaitUntil(() -> api.requests.size() == 7);
        awaitUntil(() -> others.stream().allMatch(p -> !history(p).isEmpty()));
        for (int i = 0; i < 5; i++) ask(max, Channel.PUBLIC, "claude");
        host.runMainTasks();
        // Let the queue drain by one answer, so that Max's own answer fits in afterwards.
        while (!publicLines().contains("antwort 1")) {
            Runnable timed = host.pollTimed();
            assertNotNull(timed);
            timed.run();
        }
        held.complete(reply("antwort max"));
        settle();
        List<String> lines = publicLines();
        for (int i = 1; i <= 5; i++) assertTrue(lines.contains("antwort " + i), "lost: " + lines);
        assertTrue(lines.contains("antwort max"), "lost: " + lines);
    }

    @Test
    void roleBreakIsFoundAcrossLinesAndMarkup() throws Exception {
        start();
        String[] samples = {
            "tut mir leid\naber des sag i dir ned",
            "lass uns lieber\nnett bleiben",
            "ich kann dir dabei **nicht** helfen",
            "ich kann dir dabei <bold>nicht</bold> helfen",
            "ich kann dir dabei\n  nicht\thelfen",
        };
        for (String sample : samples) {
            dice.rolls.add(0.9);
            api.willReturn(reply(sample));
            ask(max, Channel.PUBLIC, Q);
            settle();
        }
        assertEquals(List.of("na", "na", "na", "na", "na"), publicLines());
        assertEquals(
                List.of(
                        "ANSWER/role_break",
                        "ANSWER/role_break",
                        "ANSWER/role_break",
                        "ANSWER/role_break",
                        "ANSWER/role_break"),
                logRows());
    }

    @Test
    void harmlessMultiLineReplyIsNotARoleBreak() throws Exception {
        start();
        dice.rolls.add(0.9);
        api.willReturn(reply("ich kann dir da schon helfen\nauf <b>höhe</b> 15 im **nether**"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(List.of("ANSWER/ok"), logRows());
    }

    // ---- conversation window (spec 3.5) ---------------------------------------------------

    /** A public message through the real routing: trigger word, else an open window. */
    private void say(UUID who, String text) {
        chat.handlePublic(new ClaudeRequest(who, host.online.get(who), text, Channel.PUBLIC));
    }

    /** A triggered ANSWER that is answered with "hi": afterwards the player has an open window. */
    private void openWindow(UUID who) throws Exception {
        openWindow(who, "hi");
    }

    /** Like {@link #openWindow(UUID)} with another reply, for two players in one test (no repeat). */
    private void openWindow(UUID who, String replyText) throws Exception {
        dice.rolls.add(0.9);
        api.willReturn(reply(replyText));
        say(who, "claude hallo");
        settle();
        assertTrue(windows.isOpen(who));
    }

    @Test
    void aPublicReplyOpensAWindowAndFollowUpsAreContinueWithoutRolling() throws Exception {
        start();
        openWindow(max);

        // No roll is scripted: CONTINUE must never roll.
        api.willReturn(reply("gut"));
        say(max, "und wie gehts dir");
        settle();

        String turn = api.requests.get(1).userTurn();
        assertTrue(turn.startsWith("[mode: CONTINUE]"), turn);
        assertTrue(turn.endsWith("[message from Max]\nund wie gehts dir"), turn);
        assertEquals(List.of("hi", "gut"), publicLines());
        assertEquals(
                List.of(new ChatTurn("claude hallo", "hi"), new ChatTurn("und wie gehts dir", "gut")),
                history(max));
        assertEquals(List.of("ANSWER/ok", "CONTINUE/ok"), logRows());
    }

    @Test
    void withoutAReplyThereIsNoWindow() throws Exception {
        start();
        say(max, "und wie gehts dir"); // an unscripted API call would fail the test
        settle();
        assertTrue(api.requests.isEmpty());
        assertTrue(publicLines().isEmpty());
    }

    @Test
    void everyPublicModeOpensAWindow() throws Exception {
        UUID sanax = UUID.randomUUID();
        host.online.put(sanax, "_Sanax");
        start();
        // REFUSE (local)
        dice.rolls.add(0.05);
        say(max, "claude a");
        settle();
        assertTrue(windows.isOpen(max), "REFUSE");
        // REDIRECT (local)
        dice.rolls.add(0.15);
        dice.rolls.add(0.0);
        say(anna, "claude b");
        settle();
        assertTrue(windows.isOpen(anna), "REDIRECT");
        // DERAIL
        UUID eva = UUID.randomUUID();
        host.online.put(eva, "Eva");
        dice.rolls.add(0.22);
        api.willReturn(reply("video"));
        say(eva, "claude c");
        settle();
        assertTrue(windows.isOpen(eva), "DERAIL");
        // CONTINUE keeps it open (covered by the extension test) and an ANSWER opens it.
        UUID tom = UUID.randomUUID();
        host.online.put(tom, "Tom");
        dice.rolls.add(0.9);
        api.willReturn(reply("jo"));
        say(tom, "claude d");
        settle();
        assertTrue(windows.isOpen(tom), "ANSWER");
    }

    @Test
    void whispersAndSystemMessagesOpenNoWindow() throws Exception {
        overrides.set("limits.max-concurrent", 1);
        start();
        // A whisper reply is not public.
        dice.rolls.add(0.9);
        api.willReturn(reply("hi"));
        ask(max, Channel.PRIVATE, "claude hallo");
        settle();
        assertFalse(windows.isOpen(max));
        // Error notice.
        dice.rolls.add(0.9);
        api.willReturn(overloaded());
        say(max, "claude hallo");
        settle();
        assertFalse(windows.isOpen(max), "error");
        // Busy notice: Anna holds the only slot.
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        say(anna, "claude hallo");
        awaitUntil(() -> api.requests.size() == 3);
        dice.rolls.add(0.9);
        say(max, "claude hallo");
        host.runMainTasks();
        assertFalse(windows.isOpen(max), "busy");
        held.complete(reply("fertig"));
        settle();
        assertFalse(windows.isOpen(max));
        assertTrue(windows.isOpen(anna));
    }

    @Test
    void aStillTypingLineOpensNothing() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        say(max, "claude hallo");
        awaitUntil(() -> !api.requests.isEmpty());
        say(max, "claude noch was"); // in flight: gets a typing line
        host.runMainTasks();
        host.runMainTasks();
        assertTrue(windows.snapshot().isEmpty(), "nothing opened by the typing line");
        held.complete(reply("fertig"));
        settle();
    }

    @Test
    void aReplyExtendsTheWindowAndItEndsAfterTheTimeout() throws Exception {
        start();
        openWindow(max);
        clock.now = clock.now.plusSeconds(50);
        api.willReturn(reply("gut"));
        say(max, "und");
        settle();
        // 50 s after the first reply, and 100 s after it: the CONTINUE reply restarted the 60 s.
        clock.now = clock.now.plusSeconds(50);
        assertTrue(windows.isOpen(max), "extended by the reply");
        api.willReturn(reply("jo"));
        say(max, "noch was");
        settle();
        assertEquals(2, api.requests.size() - 1);
        clock.now = clock.now.plusSeconds(61);
        assertFalse(windows.isOpen(max), "timed out");
        say(max, "hallo?"); // no API call is scripted
        settle();
        assertEquals(3, api.requests.size());
    }

    @Test
    void theWindowIsMeasuredFromTheLastLineOfTheReply() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        say(max, "claude hallo");
        awaitUntil(() -> !api.requests.isEmpty());
        clock.now = clock.now.plusSeconds(100); // a very slow API call
        held.complete(reply("eins\nzwei"));
        settle();
        // The window started when "zwei" was sent, not when the question was asked.
        assertTrue(windows.isOpen(max));
        assertEquals(60, windows.snapshot().get(0).secondsLeft());
    }

    @Test
    void theWindowEndsAfterMaxTurns() throws Exception {
        overrides.set("conversation.max-turns", 2);
        start();
        openWindow(max);
        for (int i = 0; i < 2; i++) {
            api.willReturn(reply("jo" + i));
            say(max, "weiter " + i);
            settle();
        }
        assertFalse(windows.isOpen(max));
        say(max, "und noch eins");
        settle();
        assertEquals(3, api.requests.size());
        assertEquals(List.of("hi", "jo0", "jo1"), publicLines());
    }

    @Test
    void aTriggeredMessageStartsAFreshWindowWithTheCounterAtZero() throws Exception {
        overrides.set("conversation.max-turns", 2);
        start();
        openWindow(max);
        api.willReturn(reply("jo0"));
        say(max, "weiter");
        settle();
        assertEquals(1, windows.snapshot().get(0).turns());
        // Triggered again: rolls as always and resets the counter with its reply.
        dice.rolls.add(0.9);
        api.willReturn(reply("hi2"));
        say(max, "claude nochmal");
        settle();
        assertEquals(0, windows.snapshot().get(0).turns());
        for (int i = 0; i < 2; i++) {
            api.willReturn(reply("x" + i));
            say(max, "weiter " + i);
            settle();
        }
        assertFalse(windows.isOpen(max));
        assertEquals(5, api.requests.size());
    }

    @Test
    void aMessageNamingAnotherOnlinePlayerIsAnOrdinaryContinueRequest() throws Exception {
        start();
        openWindow(max);
        api.willReturn(reply("<<skip>>"));
        say(max, "anna kommst du");
        settle();
        assertEquals(2, api.requests.size(), "routed to the model, which decides");
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: CONTINUE]"));
        assertTrue(windows.isOpen(max), "naming somebody does not end the window");
        api.willReturn(reply("jo"));
        say(max, "anna wo bist du eigentlich");
        settle();
        assertEquals(List.of("hi", "jo"), publicLines());
        assertEquals(List.of("ANSWER/ok", "CONTINUE/skip", "CONTINUE/ok"), logRows());
    }

    @Test
    void skipSendsNothingStoresNoPairBooksTheCostAndKeepsTheWindowOpen() throws Exception {
        start();
        openWindow(max);
        double before = usage.spentToday();
        api.willReturn(reply("<<skip>>"));
        say(max, "krass");
        settle();

        assertEquals(List.of("hi"), publicLines(), "nothing was sent");
        assertEquals(List.of(new ChatTurn("claude hallo", "hi")), history(max), "no pair stored");
        assertEquals(List.of("ANSWER/ok", "CONTINUE/skip"), logRows());
        assertTrue(usage.spentToday() > before, "the call is paid for");
        assertTrue(windows.isOpen(max), "one skip does not end the window");
        assertTrue(limits.inFlightPlayers().isEmpty());
        assertTrue(host.toPlayers.isEmpty(), "no notice either");
    }

    @Test
    void aQuestionAfterASkipIsStillAnswered() throws Exception {
        start();
        openWindow(max);
        api.willReturn(reply("<<skip>>"));
        say(max, "krass");
        settle();
        api.willReturn(reply("jo"));
        say(max, "wie viel schaden macht ein dia schwert");
        settle();
        assertEquals(List.of("hi", "jo"), publicLines());
        assertEquals(List.of("ANSWER/ok", "CONTINUE/skip", "CONTINUE/ok"), logRows());
    }

    @Test
    void anyNumberOfSkipsInARowKeepTheWindowOpen() throws Exception {
        start();
        openWindow(max);
        for (String text : List.of("krass", "lol", "ok", "hm")) {
            api.willReturn(reply("<<skip>>"));
            say(max, text);
            settle();
            assertTrue(windows.isOpen(max), "after '" + text + "'");
        }
        api.willReturn(reply("jo"));
        say(max, "wie geht das");
        settle();
        assertEquals(List.of("hi", "jo"), publicLines());
        assertEquals(
                List.of("ANSWER/ok", "CONTINUE/skip", "CONTINUE/skip", "CONTINUE/skip", "CONTINUE/skip", "CONTINUE/ok"),
                logRows());
    }

    @Test
    void skipsCountAgainstMaxTurnsAndCloseTheWindowThere() throws Exception {
        overrides.set("conversation.max-turns", 3);
        start();
        openWindow(max);
        for (int i = 0; i < 3; i++) {
            api.willReturn(reply("<<skip>>"));
            say(max, "krass");
            settle();
        }
        assertFalse(windows.isOpen(max), "3 skips used up max-turns 3");
        say(max, "hallo?");
        settle();
        assertEquals(4, api.requests.size(), "no request after the window closed");
    }

    @Test
    void aSkipDoesNotExtendTheWindowSoTheTimeoutStillCloses() throws Exception {
        start();
        openWindow(max);
        clock.now = clock.now.plusSeconds(40);
        api.willReturn(reply("<<skip>>"));
        say(max, "krass");
        settle();
        assertTrue(windows.isOpen(max));
        clock.now = clock.now.plusSeconds(21); // 61 s after Claude's reply
        assertFalse(windows.isOpen(max));
    }

    @Test
    void skipAnywhereInAContinueReplyCountsAsSkip() throws Exception {
        start();
        openWindow(max);
        api.willReturn(reply("na gut\n<<skip>>"));
        say(max, "komm dc");
        settle();
        assertEquals(List.of("hi"), publicLines());
        assertEquals("CONTINUE/skip", logRows().get(1));
    }

    @Test
    void skipInAnswerIsAFailedAnswerNothingSentNoPairNoWindow() throws Exception {
        start();
        double before = usage.spentToday();
        dice.rolls.add(0.9);
        api.willReturn(reply("jo\n<<skip>>"));
        say(max, "claude hallo");
        settle();
        assertEquals(List.of(), publicLines());
        assertTrue(host.toPlayers.isEmpty(), "no grey notice either");
        assertEquals(List.of(), history(max), "no pair");
        assertEquals(List.of("ANSWER/skip_outside_continue"), logRows());
        assertTrue(usage.spentToday() > before, "the call is paid for");
        assertFalse(windows.isOpen(max), "no window");
        assertTrue(limits.inFlightPlayers().isEmpty());
        assertEquals(3, limits.availableGlobal(), "the permit is released");
        assertTrue(
                diagnostics.lastErrors().get(0).contains("skip_outside_continue"),
                "visible in /claudechat debug");
    }

    @Test
    void skipInDerailIsAFailedAnswerToo() throws Exception {
        start();
        dice.rolls.add(0.22); // derail band
        api.willReturn(reply("<<skip>>"));
        say(max, "claude hallo");
        settle();
        assertEquals(List.of(), publicLines());
        assertEquals(List.of(), history(max));
        assertEquals(List.of("DERAIL/skip_outside_continue"), logRows());
        assertFalse(windows.isOpen(max));
    }

    @Test
    void skipOutsideContinueKeepsTheRefuseFlag() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag());
        clock.now = clock.now.plusSeconds(10);
        api.willReturn(reply("<<skip>>")); // no roll scripted: ANSWER without rolling
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag(), "flag survives");
        clock.now = clock.now.plusSeconds(10);
        api.willReturn(reply("na gut"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
        assertEquals(
                List.of("REFUSE/local", "ANSWER/skip_outside_continue", "ANSWER/ok"), logRows());
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.flag() != null));
    }

    @Test
    void skipOutsideContinueKeepsTheRedirectFlag() throws Exception {
        host.online.put(UUID.randomUUID(), "_Sanax");
        start();
        dice.rolls.add(0.15);
        dice.rolls.add(0.0);
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag());
        clock.now = clock.now.plusSeconds(10);
        api.willReturn(reply("<<skip>>"));
        ask(max, Channel.PUBLIC, "claude nochmal");
        settle();
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag(), "flag survives");
        clock.now = clock.now.plusSeconds(10);
        api.willReturn(reply("ok"));
        ask(max, Channel.PUBLIC, "claude nochmal");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
        assertEquals(
                List.of("REDIRECT/local", "ANSWER/skip_outside_continue", "ANSWER/ok"), logRows());
    }

    @Test
    void anotherPlayersUntriggeredMessageIsNotARequest() throws Exception {
        start();
        openWindow(max);
        say(anna, "und wie gehts dir"); // no API call is scripted
        settle();
        assertEquals(1, api.requests.size());
        assertTrue(windows.isOpen(max));
        assertFalse(windows.isOpen(anna));
    }

    @Test
    void anUntriggeredMessageWhileARequestIsInFlightIsIgnoredSilently() throws Exception {
        start();
        openWindow(max);
        CompletableFuture<ApiResult> held = api.willHold();
        say(max, "und");
        awaitUntil(() -> api.requests.size() == 2);
        int broadcasts = host.broadcasts.size();
        say(max, "noch was"); // in flight: no typing line, no notice, no request
        host.runMainTasks();
        host.runMainTasks();
        assertEquals(2, api.requests.size());
        assertEquals(broadcasts, host.broadcasts.size());
        assertTrue(host.toPlayers.isEmpty());
        held.complete(reply("fertig"));
        settle();
        assertEquals(List.of("hi", "fertig"), publicLines());
    }

    @Test
    void noCooldownInsideTheWindow() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        start();
        openWindow(max);
        assertEquals(5, limits.cooldownRemaining(max, false), "the triggered request started it");
        // Two seconds later the cooldown still runs, but CONTINUE does not look at it.
        clock.now = clock.now.plusSeconds(2);
        api.willReturn(reply("gut"));
        say(max, "und");
        settle();
        assertEquals(2, api.requests.size());
        // CONTINUE did not restart it: 6 s after the triggered request it is over.
        clock.now = clock.now.plusSeconds(4);
        assertEquals(0, limits.cooldownRemaining(max, false));
        // And a cooldown that is running does not block CONTINUE either.
        clock.now = clock.now.plusSeconds(0);
        dice.rolls.add(0.9);
        api.willReturn(reply("hi2"));
        say(max, "claude nochmal"); // triggered: starts the cooldown again
        settle();
        assertTrue(limits.cooldownRemaining(max, false) > 0);
        api.willReturn(reply("gut2"));
        say(max, "und");
        settle();
        assertEquals(4, api.requests.size());
    }

    @Test
    void blockedPlayersNoPermissionBudgetAndCapacityStaySilent() throws Exception {
        overrides.set("limits.max-concurrent", 1);
        start();
        openWindow(max);
        openWindow(anna, "hi anna");

        // No permission.
        host.noUse.add(max);
        say(max, "und");
        settle();
        host.noUse.remove(max);
        // Blocked.
        memory.block(max, "Max").join();
        say(max, "und");
        settle();
        memory.unblock(max).join();
        // Budget.
        usage.record(new UsageRecord(2_000_000, 0, 0, 0, 0));
        assertTrue(usage.blocked());
        say(max, "und");
        settle();
        assertEquals(2, api.requests.size(), "no request for any of them");
        assertTrue(host.toPlayers.isEmpty(), "and no notice");
        assertTrue(host.toAdmins.isEmpty(), "not even the admin notice");
        assertTrue(limits.inFlightPlayers().isEmpty());
        assertEquals(1, limits.availableGlobal());
    }

    @Test
    void aFullServerIsSilentForFollowUps() throws Exception {
        overrides.set("limits.max-concurrent", 1);
        start();
        openWindow(max);
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        say(anna, "claude hallo");
        awaitUntil(() -> api.requests.size() == 2);
        say(max, "und"); // the only slot is taken
        host.runMainTasks();
        assertEquals(2, api.requests.size());
        assertTrue(host.toPlayers.isEmpty());
        assertFalse(limits.inFlight(max));
        assertTrue(windows.isOpen(max), "the window is untouched");
        held.complete(reply("fertig"));
        settle();
    }

    @Test
    void aFailedFollowUpIsSilentToo() throws Exception {
        start();
        openWindow(max);
        api.willReturn(overloaded());
        say(max, "und");
        settle();
        assertTrue(host.toPlayers.isEmpty());
        assertEquals(List.of("ANSWER/ok", "CONTINUE/error_overloaded"), logRows());
    }

    @Test
    void quittingAndResettingEndTheWindow() throws Exception {
        start();
        openWindow(max);
        chat.playerQuit(max);
        say(max, "und");
        settle();
        assertEquals(1, api.requests.size());
        openWindow(max, "hi nochmal");
        windows.close(max); // what /claudechat reset does
        say(max, "und");
        settle();
        assertEquals(2, api.requests.size());
    }

    @Test
    void aReplyForAPlayerWhoLeftOpensNoWindow() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        say(max, "claude hallo");
        awaitUntil(() -> !api.requests.isEmpty());
        host.online.remove(max);
        chat.playerQuit(max);
        held.complete(reply("hi"));
        settle();
        assertEquals(List.of("hi"), publicLines(), "public replies are still sent");
        assertFalse(windows.isOpen(max));
    }

    @Test
    void aSkippedContinueLeavesThePendingFlagAndASentOneConsumesIt() throws Exception {
        start();
        dice.rolls.add(0.05); // refuse: flag + window
        say(max, "claude was ist ein ghast");
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag());

        api.willReturn(reply("<<skip>>"));
        say(max, "komm dc");
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag(), "skip leaves the flag");
        // A triggered request is still answered without rolling.
        api.willReturn(reply("ein mob"));
        say(max, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.flag() != null));

        // Now the other way round: refuse, then a CONTINUE that is answered consumes the flag.
        UUID eva = UUID.randomUUID();
        host.online.put(eva, "Eva");
        dice.rolls.add(0.05);
        say(eva, "claude was ist ein ghast");
        settle();
        api.willReturn(reply("ein anderer mob"));
        say(eva, "und");
        settle();
        assertTrue(api.requests.get(2).userTurn().startsWith("[mode: CONTINUE]"));
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.player().equals(eva) && st.flag() != null));
    }

    @Test
    void refuseThenAFollowUpWithoutTheTriggerWordIsAnAnswerToTheModel() throws Exception {
        start();
        dice.rolls.add(0.05);
        say(max, "claude wie bekomm ich netherite");
        settle();
        api.willReturn(reply("höhe 15"));
        say(max, "bitte sag schon");
        settle();
        // The model sees the refusal as a history pair.
        assertEquals(List.of(new ChatTurn(Q, "na")), api.requests.get(0).history());
        assertTrue(api.requests.get(0).userTurn().startsWith("[mode: CONTINUE]"));
    }

    @Test
    void disabledChatWordTriggerIgnoresEverything() throws Exception {
        overrides.set("triggers.chat-word", false);
        start();
        say(max, "claude hallo");
        settle();
        assertTrue(api.requests.isEmpty());
    }

    // ---- follow-ups collected while a request is in flight (fix-5, spec 3.5) ---------------

    /** Opens Max's window, then holds a CONTINUE request ("krass"). Returns its future. */
    private CompletableFuture<ApiResult> holdFirstContinue() throws Exception {
        openWindow(max);
        CompletableFuture<ApiResult> held = api.willHold();
        say(max, "krass");
        awaitUntil(() -> api.requests.size() == 2);
        return held;
    }

    @Test
    void followUpsDuringInFlightAreCollectedInOrderAndSentAsOneContinue() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "eins");
        say(max, "zwei");
        host.runMainTasks();
        assertEquals(2, api.requests.size(), "no second request in parallel");
        assertTrue(host.toPlayers.isEmpty() && greyNotices(max).isEmpty(), "no typing line, no notice");
        api.willReturn(reply("ok beides"));
        held.complete(reply("na gut"));
        settle();
        assertEquals(3, api.requests.size());
        String turn = api.requests.get(2).userTurn();
        assertTrue(turn.startsWith("[mode: CONTINUE]"), turn);
        assertTrue(turn.endsWith("[message from Max]\neins\nzwei"), turn);
        assertEquals(List.of("hi", "na gut", "ok beides"), publicLines());
    }

    @Test
    void atMostThreeAreCollectedAndTheOldestIsDropped() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        for (String t : List.of("a", "b", "c", "d")) say(max, t);
        host.runMainTasks();
        api.willReturn(reply("jo"));
        held.complete(reply("na gut"));
        settle();
        assertTrue(api.requests.get(2).userTurn().endsWith("[message from Max]\nb\nc\nd"));
    }

    @Test
    void collectedFollowUpsAreDiscardedWhenTheWindowClosedMeanwhile() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "eins");
        host.runMainTasks();
        clock.now = clock.now.plusSeconds(120); // window timed out while the request ran
        held.complete(reply("<<skip>>")); // a skip does not extend it
        settle();
        assertEquals(2, api.requests.size(), "nothing was sent");
        assertFalse(windows.isOpen(max));
    }

    @Test
    void collectedFollowUpsAreDiscardedOnQuitAndReset() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "eins");
        host.runMainTasks();
        chat.playerQuit(max);
        windows.open(max); // a fresh window must not bring the old messages back
        held.complete(reply("na gut"));
        settle();
        assertEquals(2, api.requests.size());
    }

    @Test
    void theRealCaseASkippedKrassDoesNotLoseTheQuestionTypedDuringIt() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "wie lange dauert das");
        host.runMainTasks();
        api.willReturn(reply("zehn minuten"));
        held.complete(reply("<<skip>>"));
        settle();
        assertEquals(3, api.requests.size());
        String turn = api.requests.get(2).userTurn();
        assertTrue(turn.startsWith("[mode: CONTINUE]"), turn);
        assertTrue(turn.endsWith("[message from Max]\nwie lange dauert das"), turn);
        assertEquals(List.of("hi", "zehn minuten"), publicLines());
        assertEquals(List.of("ANSWER/ok", "CONTINUE/skip", "CONTINUE/ok"), logRows());
    }

    @Test
    void theCombinedBatchIsStoredAsOneUserPartAndCountsAsOneTurn() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "eins");
        say(max, "zwei");
        host.runMainTasks();
        api.willReturn(reply("ok beides"));
        held.complete(reply("<<skip>>"));
        settle();
        assertEquals(
                List.of(new ChatTurn("claude hallo", "hi"), new ChatTurn("eins\nzwei", "ok beides")),
                history(max));
        // krass (skip) + batch = 2 turns
        assertEquals(2, windows.snapshot().get(0).turns());
    }

    @Test
    void aTriggeredMessageDuringInFlightIsNotCollectedAndStillGetsTheTypingLine() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "claude noch was");
        host.runMainTasks();
        host.runMainTasks();
        held.complete(reply("na gut"));
        settle();
        assertEquals(2, api.requests.size(), "the triggered message was not turned into a request");
        assertFalse(publicLines().stream().filter(l -> !l.equals("hi") && !l.equals("na gut")).toList().isEmpty(),
                "typing line shown");
    }

    // ---- repetition guard (fix-6, spec 6.4) ----------------------------------------------

    private static final String NOTE = "[note] Your last reply repeated an earlier message. Say it differently.";

    private void askAnswer(UUID who, String text) {
        dice.rolls.add(0.9);
        say(who, text);
    }

    @Test
    void aRepeatToTheSamePlayerIsRetriedOnceWithTheNoteAsTheLastLine() throws Exception {
        start();
        api.willReturn(reply("höhe 15 im nether"));
        askAnswer(max, "claude wo ist ancient debris");
        settle();
        api.willReturn(reply("Höhe 15 im Nether!")); // same after normalising
        api.willReturn(reply("graben auf 15"));
        askAnswer(max, "claude nochmal bitte");
        settle();

        assertEquals(3, api.requests.size(), "one retry");
        String first = api.requests.get(1).userTurn();
        String retry = api.requests.get(2).userTurn();
        assertFalse(first.contains("[note]"), first);
        assertTrue(retry.endsWith("\n" + NOTE), retry);
        assertEquals(first + "\n" + NOTE, retry, "same turn plus the note line");
        assertEquals(api.requests.get(1).history(), api.requests.get(2).history());
        assertEquals(List.of("höhe 15 im nether", "graben auf 15"), publicLines());
        assertEquals(List.of("ANSWER/ok", "ANSWER/repeat", "ANSWER/ok"), logRows());
    }

    @Test
    void aRepeatOfAPublicLineSaidToAnotherPlayerIsRetried() throws Exception {
        start();
        api.willReturn(reply("höhe 15 im nether"));
        askAnswer(max, "claude wo ist ancient debris");
        settle();
        api.willReturn(reply("höhe 15 im nether"));
        api.willReturn(reply("keine ahnung ehrlich"));
        askAnswer(anna, "claude und du anna");
        settle();
        assertEquals(3, api.requests.size());
        assertTrue(api.requests.get(2).userTurn().endsWith(NOTE));
        assertEquals(List.of("höhe 15 im nether", "keine ahnung ehrlich"), publicLines());
    }

    @Test
    void aPrivateLineRepeatedInPublicToTheSamePlayerIsRetriedButNotForAnotherPlayer() throws Exception {
        start();
        api.willReturn(reply("die zahl ist 42"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude was ist die zahl");
        settle();
        // Anna did not get that line and it was not public: no retry.
        api.willReturn(reply("die zahl ist 42"));
        askAnswer(anna, "claude was ist die zahl");
        settle();
        assertEquals(2, api.requests.size());
        // Max gets it again: retried.
        api.willReturn(reply("die zahl ist 42"));
        api.willReturn(reply("zweiundvierzig"));
        askAnswer(max, "claude nochmal die zahl");
        settle();
        assertEquals(4, api.requests.size());
    }

    @Test
    void aSecondRepeatIsSentAnyway() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(reply("Jo das passt schon!"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(3, api.requests.size(), "exactly one retry");
        assertEquals(List.of("jo das passt schon", "Jo das passt schon!"), publicLines());
        assertEquals(List.of("ANSWER/ok", "ANSWER/repeat", "ANSWER/ok"), logRows());
    }

    @Test
    void noRetryWithoutARepeat() throws Exception {
        start();
        api.willReturn(reply("eins"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("zwei"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(2, api.requests.size());
        assertEquals(List.of("ANSWER/ok", "ANSWER/ok"), logRows());
    }

    @Test
    void oneRepeatedLineOfSeveralTriggersTheRetry() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("etwas neues\nJo das passt schon."));
        api.willReturn(reply("ganz anders"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(3, api.requests.size());
    }

    @Test
    void onlyTheLastEightLinesAreRemembered() throws Exception {
        start();
        for (int i = 0; i < 9; i++) {
            api.willReturn(reply("das ist zeile " + i));
            askAnswer(max, "claude frage " + i);
            settle();
        }
        api.willReturn(reply("das ist zeile 0")); // pushed out
        askAnswer(max, "claude noch eine");
        settle();
        assertEquals(10, api.requests.size(), "no retry for line 0");
        api.willReturn(reply("das ist zeile 5")); // still in
        api.willReturn(reply("neu"));
        askAnswer(max, "claude und noch eine");
        settle();
        assertEquals(12, api.requests.size());
    }

    @Test
    void aFailingRetrySendsTheOriginalReply() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(new ApiResult.Failure(ApiResult.Kind.OVERLOADED, "529", null));
        askAnswer(max, "claude b");
        settle();
        assertEquals(List.of("jo das passt schon", "jo das passt schon"), publicLines());
        assertTrue(greyNotices(max).isEmpty(), "no error message, a reply was sent");
        assertEquals(List.of("ANSWER/ok", "ANSWER/repeat", "ANSWER/error_overloaded"), logRows());
        assertEquals(List.of(new ChatTurn("claude a", "jo das passt schon"), new ChatTurn("claude b", "jo das passt schon")), history(max));
    }

    @Test
    void anEmptyRetrySendsTheOriginalReply() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(new ApiResult.Success("", true, new UsageRecord(100, 20, 0, 0, 0), "req_2"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(List.of("jo das passt schon", "jo das passt schon"), publicLines());
    }

    @Test
    void bothRequestsAreBookedAndTheHistoryHasNoNote() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        double afterFirst = usage.spentToday();
        assertTrue(afterFirst > 0);
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(reply("na gut dann so"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(afterFirst * 3, usage.spentToday(), 1e-12, "three calls paid for");
        List<ChatTurn> h = history(max);
        assertEquals(List.of(new ChatTurn("claude a", "jo das passt schon"), new ChatTurn("claude b", "na gut dann so")), h);
        assertFalse(h.get(1).user().contains("[note]"));
        // The next request does not see the note either.
        api.willReturn(reply("noch was"));
        askAnswer(max, "claude c");
        settle();
        assertTrue(api.requests.get(api.requests.size() - 1).history().stream()
                .noneMatch(t -> t.user().contains("[note]")));
    }

    @Test
    void theRetryNeedsNoSecondPermitNoCooldownNoTypingLine() throws Exception {
        overrides.set("limits.cooldown-seconds", 5);
        overrides.set("limits.max-concurrent", 1);
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        clock.now = clock.now.plusSeconds(10);
        api.willReturn(reply("jo das passt schon"));
        CompletableFuture<ApiResult> held = api.willHold();
        askAnswer(max, "claude b");
        awaitUntil(() -> api.requests.size() == 3);
        assertEquals(1, limits.availableGlobal(), "the retry takes no permit");
        assertTrue(limits.inFlight(max), "but it keeps the in-flight slot");
        held.complete(reply("anders"));
        settle();
        assertEquals(3, api.requests.size());
        assertEquals(List.of("jo das passt schon", "anders"), publicLines(), "no typing line, no extra message");
        assertFalse(limits.inFlight(max));
        assertEquals(1, limits.availableGlobal());
        // The cooldown started once, at the request: it is over after 5 s.
        assertEquals(5, limits.cooldownRemaining(max, false));
    }

    @Test
    void theRetryCostsNoExtraTurnAgainstMaxTurns() throws Exception {
        overrides.set("conversation.max-turns", 2);
        start();
        openWindow(max, "hi na wie gehts");
        api.willReturn(reply("hi na wie gehts"));
        api.willReturn(reply("jo klar"));
        say(max, "und");
        settle();
        assertTrue(windows.isOpen(max), "one turn used of two, the retry counted nothing");
        assertEquals(1, windows.snapshot().get(0).turns());
        api.willReturn(reply("letzte"));
        say(max, "noch was");
        settle();
        assertFalse(windows.isOpen(max), "two turns used");
        assertEquals(List.of("hi na wie gehts", "jo klar", "letzte"), publicLines());
    }

    @Test
    void aRetryThatSkipsInContinueSendsTheOriginal() throws Exception {
        start();
        openWindow(max, "hi na wie gehts");
        api.willReturn(reply("hi na wie gehts"));
        api.willReturn(reply("<<skip>>"));
        say(max, "und");
        settle();
        assertEquals(List.of("hi na wie gehts", "hi na wie gehts"), publicLines());
        assertEquals(List.of("ANSWER/ok", "CONTINUE/repeat", "CONTINUE/skip"), logRows());
        assertTrue(windows.isOpen(max));
        assertEquals(1, windows.snapshot().get(0).turns(), "the retry counts no extra turn");
        assertEquals(
                List.of(new ChatTurn("claude hallo", "hi na wie gehts"), new ChatTurn("und", "hi na wie gehts")),
                history(max));
        assertFalse(limits.inFlight(max));
    }

    @Test
    void aRetryThatSkipsInAnswerSendsTheOriginalToo() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(reply("<<skip>>"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(List.of("jo das passt schon", "jo das passt schon"), publicLines());
        assertEquals(List.of("ANSWER/ok", "ANSWER/repeat", "ANSWER/skip"), logRows());
        assertTrue(greyNotices(max).isEmpty());
        assertTrue(diagnostics.lastErrors().isEmpty(), "not a failed answer any more");
        assertEquals(
                List.of(new ChatTurn("claude a", "jo das passt schon"), new ChatTurn("claude b", "jo das passt schon")),
                history(max));
    }

    @Test
    void aRetrySkipInAnswerStillCostsAndBooksBothCalls() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        double afterFirst = usage.spentToday();
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(reply("<<skip>>"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(afterFirst * 3, usage.spentToday(), 1e-12);
    }

    @Test
    void theRefuseFlagIsConsumedWhenTheRetryAnswerIsSent() throws Exception {
        start();
        refuseThenRepeatedContinue(reply("ganz anders jetzt"));
        assertEquals(List.of("ANSWER/ok", "REFUSE/local", "CONTINUE/repeat", "CONTINUE/ok"), logRows());
        assertEquals("ganz anders jetzt", publicLines().get(publicLines().size() - 1));
    }

    @Test
    void theRefuseFlagIsConsumedWhenTheOriginalIsSentAfterASkippingRetry() throws Exception {
        start();
        refuseThenRepeatedContinue(reply("<<skip>>"));
        assertEquals(List.of("ANSWER/ok", "REFUSE/local", "CONTINUE/repeat", "CONTINUE/skip"), logRows());
        assertEquals("jo das passt schon", publicLines().get(publicLines().size() - 1));
    }

    @Test
    void theRefuseFlagIsConsumedWhenTheOriginalIsSentAfterAFailingRetry() throws Exception {
        start();
        refuseThenRepeatedContinue(new ApiResult.Failure(ApiResult.Kind.OVERLOADED, "529", null));
        assertEquals("jo das passt schon", publicLines().get(publicLines().size() - 1));
    }

    /** Said line, REFUSE (flag set), then a CONTINUE that repeats the line and gets {@code second}. */
    private void refuseThenRepeatedContinue(ApiResult second) throws Exception {
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        dice.rolls.add(0.05); // REFUSE: local pool line, flag REFUSED, window opens
        say(max, "claude b");
        settle();
        assertEquals(MoodService.Flag.REFUSED, mood.snapshot().get(0).flag());
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(second);
        say(max, "und");
        settle();
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.flag() != null), "flag used up");
    }

    @Test
    void theRedirectFlagIsConsumedAfterASkippingRetry() throws Exception {
        host.online.put(UUID.randomUUID(), "_Sanax");
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        dice.rolls.add(0.15); // redirect band
        dice.rolls.add(0.0); // alias
        say(max, "claude b");
        settle();
        assertEquals(MoodService.Flag.REDIRECTED, mood.snapshot().get(0).flag());
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(reply("<<skip>>"));
        say(max, "und");
        settle();
        assertTrue(mood.snapshot().stream().noneMatch(st -> st.flag() != null), "flag used up");
    }

    // ---- repetition guard: short lines and when a line counts as said (fix-7) ---------------

    @Test
    void aOneWordLineRepeatedNeverTriggersARetry() throws Exception {
        start();
        api.willReturn(reply("jo"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("jo"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(2, api.requests.size(), "no retry");
        assertEquals(List.of("jo", "jo"), publicLines());
        assertEquals(List.of("ANSWER/ok", "ANSWER/ok"), logRows());
    }

    @Test
    void aTwoWordLineRepeatedNeverTriggersARetry() throws Exception {
        start();
        api.willReturn(reply("jo passt"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("Jo, passt!"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(2, api.requests.size());
        assertEquals(List.of("ANSWER/ok", "ANSWER/ok"), logRows());
    }

    @Test
    void aThreeWordLineRepeatedTriggersARetry() throws Exception {
        start();
        api.willReturn(reply("jo passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("Jo passt schon!"));
        api.willReturn(reply("anders gesagt"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(3, api.requests.size());
        assertEquals(List.of("ANSWER/ok", "ANSWER/repeat", "ANSWER/ok"), logRows());
    }

    @Test
    void aShortLineNextToARepeatedLongLineStillTriggers() throws Exception {
        start();
        api.willReturn(reply("jo\nund das passt schon"));
        askAnswer(max, "claude a");
        settle();
        api.willReturn(reply("na\nund das passt schon"));
        api.willReturn(reply("anders gesagt"));
        askAnswer(max, "claude b");
        settle();
        assertEquals(3, api.requests.size());
    }

    @Test
    void aLineThatWasDroppedBeforeSendingIsNotRemembered() throws Exception {
        // A whisper whose asker is gone is never sent, so it does not count as said.
        start();
        api.willReturn(reply("die zahl ist 42"));
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(max, Channel.PRIVATE, "claude zahl");
        awaitUntil(() -> api.requests.size() == 1);
        host.online.remove(max);
        held.complete(reply("die zahl ist 42"));
        settle();
        host.online.put(max, "Max");
        api.willReturn(reply("die zahl ist 42"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude zahl nochmal");
        settle();
        assertEquals(2, api.requests.size(), "nothing was said before, so no retry");
    }

    @Test
    void aLineIsRememberedOnlyWhenItIsSent() throws Exception {
        // Two lines, the player (private) leaves after the first: the second was never said.
        start();
        api.willReturn(reply("die erste zeile hier\ndie zweite zeile da"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude was");
        awaitUntil(() -> !host.toPlayers.isEmpty() && host.toPlayers.stream().anyMatch(x -> x.plain().contains("erste")));
        host.online.remove(max);
        settle();
        host.online.put(max, "Max");
        api.willReturn(reply("die zweite zeile da"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude noch mal");
        settle();
        assertEquals(2, api.requests.size(), "the second line was dropped, so it is no repeat");
        api.willReturn(reply("die erste zeile hier"));
        api.willReturn(reply("etwas ganz anderes"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude und jetzt");
        settle();
        assertEquals(4, api.requests.size(), "the first line was sent, so it is a repeat");
    }

    @Test
    void theBuiltInFallbackFormatIsTheBundledDefaultAndRendersLikeAPlayerWithARank() throws Exception {
        start();
        assertEquals(config.chatFormat().publicFormat(), ChatService.DEFAULT_PUBLIC);
        api.willReturn(reply("hi"));
        askAnswer(max, "claude a");
        settle();
        assertEquals("[\u1d00\u026a] Claude \u00bb hi", host.broadcasts.get(0).plain());
    }

    @Test
    void aSkipFirstIsNeverRetriedAndPoolLinesMakeNoCall() throws Exception {
        refusalLine = "na das glaub ich nicht";
        start();
        dice.rolls.add(0.05); // REFUSE: local pool line
        say(max, Q);
        settle();
        assertTrue(api.requests.isEmpty(), "pool lines never call the API, so no guard");
        // The pool line is remembered once sent: a model reply with it is a repeat.
        api.willReturn(reply("Na das glaub ich nicht."));
        api.willReturn(reply("doch schon"));
        askAnswer(max, "claude bitte");
        settle();
        assertEquals(2, api.requests.size());
        assertEquals(List.of("na das glaub ich nicht", "doch schon"), publicLines());
    }

    @Test
    void quittingForgetsTheLinesOfThatPlayerButNotThePublicOnes() throws Exception {
        start();
        api.willReturn(reply("jo das passt schon"));
        askAnswer(max, "claude a");
        settle();
        chat.playerQuit(max);
        // Public line stays known: still a repeat for max, and for anna.
        api.willReturn(reply("jo das passt schon"));
        api.willReturn(reply("anders"));
        askAnswer(anna, "claude b");
        settle();
        assertEquals(3, api.requests.size());
    }

    @Test
    void aPrivateLineIsForgottenOnQuit() throws Exception {
        start();
        api.willReturn(reply("die zahl ist 42"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude zahl");
        settle();
        chat.playerQuit(max);
        api.willReturn(reply("die zahl ist 42"));
        dice.rolls.add(0.9);
        ask(max, Channel.PRIVATE, "claude zahl nochmal");
        settle();
        assertEquals(2, api.requests.size(), "forgotten on quit, no retry");
    }

    // ---- global lock (0.5.0, spec 9) --------------------------------------------------------

    private void makeAdmin(UUID who, String group) {
        host.permissions.put(who, Set.of("group." + group));
    }

    private void assertTurnedAway(UUID who) throws Exception {
        int before = api.requests.size();
        say(who, "claude hallo");
        ask(who, Channel.PRIVATE, Q);
        settle();
        assertEquals(before, api.requests.size(), "no model call");
    }

    @Test
    void lockAllBlocksEverybodyAdminsToo() throws Exception {
        start();
        makeAdmin(max, "admin");
        memory.setLock(LockMode.ALL).join();
        say(max, "claude hallo");
        say(anna, "claude hallo");
        settle();
        assertTrue(api.requests.isEmpty());
        assertTrue(host.broadcasts.isEmpty(), "chat trigger is silent");
        assertTrue(host.toPlayers.isEmpty());
        ask(max, Channel.PRIVATE, Q);
        ask(anna, Channel.PRIVATE, Q);
        settle();
        assertTrue(api.requests.isEmpty());
        assertEquals(List.of(config.messages().locked()), greyNotices(max));
        assertEquals(List.of(config.messages().locked()), greyNotices(anna));
        assertEquals(0, limits.cooldownRemaining(max, false), "no cooldown started");
    }

    @Test
    void lockPlayersBlocksNormalPlayersAndLetsExemptGroupMembersThrough() throws Exception {
        start();
        makeAdmin(max, "admin");
        memory.setLock(LockMode.PLAYERS).join();
        dice.rolls.add(0.9);
        api.willReturn(reply("jo"));
        say(max, "claude hallo");
        say(anna, "claude hallo");
        settle();
        assertEquals(1, api.requests.size(), "only the admin reached the model");
        assertEquals(List.of("jo"), publicLines());
        ask(anna, Channel.PRIVATE, Q);
        settle();
        assertEquals(List.of(config.messages().locked()), greyNotices(anna));
        assertEquals(1, api.requests.size());
    }

    @Test
    void exemptGroupNamesAreCaseInsensitive() throws Exception {
        overrides.set("lock.exempt-groups", List.of("Admin", " MOD "));
        start();
        makeAdmin(max, "admin");
        makeAdmin(anna, "mod");
        memory.setLock(LockMode.PLAYERS).join();
        assertFalse(chat.isLocked(max));
        assertFalse(chat.isLocked(anna));
        UUID eva = UUID.randomUUID();
        host.online.put(eva, "Eva");
        assertTrue(chat.isLocked(eva));
    }

    @Test
    void anEmptyExemptListBlocksEverybodyUnderLockPlayers() throws Exception {
        overrides.set("lock.exempt-groups", List.of());
        start();
        makeAdmin(max, "admin");
        memory.setLock(LockMode.PLAYERS).join();
        assertTrue(chat.isLocked(max));
        assertTrue(chat.isLocked(anna));
    }

    @Test
    void unlockRestoresAnswers() throws Exception {
        start();
        memory.setLock(LockMode.ALL).join();
        assertTurnedAway(max);
        memory.setLock(LockMode.OFF).join();
        dice.rolls.add(0.9);
        api.willReturn(reply("wieder da"));
        say(max, "claude hallo");
        settle();
        assertEquals(List.of("wieder da"), publicLines());
    }

    @Test
    void switchingTheModeWhileLockedTakesEffect() throws Exception {
        start();
        makeAdmin(max, "admin");
        memory.setLock(LockMode.ALL).join();
        assertTrue(chat.isLocked(max));
        memory.setLock(LockMode.PLAYERS).join();
        assertFalse(chat.isLocked(max));
        assertTrue(chat.isLocked(anna));
    }

    @Test
    void lockAndPerPlayerBlockAreIndependent() throws Exception {
        start();
        memory.block(max, "Max").join();
        memory.setLock(LockMode.ALL).join();
        memory.setLock(LockMode.OFF).join();
        assertTurnedAway(max);
        assertTrue(memory.isBlocked(max), "unlock does not touch the block list");
        memory.unblock(max).join();
        memory.setLock(LockMode.ALL).join();
        memory.block(anna, "Anna").join();
        memory.unblock(anna).join();
        assertTrue(chat.isLocked(anna), "unblock does not lift the lock");
    }

    @Test
    void followUpsInAnOpenWindowAreIgnoredSilentlyAndTheWindowStaysOpen() throws Exception {
        start();
        openWindow(max);
        memory.setLock(LockMode.ALL).join();
        say(max, "und weiter");
        settle();
        assertEquals(1, api.requests.size(), "no CONTINUE request");
        assertEquals(List.of("hi"), publicLines());
        assertTrue(host.toPlayers.stream().noneMatch(sent -> sent.plain().equals(config.messages().locked())));
        assertTrue(windows.isOpen(max), "the window is not closed");
        memory.setLock(LockMode.OFF).join();
        api.willReturn(reply("ok"));
        say(max, "und weiter");
        settle();
        assertEquals(2, api.requests.size(), "the window works again after unlock");
    }

    @Test
    void collectedFollowUpsAreDiscardedWhenTheLockComesMeanwhile() throws Exception {
        start();
        CompletableFuture<ApiResult> held = holdFirstContinue();
        say(max, "eins");
        host.runMainTasks();
        memory.setLock(LockMode.ALL).join();
        held.complete(reply("na gut"));
        settle();
        assertEquals(2, api.requests.size(), "the collected batch was dropped");
        assertTrue(limits.inFlightPlayers().isEmpty());
        assertEquals(List.of("hi", "na gut"), publicLines(), "the request in flight was delivered");
    }

    @Test
    void aRequestInFlightFinishesNormallyAfterTheLock() throws Exception {
        start();
        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        say(max, "claude hallo");
        awaitUntil(() -> api.requests.size() == 1);
        memory.setLock(LockMode.ALL).join();
        held.complete(reply("fertig"));
        settle();
        assertEquals(List.of("fertig"), publicLines());
        assertEquals(List.of("ANSWER/ok"), logRows());
    }

    @Test
    void theLockSurvivesARestartAndAReload() throws Exception {
        start();
        memory.setLock(LockMode.PLAYERS).join();
        memory.close();
        // New process: a fresh MemoryService on the same database starts with the stored mode.
        try (MemoryService again =
                new MemoryService(new SQLiteStorage(dir.resolve("history.db")), config::memory, warnings::add)) {
            assertEquals(LockMode.OFF, again.lockMode(), "nothing loaded yet");
            again.loadLock().join();
            assertEquals(LockMode.PLAYERS, again.lockMode());
            again.setLock(LockMode.OFF).join();
        }
        try (MemoryService third =
                new MemoryService(new SQLiteStorage(dir.resolve("history.db")), config::memory, warnings::add)) {
            third.loadLock().join();
            assertEquals(LockMode.OFF, third.lockMode());
        }
        memory = new MemoryService(new SQLiteStorage(dir.resolve("history.db")), config::memory, warnings::add);
    }

    @Test
    void aFreshDatabaseIsNotLockedAndAnUnknownValueMeansOff() throws Exception {
        start();
        memory.loadLock().join();
        assertEquals(LockMode.OFF, memory.lockMode());
        storage.saveSetting(MemoryService.LOCK_KEY, "garbage");
        memory.loadLock().join();
        assertEquals(LockMode.OFF, memory.lockMode());
    }

    @Test
    void aReloadedConfigChangesTheExemptGroupsAtOnce() throws Exception {
        start();
        makeAdmin(max, "staff");
        memory.setLock(LockMode.PLAYERS).join();
        assertTrue(chat.isLocked(max), "staff is not exempt by default");
        overrides.set("lock.exempt-groups", List.of("staff"));
        config = PluginConfig.from(overrides, defaultsForTest());
        assertFalse(chat.isLocked(max), "the supplier is read per check");
    }

    @Test
    void statusTextNamesTheModeAndTheExemptGroups() {
        assertEquals("aus", LockMode.OFF.describe(List.of("admin")));
        assertEquals("alle gesperrt (auch Admins)", LockMode.ALL.describe(List.of("admin")));
        assertEquals("alle gesperrt außer Gruppen: admin, mod", LockMode.PLAYERS.describe(List.of("admin", "mod")));
        assertEquals("alle gesperrt außer Gruppen: keine", LockMode.PLAYERS.describe(List.of()));
        assertEquals(LockMode.PLAYERS, LockMode.parse(" players "));
        assertEquals(LockMode.OFF, LockMode.parse(null));
    }

    private YamlConfiguration defaultsForTest() throws Exception {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var r =
                new InputStreamReader(
                        ChatServiceTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            defaults.load(r);
        }
        for (String key : defaults.getConfigurationSection("pricing").getKeys(false)) {
            if (!overrides.contains("pricing." + key)) {
                overrides.set("pricing." + key, defaults.get("pricing." + key));
            }
        }
        return defaults;
    }
}
