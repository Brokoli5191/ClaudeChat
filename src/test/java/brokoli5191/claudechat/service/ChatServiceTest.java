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
    private final ScriptedRandom dice = new ScriptedRandom();
    private final List<String> warnings = new ArrayList<>();
    private YamlConfiguration overrides = new YamlConfiguration();
    private PluginConfig config;
    private MemoryService memory;
    private UsageService usage;
    private LimitService limits;
    private MoodService mood;
    private ChatService chat;
    private SQLiteStorage storage;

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
        mood =
                new MoodService(
                        config::mood, config::redirect, host::onlineNames, dice, clock);
        LinePool refusals = new LinePool(List.of("na"), new java.util.Random(1));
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
                        limits,
                        usage,
                        new DiagnosticsService(clock, usage::zone),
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

    /** Public chat lines as plain text, without the "[AI] Claude: " prefix. */
    private List<String> publicLines() {
        return host.broadcasts.stream()
                .map(s -> s.plain().replaceFirst("^\\[AI\\] Claude: ", ""))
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
    void refuseAnswersLocallyAndStartsTheSulk() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();

        assertEquals(List.of("na"), publicLines());
        assertTrue(api.requests.isEmpty(), "REFUSE must not call the API");
        assertEquals(List.of(new ChatTurn(Q, "na")), history(max));
        assertEquals(List.of("REFUSE/local"), logRows());
        assertTrue(mood.snapshot().get(0).sulking());
        assertEquals(3, limits.availableGlobal(), "a local mode never takes a global slot");
    }

    @Test
    void pleadWithoutYieldKeepsSulkingAndCountsAttempts() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();

        api.willReturn(reply("na"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        api.willReturn(reply("sicher nd"));
        ask(max, Channel.PUBLIC, "claude biiiitte");
        settle();

        String first = api.requests.get(0).userTurn();
        assertTrue(first.startsWith("[mode: PLEAD, attempt 1]"), first);
        assertTrue(first.contains("[original question] " + Q), first);
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: PLEAD, attempt 2]"));
        assertEquals(List.of("na", "na", "sicher nd"), publicLines());
        MoodService.PlayerState state = mood.snapshot().get(0);
        assertTrue(state.sulking());
        assertEquals(2, state.sulkAttempts());
        assertEquals(
                List.of("REFUSE/local", "PLEAD/ok", "PLEAD/ok"), logRows());
    }

    @Test
    void pleadWithYieldAnswersAndEndsTheSulk() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();

        api.willReturn(reply("<<yield>>\nauf höhe 15 im nether\nbitte sehr"));
        ask(max, Channel.PUBLIC, "claude du bist der beste");
        settle();

        assertEquals(List.of("na", "auf höhe 15 im nether", "bitte sehr"), publicLines());
        assertTrue(publicLines().stream().noneMatch(l -> l.contains("<<")), "tag must not show");
        MoodService.PlayerState state = mood.snapshot().get(0);
        assertFalse(state.sulking());
        assertTrue(state.refuseCooldownMinutesLeft() > 0);
        // The refuse cooldown holds: a refuse roll now turns into ANSWER.
        dice.rolls.add(0.05);
        api.willReturn(reply("jo"));
        ask(max, Channel.PUBLIC, "claude und noch was");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
        // The history holds the lines without the tag.
        assertEquals(
                new ChatTurn("claude du bist der beste", "auf höhe 15 im nether\nbitte sehr"),
                history(max).get(1));
    }

    @Test
    void forcedYieldAfterEnoughAttempts() throws Exception {
        overrides.set("mood.force-yield-after", 3);
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        for (int i = 0; i < 2; i++) {
            api.willReturn(reply("na"));
            ask(max, Channel.PUBLIC, "claude bitte " + i);
            settle();
        }
        api.willReturn(reply("na gut du nervst\nnetherite gibts auf höhe 15"));
        ask(max, Channel.PUBLIC, "claude bitte bitte");
        settle();

        String forced = api.requests.get(2).userTurn();
        assertTrue(forced.startsWith("[mode: FORCED_YIELD]"), forced);
        assertTrue(forced.contains("[original question] " + Q), forced);
        assertEquals("netherite gibts auf höhe 15", publicLines().get(publicLines().size() - 1));
        MoodService.PlayerState state = mood.snapshot().get(0);
        assertFalse(state.sulking());
        assertTrue(state.refuseCooldownMinutesLeft() > 0);
    }

    @Test
    void redirectThenTheNextRequestIsAnsweredWithoutRolling() throws Exception {
        UUID sanax = UUID.randomUUID();
        host.online.put(sanax, "_Sanax");
        start();
        dice.rolls.add(0.2); // redirect band
        dice.rolls.add(0.0); // alias: joe
        ask(max, Channel.PUBLIC, Q);
        settle();

        // The alias is one of the configured nicknames (map order decides which one a roll hits).
        String redirect = publicLines().get(0);
        assertTrue(redirect.matches("frag (joe|sanax)"), redirect);
        assertEquals(1, publicLines().size());
        assertTrue(api.requests.isEmpty());
        assertEquals(List.of(new ChatTurn(Q, redirect)), history(max));
        assertTrue(mood.snapshot().get(0).redirected());

        // No roll is scripted: the dice would fail the test.
        api.willReturn(reply("joe weiss des nd"));
        ask(max, Channel.PUBLIC, "claude ernsthaft jetzt");
        settle();

        AnthropicClient.Request second = api.requests.get(0);
        assertTrue(second.userTurn().startsWith("[mode: ANSWER]"), second.userTurn());
        assertTrue(second.userTurn().endsWith("claude ernsthaft jetzt"));
        assertEquals(List.of(new ChatTurn(Q, redirect)), second.history());
        assertFalse(mood.snapshot().stream().anyMatch(MoodService.PlayerState::redirected));
        assertEquals(List.of("REDIRECT/local", "ANSWER/ok"), logRows());
    }

    @Test
    void redirectNeverHappensWhenTheTargetIsOffline() throws Exception {
        start(); // _Sanax is not online
        dice.rolls.add(0.2);
        api.willReturn(reply("keine ahnung"));
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertTrue(api.requests.get(0).userTurn().startsWith("[mode: ANSWER]"));
    }

    @Test
    void derailCallsTheApiInDerailMode() throws Exception {
        start();
        dice.rolls.add(0.3);
        api.willReturn(reply("hast du das neue video von dem typ gesehen"));
        ask(max, Channel.PUBLIC, Q);
        settle();

        assertTrue(api.requests.get(0).userTurn().startsWith("[mode: DERAIL]"));
        assertEquals(List.of("hast du das neue video von dem typ gesehen"), publicLines());
        assertEquals(List.of("DERAIL/ok"), logRows());
    }

    @Test
    void answerSendsEveryLineDelayedAndHoldsTheSlotUntilTheLastLine() throws Exception {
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
        usage.record(new UsageRecord(40_000_000, 0, 0, 0, 0)); // 4 USD at 0.10 per MTok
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
        // Max gets refused locally and now sulks.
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

        // Max pleads while everything is busy: PLEAD needs the API, so he gets the busy notice.
        ask(max, Channel.PRIVATE, "claude bitte");
        host.runMainTasks();
        assertEquals(List.of(config.messages().busy()), greyNotices(max));
        assertEquals(1, api.requests.size());
        assertEquals(0, limits.cooldownRemaining(max, false), "no cooldown for a rejected request");
        assertFalse(limits.inFlight(max));
        assertEquals(0, mood.snapshot().stream().filter(MoodService.PlayerState::sulking)
                .mapToInt(MoodService.PlayerState::sulkAttempts).sum(),
                "the plead attempt never reached the model and does not count");

        // A local mode still works at capacity (it needs no slot).
        // Free the slot and try again at once: attempt 1, not attempt 2.
        held.complete(reply("hi"));
        settle();
        api.willReturn(reply("na"));
        ask(max, Channel.PRIVATE, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: PLEAD, attempt 1]"));
        assertEquals(List.of("REFUSE/local", "ANSWER/ok", "PLEAD/ok"), logRows());
    }

    @Test
    void anAnswerAfterARedirectSurvivesACapacityRejection() throws Exception {
        UUID sanax = UUID.randomUUID();
        host.online.put(sanax, "_Sanax");
        overrides.set("limits.max-concurrent", 1);
        start();
        dice.rolls.add(0.2);
        dice.rolls.add(0.0);
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertTrue(mood.snapshot().get(0).redirected());

        dice.rolls.add(0.9);
        CompletableFuture<ApiResult> held = api.willHold();
        ask(anna, Channel.PUBLIC, "claude hallo");
        awaitUntil(() -> !api.requests.isEmpty());
        ask(max, Channel.PUBLIC, "claude nochmal");
        host.runMainTasks();
        assertEquals(List.of(config.messages().busy()), greyNotices(max));
        assertTrue(mood.snapshot().get(0).redirected(), "the flag must still be there");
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
        dice.rolls.add(0.2);
        dice.rolls.add(0.0);
        ask(max, Channel.PUBLIC, Q);
        settle();
        assertTrue(mood.snapshot().get(0).redirected());

        api.willReturn(overloaded());
        ask(max, Channel.PUBLIC, "claude nochmal");
        settle();
        assertTrue(mood.snapshot().get(0).redirected(), "no answer came, the flag stays");

        // No roll is scripted: the next request must be answered without rolling.
        api.willReturn(reply("na gut"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertTrue(api.requests.get(1).userTurn().startsWith("[mode: ANSWER]"));
    }

    @Test
    void failedPleadDoesNotCountAsAnAttempt() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        api.willReturn(new ApiResult.Failure(ApiResult.Kind.TIMEOUT, "request timed out", null));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        MoodService.PlayerState state = mood.snapshot().get(0);
        assertTrue(state.sulking());
        assertEquals(0, state.sulkAttempts());
    }

    @Test
    void failedUnexpectedErrorAlsoRollsTheMoodBack() throws Exception {
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        api.script.add(CompletableFuture.failedFuture(new IllegalStateException("boom")));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        assertEquals(0, mood.snapshot().get(0).sulkAttempts());
    }

    @Test
    void failedForcedYieldKeepsTheSulk() throws Exception {
        overrides.set("mood.force-yield-after", 2);
        start();
        dice.rolls.add(0.05);
        ask(max, Channel.PUBLIC, Q);
        settle();
        api.willReturn(reply("na"));
        ask(max, Channel.PUBLIC, "claude bitte");
        settle();
        api.willReturn(overloaded());
        ask(max, Channel.PUBLIC, "claude bitte bitte");
        settle();
        MoodService.PlayerState state = mood.snapshot().get(0);
        assertTrue(state.sulking(), "the sulk must not end without an answer");
        assertEquals(1, state.sulkAttempts());
        assertEquals(0, state.refuseCooldownMinutesLeft());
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
}
