package brokoli5191.claudechat;

import brokoli5191.claudechat.command.ClaudeChatCommand;
import brokoli5191.claudechat.config.ApiKeyLoader;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.listener.ChatTriggerListener;
import brokoli5191.claudechat.event.EventFeed;
import brokoli5191.claudechat.listener.MsgInterceptListener;
import brokoli5191.claudechat.listener.ServerEventListener;
import brokoli5191.claudechat.mood.MoodService;
import brokoli5191.claudechat.mood.LinePool;
import brokoli5191.claudechat.service.PromptBuilder;
import brokoli5191.claudechat.service.ChannelContext;
import brokoli5191.claudechat.service.ChatService;
import brokoli5191.claudechat.service.DiagnosticsService;
import brokoli5191.claudechat.service.LimitService;
import brokoli5191.claudechat.service.MemoryService;
import brokoli5191.claudechat.service.UsageService;
import brokoli5191.claudechat.storage.SQLiteStorage;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public final class ClaudeChatPlugin extends JavaPlugin {

    /** Bundled resources copied to the plugin folder on first start, never overwritten. */
    private static final List<String> RESOURCES =
            List.of("config.yml", "persona.md", "knowledge.md", "refusals.txt", "redirects.txt");

    private volatile PluginConfig pluginConfig;
    private volatile ApiKeyLoader.Result apiKey;
    /** The missing-key error is logged once per outage, not on every reload (spec 7). */
    private boolean missingKeyLogged;
    private MemoryService memory;
    private ChannelContext channelContext;
    private volatile String systemPrompt = "";
    private volatile LinePool refusals = new LinePool(List.of(), new Random());
    private volatile LinePool redirects = new LinePool(List.of(), new Random());
    private MoodService mood;
    private EventFeed eventFeed;

    @Override
    public void onEnable() {
        for (String name : RESOURCES) {
            if (!Files.exists(getDataFolder().toPath().resolve(name))) {
                saveResource(name, false);
            }
        }
        reloadAll();
        try {
            memory =
                    new MemoryService(
                            new SQLiteStorage(getDataFolder().toPath().resolve("history.db")),
                            () -> pluginConfig.memory(),
                            getLogger()::warning);
        } catch (Exception e) {
            getLogger().severe("Could not open history.db: " + e + ". Disabling ClaudeChat.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        channelContext =
                new ChannelContext(() -> pluginConfig.publicContext(), java.time.Clock.systemUTC());
        eventFeed = new EventFeed(() -> pluginConfig.events(), java.time.Clock.systemUTC());
        mood =
                new MoodService(
                        () -> pluginConfig.mood(),
                        () -> pluginConfig.redirect(),
                        () -> Bukkit.getOnlinePlayers().stream().map(p -> p.getName()).toList(),
                        new Random(),
                        java.time.Clock.systemUTC());
        java.time.Clock clock = java.time.Clock.systemUTC();
        UsageService usage =
                new UsageService(
                        () -> pluginConfig.limits(),
                        () -> pluginConfig.pricing(),
                        clock,
                        getLogger()::warning,
                        (day, u, cost) -> memory.addDailyUsage(day, u, cost));
        // Pick up what was spent earlier today before a restart (async, never on the main thread).
        String today = usage.today();
        memory.dailyCost(today).thenAccept(amount -> usage.seed(today, amount));
        LimitService limits = new LimitService(() -> pluginConfig.limits(), clock);
        memory.loadBlocked();
        DiagnosticsService diagnostics = new DiagnosticsService(clock, usage::zone);
        ChatService chat =
                new ChatService(
                        this, memory, channelContext, eventFeed, mood, limits, usage, diagnostics);
        new ClaudeChatCommand(this, chat, memory, mood, diagnostics).register();
        getServer().getPluginManager().registerEvents(new ServerEventListener(this, eventFeed), this);
        getServer()
                .getPluginManager()
                .registerEvents(new ChatTriggerListener(this, chat, channelContext), this);
        getServer().getPluginManager().registerEvents(new MsgInterceptListener(this, chat), this);
        getLogger().info("ClaudeChat " + getPluginMeta().getVersion() + " enabled.");
    }

    @Override
    public void onDisable() {
        if (memory != null) memory.close();
    }

    /**
     * Re-reads config.yml, persona.md, knowledge.md, refusals.txt, redirects.txt and the API key
     * (spec 10). Throws before touching any state when the config cannot be built.
     */
    public synchronized void reloadAll() {
        reloadConfig();
        YamlConfiguration defaults = new YamlConfiguration();
        try (Reader r =
                new InputStreamReader(getResource("config.yml"), StandardCharsets.UTF_8)) {
            defaults.load(r);
        } catch (Exception e) {
            throw new IllegalStateException("bundled config.yml is unreadable", e);
        }
        pluginConfig = PluginConfig.from(getConfig(), defaults);

        loadPromptFiles();

        apiKey = ApiKeyLoader.load(System::getenv, getDataFolder().toPath());
        if (apiKey.present()) {
            missingKeyLogged = false;
            getLogger().info("API key loaded from " + apiKey.source().orElseThrow() + ".");
        } else if (!missingKeyLogged) {
            missingKeyLogged = true;
            getLogger()
                    .severe(
                            "No Anthropic API key found. ClaudeChat stays active but will answer"
                                    + " with an offline notice. Set "
                                    + ApiKeyLoader.ENV_VAR
                                    + " or put the key into plugins/ClaudeChat/"
                                    + ApiKeyLoader.FILE_NAME
                                    + ".");
        }
    }

    /** Reads persona.md, knowledge.md, refusals.txt and redirects.txt from the plugin folder. */
    private void loadPromptFiles() {
        Path dir = getDataFolder().toPath();
        String persona = readText(dir.resolve("persona.md"));
        String knowledge = readText(dir.resolve("knowledge.md"));
        int bytes = persona.getBytes(StandardCharsets.UTF_8).length
                + knowledge.getBytes(StandardCharsets.UTF_8).length;
        if (bytes >= PromptBuilder.SIZE_WARNING_BYTES) {
            getLogger()
                    .warning(
                            "persona.md and knowledge.md together are "
                                    + bytes / 1024
                                    + " KB. Large prompts cost more per request.");
        }
        systemPrompt =
                PromptBuilder.buildSystem(
                        pluginConfig.systemPrompt(), Bukkit.getMinecraftVersion(), persona, knowledge);
        try {
            refusals = LinePool.load(dir.resolve("refusals.txt"), new Random());
        } catch (java.io.IOException e) {
            getLogger().warning("Could not read refusals.txt: " + e.getMessage());
        }
        try {
            redirects = LinePool.load(dir.resolve("redirects.txt"), new Random());
        } catch (java.io.IOException e) {
            getLogger().warning("Could not read redirects.txt: " + e.getMessage());
        }
    }

    private String readText(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            getLogger().warning("Could not read " + file.getFileName() + ": " + e.getMessage());
            return "";
        }
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public LinePool refusals() {
        return refusals;
    }

    public LinePool redirects() {
        return redirects;
    }

    public MoodService mood() {
        return mood;
    }

    public PluginConfig pluginConfig() {
        return pluginConfig;
    }

    public ApiKeyLoader.Result apiKey() {
        return apiKey;
    }
}
