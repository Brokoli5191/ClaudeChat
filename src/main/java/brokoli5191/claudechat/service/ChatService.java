package brokoli5191.claudechat.service;

import brokoli5191.claudechat.api.AnthropicClient;
import brokoli5191.claudechat.api.ApiClient;
import brokoli5191.claudechat.api.ApiResult;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.event.EventFeed;
import brokoli5191.claudechat.mood.ControlTags;
import brokoli5191.claudechat.mood.LinePool;
import brokoli5191.claudechat.mood.Mode;
import brokoli5191.claudechat.mood.MoodService;
import brokoli5191.claudechat.format.ChatTemplate;
import brokoli5191.claudechat.format.ReplyFormatter;
import brokoli5191.claudechat.listener.ChatTrigger;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.model.UsageRecord;
import brokoli5191.claudechat.output.Humanizer;
import brokoli5191.claudechat.output.OutputSplitter;
import brokoli5191.claudechat.output.ReplyDispatcher;
import brokoli5191.claudechat.output.RoleBreakDetector;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * Entry point for every addressed message: rolls the mood, asks the API (unless the mood answers
 * locally) and sends the reply through the output pipeline. Cooldown, in-flight, global
 * concurrency and the daily budget are enforced here (spec 8).
 */
public final class ChatService {

    private static final String USE_PERMISSION = "claudechat.use";

    private static final String FALLBACK_REFUSAL = "na";

    private static final String FALLBACK_REDIRECT = "frag {alias}";

    static final String DEFAULT_PUBLIC = "&8&l[&c&l\u1d00\u026a&8&l] &7{name} &8\u00bb &f{message}";

    /** Everything derived from one PluginConfig snapshot. */
    private record Output(
            PluginConfig config,
            OutputSplitter splitter,
            Humanizer humanizer,
            RoleBreakDetector roleBreak,
            ChatTemplate publicTemplate,
            ChatTemplate whisperIncoming,
            ChatTemplate whisperOutgoing) {}

    private final ChatHost host;
    private final Supplier<PluginConfig> config;
    private final Supplier<String> systemPrompt;
    private final Supplier<LinePool> refusals;
    private final Supplier<LinePool> redirects;
    private final Logger log;
    private final Random random;
    private final ReplyFormatter formatter = new ReplyFormatter();
    private final ReplyDispatcher dispatcher;
    private final ApiClient client;
    private final MemoryService memory;
    private final ChannelContext context;
    private final EventFeed events;
    private final MoodService mood;
    private final ConversationWindows windows;
    private final LimitService limits;
    private final UsageService usage;
    private final DiagnosticsService diagnostics;
    /** What Claude said lately, for the repetition guard (spec 6.4). */
    private final RecentLines recent = new RecentLines();
    private Output output;
    /** Set by {@link #shutdown}: no more requests, no replies, nothing scheduled on the main thread. */
    private volatile boolean closed;
    /** API calls that were started and whose completion handler has not finished yet. */
    private final Object pendingLock = new Object();
    private int pendingApi;
    /** Players that already got a "still typing" line for their current in-flight request. */
    private final java.util.Set<UUID> typingShown = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Untriggered follow-ups that arrived while the player's request was in flight (spec 3.5). */
    private final java.util.Map<UUID, Pending> pending = new java.util.concurrent.ConcurrentHashMap<>();

    /** At most this many follow-ups are kept per player, the oldest is dropped first. */
    static final int MAX_PENDING = 3;

    private record Pending(String playerName, List<String> texts) {}

    /** The prompt of one API call, kept for the retry of the repetition guard. */
    private record Prompt(String system, List<ChatTurn> history, String userTurn) {}

    /** Line added as the last line of the user turn when a reply repeated an earlier message. */
    static final String REPEAT_NOTE =
            "[note] Your last reply repeated an earlier message. Say it differently.";

    /** Where the service gets its reloadable data from. Every supplier is read per request. */
    public record Sources(
            Supplier<PluginConfig> config,
            Supplier<String> systemPrompt,
            Supplier<LinePool> refusals,
            Supplier<LinePool> redirects) {}

    public ChatService(
            ChatHost host,
            Sources sources,
            ApiClient client,
            MemoryService memory,
            ChannelContext context,
            EventFeed events,
            MoodService mood,
            ConversationWindows windows,
            LimitService limits,
            UsageService usage,
            DiagnosticsService diagnostics,
            Logger log,
            Random random) {
        this.host = host;
        this.config = sources.config();
        this.systemPrompt = sources.systemPrompt();
        this.refusals = sources.refusals();
        this.redirects = sources.redirects();
        this.client = client;
        this.log = log;
        this.random = random;
        this.diagnostics = diagnostics;
        this.limits = limits;
        this.usage = usage;
        this.memory = memory;
        this.context = context;
        this.events = events;
        this.mood = mood;
        this.windows = windows;
        this.dispatcher =
                new ReplyDispatcher(
                        (task, ticks) -> {
                            // After shutdown nothing may be scheduled any more (spec 8).
                            if (!closed) host.runLater(task, ticks);
                        },
                        host::isOnline,
                        this::send,
                        () -> config.get().output());
    }

    /**
     * A public chat message (also {@code /claudechat simulate ... public}): with the trigger word
     * it is a normal request, without it it is a CONTINUE request while the player's conversation
     * window is open, otherwise it is ignored. Safe to call from the async chat thread: the window
     * lookup is a plain map read, everything else happens on the main thread.
     */
    public void handlePublic(ClaudeRequest request) {
        if (closed || !config.get().triggers().chatWord()) return;
        if (ChatTrigger.matches(request.text())) {
            handle(request);
            return;
        }
        if (!windows.isOpen(request.playerId())) return;
        // Snapshot now, before later chat lines arrive.
        List<String> chat = context.snapshot();
        if (host.isPrimaryThread()) {
            followUpOnMain(request, chat);
            return;
        }
        try {
            host.runMain(() -> followUpOnMain(request, chat));
        } catch (RuntimeException e) {
            // Plugin disabled meanwhile: drop the message.
        }
    }

    /** The player left: the conversation window ends. Safe to call from any thread. */
    public void playerQuit(UUID player) {
        endConversation(player);
    }

    /** Closes the window and drops collected follow-ups (quit, {@code /claudechat reset}). */
    public void endConversation(UUID player) {
        windows.close(player);
        pending.remove(player);
        recent.clear(player);
    }

    public ConversationWindows windows() {
        return windows;
    }

    /** Safe to call from any thread, the work continues on the main thread. */
    public void handle(ClaudeRequest request) {
        if (closed) return;
        // Snapshot now, before later chat lines arrive (also while hopping to the main thread).
        List<String> chat = request.channel() == Channel.PUBLIC ? context.snapshot() : List.of();
        if (host.isPrimaryThread()) {
            handleOnMain(request, chat);
            return;
        }
        // Player lookups and permission checks belong on the main thread (spec 8).
        try {
            host.runMain(() -> handleOnMain(request, chat));
        } catch (RuntimeException e) {
            // Plugin disabled meanwhile: drop the request.
        }
    }

    /**
     * Main thread only. The order of the checks matters: a request that is turned away (blocked,
     * cooldown, still typing, budget, no free slot) neither starts the cooldown nor takes a global
     * slot. The global slot is taken after the mood decision and only for modes that call the API.
     */
    private void handleOnMain(ClaudeRequest request, List<String> chat) {
        if (closed) return;
        UUID id = request.playerId();
        // claudechat.use gates talking to Claude (fix-2, spec 9) and is checked here on the main
        // thread, never in the async chat listener. Without it a player is treated exactly like a
        // blocked one. Simulated players (console only) are granted it by BukkitChatHost.
        if (memory.isBlocked(id) || !host.hasPermission(id, USE_PERMISSION)) {
            // Public chat is ignored silently, /msg and /r get a grey notice (spec 9).
            if (request.channel() == Channel.PRIVATE) {
                systemMessage(request, config.get().messages().blocked());
            }
            return;
        }
        // The global lock comes right after the per-player block (spec 9): same silence in public
        // chat, its own grey notice for /msg and /r.
        if (isLocked(id)) {
            if (request.channel() == Channel.PRIVATE) {
                systemMessage(request, config.get().messages().locked());
            }
            return;
        }
        boolean bypass = host.hasPermission(id, "claudechat.bypass.cooldown");
        int wait = limits.cooldownRemaining(id, bypass);
        if (wait > 0) {
            // Public chat is ignored silently, /msg gets a grey notice (spec 2.4).
            if (request.channel() == Channel.PRIVATE) {
                systemMessage(
                        request,
                        config.get().messages().cooldown().replace("{seconds}", Integer.toString(wait)));
            }
            return;
        }
        if (!limits.beginRequest(id)) {
            // Still typing the previous answer: answer in role, no API call (spec 2.4). One line
            // per in-flight request, and it never displaces a real answer in the public queue.
            List<String> typing = config.get().messages().typing();
            if (!typing.isEmpty() && typingShown.add(id)) {
                String line = typing.get(random.nextInt(typing.size()));
                host.runMain(() -> reply(request, line, false, null, true, false, null));
            }
            return;
        }
        typingShown.remove(id);
        Runnable release = releaseOnce(id);
        try {
            if (usage.blocked()) {
                systemMessage(request, config.get().messages().budget());
                notifyAdminsOnce();
                release.run();
                return;
            }
            admit(request, chat, bypass, release);
        } catch (RuntimeException e) {
            release.run();
            log.warning("Could not handle request: " + e);
            systemMessage(request, config.get().messages().error());
        }
    }

    /**
     * Main thread only. Whether the global lock (spec 9) turns this player away: always under
     * {@code ALL}, under {@code PLAYERS} unless they are in one of the configured exempt groups.
     * Group names are compared lowercased.
     */
    boolean isLocked(UUID id) {
        return switch (memory.lockMode()) {
            case OFF -> false;
            case ALL -> true;
            case PLAYERS ->
                    config.get().lock().exemptGroups().stream()
                            .map(g -> g.strip().toLowerCase(java.util.Locale.ROOT))
                            .filter(g -> !g.isEmpty())
                            .noneMatch(g -> host.isInGroup(id, g));
        };
    }

    /** Frees the player's in-flight slot, once, however often it is called. */
    private Runnable releaseOnce(UUID id) {
        AtomicBoolean released = new AtomicBoolean();
        return () -> {
            if (released.compareAndSet(false, true)) {
                typingShown.remove(id);
                limits.endRequest(id);
                flushPending(id);
            }
        };
    }

    /**
     * The in-flight slot was just freed: runs the follow-ups collected meanwhile as one CONTINUE
     * request, if the window is still open (spec 3.5). On the main thread, after the outcome of the
     * finished request was applied. Otherwise they are discarded.
     */
    private void flushPending(UUID id) {
        if (!pending.containsKey(id)) return;
        if (closed) {
            pending.remove(id);
            return;
        }
        if (host.isPrimaryThread()) {
            flushOnMain(id);
            return;
        }
        try {
            host.runMain(() -> flushOnMain(id));
        } catch (RuntimeException e) {
            pending.remove(id);
        }
    }

    private void flushOnMain(UUID id) {
        Pending batch = pending.remove(id);
        if (batch == null || closed || batch.texts().isEmpty()) return;
        if (!windows.isOpen(id)) return;
        ClaudeRequest request =
                new ClaudeRequest(id, batch.playerName(), String.join("\n", batch.texts()), Channel.PUBLIC);
        if (!limits.beginRequest(id)) {
            // Cannot happen on the main thread right after a release; keep the messages for the next one.
            pending.put(id, batch);
            return;
        }
        startFollowUp(id, request, context.snapshot());
    }

    private void collect(ClaudeRequest request) {
        pending.compute(
                request.playerId(),
                (id, old) -> {
                    java.util.ArrayList<String> texts = new java.util.ArrayList<>();
                    if (old != null) texts.addAll(old.texts());
                    texts.add(request.text());
                    while (texts.size() > MAX_PENDING) texts.remove(0);
                    return new Pending(request.playerName(), List.copyOf(texts));
                });
    }

    /**
     * Main thread only. An untriggered message inside the player's conversation window (mode
     * CONTINUE, spec 3.5). There is no cooldown, no mood roll and no player-visible notice of any
     * kind: whatever turns the message away (request in flight, blocked, no permission, budget,
     * no key, no free slot) leaves it silently ignored. A message that names another player is a
     * normal request, the model decides via {@code <<skip>>} (spec 3.5).
     */
    private void followUpOnMain(ClaudeRequest request, List<String> chat) {
        if (closed) return;
        UUID id = request.playerId();
        if (!windows.isOpen(id)) return;
        if (!limits.beginRequest(id)) {
            // A request of this player is in flight: keep the message for after it (spec 3.5).
            collect(request);
            return;
        }
        startFollowUp(id, request, chat);
    }

    /** Main thread only. The in-flight slot of the player is already taken. */
    private void startFollowUp(UUID id, ClaudeRequest request, List<String> chat) {
        Runnable release = releaseOnce(id);
        try {
            if (memory.isBlocked(id)
                    || !host.hasPermission(id, USE_PERMISSION)
                    || isLocked(id)
                    || usage.blocked()
                    || !client.hasKey()
                    || !limits.tryAcquireGlobal()) {
                release.run();
                return;
            }
            AtomicBoolean permitHeld = new AtomicBoolean(true);
            Runnable releasePermit =
                    () -> {
                        if (permitHeld.compareAndSet(true, false)) limits.releaseGlobal();
                    };
            if (!windows.beginContinue(id)) {
                releasePermit.run();
                release.run();
                return;
            }
            diagnostics.mode(Mode.CONTINUE);
            MoodService.Checkpoint saved = mood.checkpoint(id);
            try {
                callApi(
                        request,
                        chat,
                        new MoodService.Decision(Mode.CONTINUE, null),
                        saved,
                        release,
                        releasePermit);
            } catch (RuntimeException e) {
                releasePermit.run();
                throw e;
            }
        } catch (RuntimeException e) {
            release.run();
            log.warning("Could not handle follow-up message: " + e);
        }
    }

    /** Rolls the mood and, for API modes, takes a global slot. Starts the cooldown once accepted. */
    private void admit(ClaudeRequest request, List<String> chat, boolean bypass, Runnable release) {
        UUID id = request.playerId();
        if (!client.hasKey()) {
            // Spec 7 / 2.4: without a key nothing is rolled, no cooldown, no pair in the history.
            diagnostics.error("no API key configured");
            logRequest(request, Mode.ANSWER, "error_no_key", UsageRecord.EMPTY, 0.0);
            systemMessage(request, config.get().messages().offline());
            release.run();
            return;
        }
        MoodService.Checkpoint saved = mood.checkpoint(id);
        MoodService.Decision decision = mood.decide(id, request.playerName(), request.text());
        boolean local = decision.mode() == Mode.REFUSE || decision.mode() == Mode.REDIRECT;
        AtomicBoolean permitHeld = new AtomicBoolean();
        if (!local) {
            if (!limits.tryAcquireGlobal()) {
                // The request never reached the model, so it must not use up the pending
                // REFUSE/REDIRECT flag (the mood goes back to the checkpoint).
                mood.restore(id, saved);
                systemMessage(request, config.get().messages().busy());
                release.run();
                return;
            }
            permitHeld.set(true);
        }
        limits.startCooldown(id, bypass);
        diagnostics.mode(decision.mode());
        if (local) {
            String line =
                    decision.mode() == Mode.REFUSE
                            ? refusals.get().next(FALLBACK_REFUSAL)
                            : redirects.get()
                                    .next(FALLBACK_REDIRECT)
                                    .replace("{alias}", decision.alias());
            logRequest(request, decision.mode(), "local", UsageRecord.EMPTY, 0.0);
            // Local outcome, no API call. The pair goes into the history (spec 6.1).
            host.runMain(
                    () ->
                            reply(
                                    request,
                                    line,
                                    true,
                                    release,
                                    false,
                                    false,
                                    windowAction(request, false)));
            return;
        }
        Runnable releasePermit =
                () -> {
                    if (permitHeld.compareAndSet(true, false)) limits.releaseGlobal();
                };
        try {
            callApi(request, chat, decision, saved, release, releasePermit);
        } catch (RuntimeException e) {
            mood.restore(id, saved);
            releasePermit.run();
            throw e;
        }
    }

    private void callApi(
            ClaudeRequest request,
            List<String> chat,
            MoodService.Decision decision,
            MoodService.Checkpoint saved,
            Runnable release,
            Runnable releasePermit) {
        String userTurn =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                decision.mode(),
                                events.snapshot(),
                                chat,
                                request.playerName(),
                                request.channel(),
                                request.text()));
        long[] started = {0};
        beginApi();
        try {
            sendToApi(request, userTurn, decision, saved, release, releasePermit, started);
        } catch (RuntimeException e) {
            endApi();
            throw e;
        }
    }

    private void sendToApi(
            ClaudeRequest request,
            String userTurn,
            MoodService.Decision decision,
            MoodService.Checkpoint saved,
            Runnable release,
            Runnable releasePermit,
            long[] started) {
        Prompt[] prompt = {null};
        memory.history(request.playerId())
                .thenCompose(
                        history -> {
                            started[0] = System.nanoTime();
                            String system = systemPrompt.get();
                            prompt[0] =
                                    new Prompt(
                                            system,
                                            PromptBuilder.fitHistory(system, history, userTurn),
                                            userTurn);
                            return client.send(
                                    new AnthropicClient.Request(
                                            request.playerId(),
                                            system,
                                            prompt[0].history(),
                                            userTurn));
                        })
                .whenComplete(
                        (result, error) -> {
                            try {
                                releasePermit.run();
                                if (started[0] != 0 && result != null) {
                                    diagnostics.latency((System.nanoTime() - started[0]) / 1_000_000L);
                                }
                                // The usage write runs on the calling thread and the SQLite
                                // executor. It never waits for the main thread, so a request that
                                // finishes during shutdown still lands in daily_usage.
                                double cost = 0.0;
                                if (result instanceof ApiResult.Success ok) {
                                    try {
                                        cost = usage.record(ok.usage());
                                    } catch (RuntimeException e) {
                                        log.warning("Could not book the usage: " + e);
                                    }
                                }
                                double booked = cost;
                                if (closed) {
                                    // Shut down meanwhile: the reply is dropped (spec 8).
                                    release.run();
                                    return;
                                }
                                try {
                                    host.runMain(
                                            () ->
                                                    complete(
                                                            request,
                                                            decision,
                                                            saved,
                                                            result,
                                                            error,
                                                            booked,
                                                            release,
                                                            prompt[0],
                                                            null));
                                } catch (RuntimeException e) {
                                    // Plugin disabled meanwhile: nothing left to send.
                                    release.run();
                                }
                            } finally {
                                endApi();
                            }
                        });
    }

    private void beginApi() {
        synchronized (pendingLock) {
            pendingApi++;
        }
    }

    private void endApi() {
        synchronized (pendingLock) {
            pendingApi--;
            pendingLock.notifyAll();
        }
    }

    /**
     * Called from onDisable (main thread) before the HTTP client and the database are closed. From
     * now on requests are dropped, no reply is sent and nothing is scheduled. Waits up to
     * {@code wait} for API calls that are still running, so that their cost reaches the usage
     * store while the database is still open.
     */
    public void shutdown(java.time.Duration wait) {
        closed = true;
        pending.clear();
        long deadline = System.nanoTime() + Math.max(0L, wait.toNanos());
        synchronized (pendingLock) {
            while (pendingApi > 0) {
                long left = deadline - System.nanoTime();
                if (left <= 0) return;
                try {
                    pendingLock.wait(Math.max(1L, left / 1_000_000L), (int) (left % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void logRequest(
            ClaudeRequest request, Mode mode, String outcome, UsageRecord usageRecord, double cost) {
        memory.logRequest(
                request.playerId(),
                request.playerName(),
                request.channel().name(),
                mode.name(),
                request.text(),
                outcome,
                usageRecord,
                cost,
                config.get().requestLogDays());
    }

    public LimitService limits() {
        return limits;
    }

    public UsageService usage() {
        return usage;
    }

    /** Tells online admins once per budget day that the budget is used up. Main thread only. */
    private void notifyAdminsOnce() {
        if (!usage.claimAdminNotice()) return;
        PluginConfig cfg = config.get();
        String text =
                cfg.messages()
                        .budgetAdmin()
                        .replace("{spent}", String.format(Locale.ROOT, "%.2f", usage.spentToday()))
                        .replace(
                                "{limit}",
                                String.format(Locale.ROOT, "%.2f", cfg.limits().dailyBudgetUsd()));
        log.warning("Daily budget reached. Requests are blocked until midnight.");
        host.sendToAdmins(Component.text(text, NamedTextColor.GRAY));
    }

    /** Main thread only. Always ends with {@code release} (directly or after the last line). */
    private void complete(
            ClaudeRequest request,
            MoodService.Decision decision,
            MoodService.Checkpoint saved,
            ApiResult result,
            Throwable error,
            double cost,
            Runnable release,
            Prompt prompt,
            String original) {
        try {
            completeInner(request, decision, saved, result, error, cost, release, prompt, original);
        } catch (RuntimeException e) {
            release.run();
            throw e;
        }
    }

    private void completeInner(
            ClaudeRequest request,
            MoodService.Decision decision,
            MoodService.Checkpoint saved,
            ApiResult result,
            Throwable error,
            double cost,
            Runnable release,
            Prompt prompt,
            String original) {
        // original != null: this is the answer to the repetition retry (spec 6.4), the text is
        // the first reply, which is sent when the retry gives nothing usable.
        boolean cont = decision.mode() == Mode.CONTINUE;
        if (error != null || result == null) {
            diagnostics.error("unexpected failure: " + error);
            log.warning("API request failed unexpectedly: " + error);
            logRequest(request, decision.mode(), "error_unexpected", UsageRecord.EMPTY, 0.0);
            if (original != null) {
                sendOriginal(request, original, cont, release);
                return;
            }
            // No answer from the model: the mood state goes back to before the roll.
            mood.restore(request.playerId(), saved);
            if (decision.mode() != Mode.CONTINUE) {
                systemMessage(request, config.get().messages().error());
            }
            release.run();
            return;
        }
        switch (result) {
            case ApiResult.Success ok -> {
                // Control tags go first, before anything else looks at the text (spec 3.2).
                ControlTags.Parsed parsed = ControlTags.parse(ok.text());
                String text = parsed.text();
                if (original != null && parsed.skip() && !ok.localRefusal()) {
                    // The retry of the repetition guard chose <<skip>>: the first reply goes out
                    // in every mode (spec 6.4). The retry was paid for and is logged as "skip".
                    logRequest(request, decision.mode(), "skip", ok.usage(), cost);
                    sendOriginal(request, original, cont, release);
                    return;
                }
                if (cont && parsed.skip() && !ok.localRefusal()) {
                    // Nothing is sent and no pair is stored, but the call was paid for (spec 3.5).
                    logRequest(request, Mode.CONTINUE, "skip", ok.usage(), cost);
                    diagnostics.skip();
                    release.run();
                    return;
                }
                if (!cont && parsed.skip() && !ok.localRefusal()) {
                    // <<skip>> only exists in CONTINUE (spec 3.2). Anywhere else the reply is a
                    // failed answer: nothing is sent, no pair, no window. The call was paid for,
                    // the mood goes back to the checkpoint so a REFUSE/REDIRECT flag stays.
                    mood.restore(request.playerId(), saved);
                    diagnostics.error(
                            "skip_outside_continue (" + decision.mode() + ", request " + ok.requestId() + ")");
                    log.fine("<<skip>> in a " + decision.mode() + " reply, request " + ok.requestId());
                    logRequest(request, decision.mode(), "skip_outside_continue", ok.usage(), cost);
                    release.run();
                    return;
                }
                boolean refuse = ok.localRefusal();
                String outcome = refuse ? "api_refusal" : "ok";
                if (original != null && (refuse || text.isBlank())) {
                    // The retry gave nothing usable: the first reply goes out.
                    logRequest(request, decision.mode(), outcome, ok.usage(), cost);
                    sendOriginal(request, original, cont, release);
                    return;
                }
                if (original == null
                        && !refuse
                        && prompt != null
                        && !output().roleBreak().matches(text)
                        && recent.repeats(request.playerId(), output().splitter().split(text))) {
                    // Repeated an earlier line: ask once more with a note (spec 6.4).
                    logRequest(request, decision.mode(), "repeat", ok.usage(), cost);
                    retryRepeat(request, decision, saved, release, prompt, text);
                    return;
                }
                if (!refuse && output().roleBreak().matches(text)) {
                    diagnostics.roleBreak();
                    log.fine("Role break in reply, request " + ok.requestId() + ". Replaced.");
                    refuse = true;
                    outcome = "role_break";
                }
                logRequest(request, decision.mode(), outcome, ok.usage(), cost);
                // A reply to a CONTINUE message uses up the pending refuse/redirect flag (spec 3.2).
                if (cont) mood.consumeFlag(request.playerId());
                // Spec 2.5: an API refusal leaves no pair in the history, a role break does.
                reply(
                        request,
                        refuse ? refusals.get().next(FALLBACK_REFUSAL) : text,
                        !ok.localRefusal(),
                        release,
                        false,
                        !refuse,
                        windowAction(request, cont));
            }
            case ApiResult.Failure f -> {
                if (original == null) mood.restore(request.playerId(), saved);
                diagnostics.error(f.kind() + " (" + f.detail() + ")");
                log.warning(
                        "API call failed: "
                                + f.kind()
                                + " ("
                                + f.detail()
                                + ")"
                                + (f.requestId() == null ? "" : ", request " + f.requestId()));
                logRequest(
                        request,
                        decision.mode(),
                        "error_" + f.kind().name().toLowerCase(Locale.ROOT),
                        UsageRecord.EMPTY,
                        0.0);
                if (original != null) {
                    sendOriginal(request, original, cont, release);
                    return;
                }
                // A follow-up nobody asked for gets no error message (spec 3.5).
                if (decision.mode() != Mode.CONTINUE) {
                    systemMessage(request, playerMessage(f.kind()));
                }
                release.run();
            }
        }
    }

    /** Main thread. Sends the first reply of a repetition retry that gave nothing usable. */
    private void sendOriginal(ClaudeRequest request, String original, boolean cont, Runnable release) {
        if (cont) mood.consumeFlag(request.playerId());
        reply(request, original, true, release, false, true, windowAction(request, cont));
    }

    /**
     * Main thread. The repetition guard (spec 6.4): asks once more inside the same in-flight slot,
     * with the note as the last line of the user turn. No second concurrency permit, no cooldown,
     * no typing line, no extra turn. The cost is booked on the calling thread like the first one;
     * the answer is handled by {@link #complete} with {@code original} set.
     */
    private void retryRepeat(
            ClaudeRequest request,
            MoodService.Decision decision,
            MoodService.Checkpoint saved,
            Runnable release,
            Prompt prompt,
            String original) {
        if (closed) {
            release.run();
            return;
        }
        String turn = prompt.userTurn() + "\n" + REPEAT_NOTE;
        beginApi();
        try {
            client.send(
                            new AnthropicClient.Request(
                                    request.playerId(),
                                    prompt.system(),
                                    PromptBuilder.fitHistory(prompt.system(), prompt.history(), turn),
                                    turn))
                    .whenComplete(
                            (result, error) -> {
                                try {
                                    double cost = 0.0;
                                    if (result instanceof ApiResult.Success ok) {
                                        try {
                                            cost = usage.record(ok.usage());
                                        } catch (RuntimeException e) {
                                            log.warning("Could not book the usage: " + e);
                                        }
                                    }
                                    double booked = cost;
                                    if (closed) {
                                        release.run();
                                        return;
                                    }
                                    try {
                                        host.runMain(
                                                () ->
                                                        complete(
                                                                request,
                                                                decision,
                                                                saved,
                                                                result,
                                                                error,
                                                                booked,
                                                                release,
                                                                prompt,
                                                                original));
                                    } catch (RuntimeException e) {
                                        release.run();
                                    }
                                } finally {
                                    endApi();
                                }
                            });
        } catch (RuntimeException e) {
            endApi();
            sendOriginal(request, original, decision.mode() == Mode.CONTINUE, release);
        }
    }

    private String playerMessage(ApiResult.Kind kind) {
        PluginConfig.Messages m = config.get().messages();
        return switch (kind) {
            case NO_KEY, INVALID_KEY -> m.offline();
            case NO_CREDIT -> m.budget();
            case RATE_LIMITED, OVERLOADED -> m.busy();
            default -> m.error();
        };
    }

    /** Operational notice, grey, only to the requesting player (spec 2.4). */
    private void systemMessage(ClaudeRequest request, String text) {
        if (closed) return;
        Runnable send =
                () -> host.send(request.playerId(), Component.text(text, NamedTextColor.GRAY));
        if (host.isPrimaryThread()) {
            send.run();
        } else {
            try {
                host.runMain(send);
            } catch (RuntimeException e) {
                // Plugin disabled meanwhile.
            }
        }
    }

    /**
     * What happens once the last line of a public reply was sent: a reply to a triggered message
     * opens a fresh conversation window, a reply to a CONTINUE message extends it (spec 3.5).
     * Private replies have no window.
     */
    private Runnable windowAction(ClaudeRequest request, boolean cont) {
        if (request.channel() != Channel.PUBLIC) return null;
        UUID id = request.playerId();
        if (cont) return () -> windows.extend(id);
        return () -> {
            if (host.isOnline(id)) windows.open(id);
        };
    }

    /**
     * Main thread only. Runs a reply through splitter and humanizer and queues it. {@code
     * fromModel} is false for lines from the local pools, which keep all their parts. {@code
     * onSent} runs after the last line was sent (not when nothing was sent), before {@code onDone}.
     */
    private void reply(
            ClaudeRequest request,
            String raw,
            boolean remember,
            Runnable onDone,
            boolean droppable,
            boolean fromModel,
            Runnable onSent) {
        try {
            replyInner(request, raw, remember, onDone, droppable, fromModel, onSent);
        } catch (RuntimeException e) {
            if (onDone != null) onDone.run();
            throw e;
        }
    }

    private void replyInner(
            ClaudeRequest request,
            String raw,
            boolean remember,
            Runnable onDone,
            boolean droppable,
            boolean fromModel,
            Runnable onSent) {
        if (closed) {
            if (onDone != null) onDone.run();
            return;
        }
        Output out = output();
        List<String> lines = fromModel ? out.splitter().split(raw) : out.splitter().splitPool(raw);
        // Spec 6.1: the stored assistant part is the lines before the humanizer.
        if (remember) {
            memory.record(
                    request.playerId(), request.playerName(), request.text(), String.join("\n", lines));
        }
        // A public answer goes to everybody, so it is still sent when the asker logged out during
        // the call. A whisper has nobody to go to (fix-2).
        if (request.channel() == Channel.PRIVATE && !host.isOnline(request.playerId())) {
            if (onDone != null) onDone.run();
            return;
        }
        if (request.channel() == Channel.PRIVATE) echoWhisper(request, out);
        // The repetition guard remembers a line when it is actually sent, in its form before the
        // humanizer (spec 6.4). Typing lines (droppable) are never remembered.
        final List<String> plain = lines;
        final boolean isPublic = request.channel() == Channel.PUBLIC;
        IntConsumer sent =
                droppable
                        ? null
                        : i -> recent.record(request.playerId(), isPublic, List.of(plain.get(i)));
        lines =
                lines.stream()
                        .map(fromModel ? out.humanizer()::humanize : out.humanizer()::humanizePool)
                        .toList();
        Runnable done = onDone;
        if (onSent != null && !lines.isEmpty()) {
            done =
                    () -> {
                        try {
                            if (!closed) onSent.run();
                        } finally {
                            if (onDone != null) onDone.run();
                        }
                    };
        }
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        request.channel(), request.playerId(), lines, done, droppable, sent));
    }

    private void echoWhisper(ClaudeRequest request, Output out) {
        Component bot = Component.text(out.config().botName());
        Component msg = Component.text(request.text());
        if (out.whisperOutgoing() != null) {
            host.send(request.playerId(), out.whisperOutgoing().render(bot, msg));
        } else {
            host.send(
                    request.playerId(),
                    vanillaWhisper("commands.message.display.outgoing", bot, msg));
        }
    }

    /** Sends one finished line. Called by the dispatcher on the main thread. */
    private void send(ReplyDispatcher.Reply reply, String line) {
        if (closed) return;
        Output out = output();
        Component bot = Component.text(out.config().botName());
        Component message = formatter.format(line);
        if (reply.channel() == Channel.PUBLIC) {
            context.add(out.config().botName(), line);
            host.broadcast(out.publicTemplate().render(bot, message));
            return;
        }
        if (out.whisperIncoming() != null) {
            host.send(reply.playerId(), out.whisperIncoming().render(bot, message));
        } else {
            host.send(
                    reply.playerId(),
                    vanillaWhisper("commands.message.display.incoming", bot, message));
        }
    }

    private static Component vanillaWhisper(String key, Component name, Component message) {
        return Component.translatable(key, name, message)
                .color(NamedTextColor.GRAY)
                .decorate(TextDecoration.ITALIC);
    }

    /** Rebuilds the pipeline pieces when the config snapshot changed (reload). */
    private Output output() {
        PluginConfig cfg = config.get();
        Output current = output;
        if (current != null && current.config() == cfg) return current;
        ChatTemplate pub =
                ChatTemplate.parseOrDefault(
                        cfg.chatFormat().publicFormat(), DEFAULT_PUBLIC, log::warning);
        Output built =
                new Output(
                        cfg,
                        new OutputSplitter(cfg.output().maxLines(), cfg.output().maxLineChars()),
                        new Humanizer(
                                cfg.humanize(),
                                random,
                                host::onlineNames),
                        new RoleBreakDetector(cfg.roleBreakPatterns(), log::warning),
                        pub,
                        optionalTemplate(cfg.chatFormat().whisperIncoming()),
                        optionalTemplate(cfg.chatFormat().whisperOutgoing()));
        output = built;
        return built;
    }

    /** Empty means vanilla format (null). An invalid template warns and also falls back. */
    private ChatTemplate optionalTemplate(String template) {
        if (template == null || template.isBlank()) return null;
        try {
            return ChatTemplate.parse(template);
        } catch (RuntimeException e) {
            log.warning(
                    "Invalid whisper chat format '"
                            + template
                            + "': "
                            + e.getMessage()
                            + ". Using the vanilla format.");
            return null;
        }
    }
}
