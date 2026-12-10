package brokoli5191.claudechat;

import brokoli5191.claudechat.command.ClaudeChatCommand;
import brokoli5191.claudechat.config.ApiKeyLoader;
import brokoli5191.claudechat.api.AnthropicClient;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.config.PluginState;
import brokoli5191.claudechat.config.SaltStore;
import brokoli5191.claudechat.listener.ChatTriggerListener;
import brokoli5191.claudechat.event.EventFeed;
import brokoli5191.claudechat.listener.MsgInterceptListener;
import brokoli5191.claudechat.listener.ServerEventListener;
import brokoli5191.claudechat.mood.MoodService;
import brokoli5191.claudechat.mood.LinePool;
import brokoli5191.claudechat.service.BukkitChatHost;
import brokoli5191.claudechat.service.ChannelContext;
import brokoli5191.claudechat.service.ChatService;
import brokoli5191.claudechat.service.ConversationWindows;
import brokoli5191.claudechat.service.ShutdownBudget;
import brokoli5191.claudechat.service.DiagnosticsService;
import brokoli5191.claudechat.service.LimitService;
import brokoli5191.claudechat.service.MemoryService;
import brokoli5191.claudechat.service.UsageService;
import brokoli5191.claudechat.storage.SQLiteStorage;
import java.net.http.HttpClient;
import java.time.Duration;
import java.nio.file.Files;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class ClaudeChatPlugin extends JavaPlugin {

    /** Bundled resources copied to the plugin folder on first start, never overwritten. */
    private static final List<String> RESOURCES =
            List.of("config.yml", "persona.md", "knowledge.md", "refusals.txt", "redirects.txt");

    /** Everything reload swaps, replaced as one unit on the main thread. */
    private volatile PluginState state;
    /** The missing-key error is logged once per outage, not on every reload (spec 7). */
    private boolean missingKeyLogged;
    private final AtomicBoolean reloading = new AtomicBoolean();
    private String minecraftVersion = "";
    private MemoryService memory;
    private ChannelContext channelContext;
    private MoodService mood;
    private EventFeed eventFeed;
    private ChatService chatService;
    private AnthropicClient apiClient;

    /** Result of {@link #reloadAsync}, delivered on the main thread. */
    public record ReloadResult(boolean ok, boolean alreadyRunning, String error) {}

    @Override
    public void onEnable() {
        minecraftVersion = Bukkit.getMinecraftVersion();
        for (String name : RESOURCES) {
            if (!Files.exists(getDataFolder().toPath().resolve(name))) {
                saveResource(name, false);
            }
        }
        try {
            if (ApiKeyLoader.createTemplate(getDataFolder().toPath())) {
                getLogger()
                        .info(
                                "Created plugins/ClaudeChat/"
                                        + ApiKeyLoader.FILE_NAME
                                        + ". Put the Anthropic API key into it and run /claudechat reload.");
            }
        } catch (java.io.IOException e) {
            getLogger().warning("Could not create " + ApiKeyLoader.FILE_NAME + ": " + e.getMessage());
        }
        try {
            apply(loadState(false));
        } catch (RuntimeException e) {
            getLogger().severe("Could not load the settings: " + e + ". Disabling ClaudeChat.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            memory =
                    new MemoryService(
                            new SQLiteStorage(getDataFolder().toPath().resolve("history.db")),
                            () -> pluginConfig().memory(),
                            getLogger()::warning);
        } catch (Exception e) {
            getLogger().severe("Could not open history.db: " + e + ". Disabling ClaudeChat.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        BukkitChatHost host = new BukkitChatHost(this);
        channelContext =
                new ChannelContext(() -> pluginConfig().publicContext(), java.time.Clock.systemUTC());
        eventFeed = new EventFeed(() -> pluginConfig().events(), java.time.Clock.systemUTC());
        mood =
                new MoodService(
                        () -> pluginConfig().mood(),
                        () -> pluginConfig().redirect(),
                        host::onlineNames,
                        new Random(),
                        java.time.Clock.systemUTC());
        java.time.Clock clock = java.time.Clock.systemUTC();
        UsageService usage =
                new UsageService(
                        () -> pluginConfig().limits(),
                        () -> pluginConfig().pricing(),
                        clock,
                        getLogger()::warning,
                        (day, u, cost) -> memory.addDailyUsage(day, u, cost));
        // Pick up what was spent earlier today before a restart (async, never on the main thread).
        String today = usage.today();
        memory.dailyCost(today).thenAccept(amount -> usage.seed(today, amount));
        ConversationWindows windows =
                new ConversationWindows(() -> pluginConfig().conversation(), clock);
        LimitService limits = new LimitService(() -> pluginConfig().limits(), clock);
        memory.loadBlocked();
        memory.loadLock();
        memory.cleanupEmptyPairs();
        DiagnosticsService diagnostics = new DiagnosticsService(clock, usage::zone);
        AnthropicClient client =
                new AnthropicClient(
                        HttpClient.newHttpClient(),
                        () -> AnthropicClient.Settings.from(pluginConfig()),
                        () -> apiKey().key().orElse(null),
                        loadSalt(),
                        getLogger()::warning);
        apiClient = client;
        ChatService chat =
                new ChatService(
                        host,
                        new ChatService.Sources(
                                this::pluginConfig, this::systemPrompt, this::refusals, this::redirects),
                        client,
                        memory,
                        channelContext,
                        eventFeed,
                        mood,
                        windows,
                        limits,
                        usage,
                        diagnostics,
                        getLogger(),
                        new Random());
        chatService = chat;
        new ClaudeChatCommand(this, chat, client, memory, mood, diagnostics, channelContext, host)
                .register();
        getServer().getPluginManager().registerEvents(new ServerEventListener(this, eventFeed), this);
        getServer()
                .getPluginManager()
                .registerEvents(new ChatTriggerListener(this, chat, channelContext), this);
        getServer().getPluginManager().registerEvents(new MsgInterceptListener(this, chat), this);
        getLogger().info("ClaudeChat " + getPluginMeta().getVersion() + " enabled.");
    }

    private String loadSalt() {
        try {
            return SaltStore.loadOrCreate(getDataFolder().toPath().resolve("salt"));
        } catch (java.io.IOException e) {
            getLogger()
                    .warning("Could not persist the user-id salt (" + e.getMessage() + "). Using a temporary one.");
            return java.util.UUID.randomUUID().toString();
        }
    }

    @Override
    public void onDisable() {
        // Order matters (spec 8). First stop the chat service: no more replies, nothing scheduled,
        // and wait for running API calls so that their cost is booked while the database is still
        // open. Then close the HTTP client (cancels what is still running and ends its selector
        // thread). Only then close the database. All steps share one budget of 5 seconds, each
        // gets what is left of it.
        ShutdownBudget budget = new ShutdownBudget(Duration.ofSeconds(5));
        if (chatService != null) budget.step(chatService::shutdown);
        if (apiClient != null) budget.step(apiClient::shutdown);
        if (memory != null) budget.step(memory::close);
    }

    /** Reads all reloadable files. Only file I/O, safe on any thread. */
    private PluginState.Loaded loadState(boolean strict) {
        return PluginState.load(
                getDataFolder().toPath(),
                this::getResource,
                System::getenv,
                minecraftVersion,
                strict);
    }

    /** Main thread only: makes a loaded snapshot the current one and logs what changed. */
    private void apply(PluginState.Loaded loaded) {
        loaded.warnings().forEach(getLogger()::warning);
        loaded.infos().forEach(getLogger()::info);
        state = loaded.state();
        var key = loaded.state().apiKey();
        if (key.present()) {
            missingKeyLogged = false;
            getLogger().info("API key loaded from " + key.source().orElseThrow() + ".");
        } else if (!missingKeyLogged) {
            missingKeyLogged = true;
            getLogger()
                    .severe(
                            "No Anthropic API key found ("
                                    + key.problem().orElse("unknown reason")
                                    + "). ClaudeChat stays active but will answer with an offline"
                                    + " notice. Set "
                                    + ApiKeyLoader.ENV_VAR
                                    + " or put the key into plugins/ClaudeChat/"
                                    + ApiKeyLoader.FILE_NAME
                                    + " and run /claudechat reload.");
        }
    }

    /**
     * Re-reads config.yml, persona.md, knowledge.md, refusals.txt, redirects.txt and the API key
     * (spec 10). The files are read on an async task, the finished snapshot replaces the old one on
     * the main thread, where {@code done} is called too. On any failure the old state stays active.
     * Call from the main thread.
     */
    public void reloadAsync(Consumer<ReloadResult> done) {
        if (!reloading.compareAndSet(false, true)) {
            done.accept(new ReloadResult(false, true, null));
            return;
        }
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        this,
                        () -> {
                            PluginState.Loaded loaded = null;
                            Exception failure = null;
                            try {
                                loaded = loadState(true);
                            } catch (RuntimeException e) {
                                failure = e;
                            }
                            PluginState.Loaded result = loaded;
                            Exception error = failure;
                            try {
                                Bukkit.getScheduler()
                                        .runTask(
                                                this,
                                                () -> {
                                                    try {
                                                        if (result != null) apply(result);
                                                    } finally {
                                                        reloading.set(false);
                                                    }
                                                    done.accept(
                                                            result != null
                                                                    ? new ReloadResult(true, false, null)
                                                                    : new ReloadResult(
                                                                            false, false, error.getMessage()));
                                                });
                            } catch (RuntimeException e) {
                                // Plugin disabled meanwhile: nothing to swap.
                                reloading.set(false);
                            }
                        });
    }

    public String systemPrompt() {
        return state.systemPrompt();
    }

    public LinePool refusals() {
        return state.refusals();
    }

    public LinePool redirects() {
        return state.redirects();
    }

    public MoodService mood() {
        return mood;
    }

    public PluginConfig pluginConfig() {
        return state.config();
    }

    public ApiKeyLoader.Result apiKey() {
        return state.apiKey();
    }
}
