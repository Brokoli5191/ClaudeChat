package brokoli5191.claudechat.command;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.api.AnthropicClient;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.service.BukkitChatHost;
import brokoli5191.claudechat.service.ChannelContext;
import brokoli5191.claudechat.mood.Mode;
import brokoli5191.claudechat.mood.MoodService;
import brokoli5191.claudechat.service.ChatService;
import brokoli5191.claudechat.service.ConversationWindows;
import brokoli5191.claudechat.service.DiagnosticsService;
import brokoli5191.claudechat.service.LockMode;
import brokoli5191.claudechat.service.MemoryService;
import brokoli5191.claudechat.service.PlayerNames;
import brokoli5191.claudechat.storage.SQLiteStorage;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

/** {@code /claudechat} (spec 10), registered through Brigadier. All output is grey and German. */
public final class ClaudeChatCommand {

    private static final String USE = "claudechat.use";
    private static final String ADMIN = "claudechat.admin";
    private static final int LOG_DAYS_FALLBACK = 30;

    private final ClaudeChatPlugin plugin;
    private final ChatService chat;
    private final AnthropicClient client;
    private final ChannelContext context;
    private final BukkitChatHost host;
    private final MemoryService memory;
    private final MoodService mood;
    private final DiagnosticsService diagnostics;
    private final PlayerNames names;

    public ClaudeChatCommand(
            ClaudeChatPlugin plugin,
            ChatService chat,
            AnthropicClient client,
            MemoryService memory,
            MoodService mood,
            DiagnosticsService diagnostics,
            ChannelContext context,
            BukkitChatHost host) {
        this.plugin = plugin;
        this.chat = chat;
        this.client = client;
        this.context = context;
        this.host = host;
        this.memory = memory;
        this.mood = mood;
        this.diagnostics = diagnostics;
        this.names =
                new PlayerNames(
                        new PlayerNames.Source() {
                            @Override
                            public String online(UUID id) {
                                Player p = Bukkit.getPlayer(id);
                                return p != null ? p.getName() : null;
                            }

                            @Override
                            public String cached(UUID id) {
                                // Server profile cache only (no network). Runs on an async task,
                                // never on the main thread, so no player data file is read there.
                                var profile = Bukkit.createProfile(id);
                                profile.completeFromCache();
                                return profile.getName();
                            }
                        },
                        r -> Bukkit.getScheduler().runTaskAsynchronously(plugin, r));
    }

    /** Hooks the command into the Paper command lifecycle. Call from onEnable. */
    public void register() {
        plugin.getLifecycleManager()
                .registerEventHandler(
                        LifecycleEvents.COMMANDS,
                        event ->
                                event.registrar()
                                        .register(build().build(), "Talk to and manage ClaudeChat"));
    }

    LiteralArgumentBuilder<CommandSourceStack> build() {
        SuggestionProvider<CommandSourceStack> online =
                (ctx, b) -> {
                    for (Player p : Bukkit.getOnlinePlayers()) suggest(b, p.getName());
                    return b.buildFuture();
                };
        SuggestionProvider<CommandSourceStack> blockedNames =
                (ctx, b) -> {
                    for (String n : memory.blockedNames()) suggest(b, n);
                    return b.buildFuture();
                };
        return Commands.literal("claudechat")
                .requires(s -> s.getSender().hasPermission(USE))
                .then(literal("status", USE).executes(c -> run(c.getSource(), this::status)))
                .then(
                        literal("reset", USE)
                                .executes(c -> run(c.getSource(), this::resetSelf))
                                .then(
                                        player("player", ADMIN, online)
                                                .executes(
                                                        c ->
                                                                target(
                                                                        c.getSource(),
                                                                        StringArgumentType.getString(c, "player"),
                                                                        this::resetOther))))
                .then(
                        literal("usage", USE)
                                .executes(c -> run(c.getSource(), this::usageSelf))
                                .then(
                                        literal("all", ADMIN)
                                                .executes(c -> run(c.getSource(), this::usageAll))))
                .then(
                        literal("block", ADMIN)
                                .then(
                                        player("player", ADMIN, online)
                                                .executes(
                                                        c ->
                                                                target(
                                                                        c.getSource(),
                                                                        StringArgumentType.getString(c, "player"),
                                                                        this::block))))
                .then(
                        literal("unblock", ADMIN)
                                .then(
                                        player("player", ADMIN, blockedNames)
                                                .executes(
                                                        c ->
                                                                target(
                                                                        c.getSource(),
                                                                        StringArgumentType.getString(c, "player"),
                                                                        this::unblock))))
                .then(
                        literal("lock", ADMIN)
                                .then(
                                        literal("all", ADMIN)
                                                .executes(c -> run(c.getSource(), sd -> lock(sd, LockMode.ALL))))
                                .then(
                                        literal("players", ADMIN)
                                                .executes(
                                                        c -> run(c.getSource(), sd -> lock(sd, LockMode.PLAYERS)))))
                .then(
                        literal("unlock", ADMIN)
                                .executes(c -> run(c.getSource(), sd -> lock(sd, LockMode.OFF))))
                .then(literal("mood", ADMIN).executes(c -> run(c.getSource(), this::mood)))
                .then(literal("reload", ADMIN).executes(c -> run(c.getSource(), this::reload)))
                .then(literal("debug", ADMIN).executes(c -> run(c.getSource(), this::debug)))
                .then(simulate());
    }

    /**
     * {@code /claudechat simulate <name> <public|private> <text>}: sends a request of a made-up
     * player through the whole pipeline. For end-to-end checks from the server console only.
     */
    private LiteralArgumentBuilder<CommandSourceStack> simulate() {
        SuggestionProvider<CommandSourceStack> channels =
                (ctx, b) -> {
                    suggest(b, "public");
                    suggest(b, "private");
                    return b.buildFuture();
                };
        return Commands.literal("simulate")
                .requires(s -> s.getSender() instanceof ConsoleCommandSender)
                .then(
                        Commands.argument("name", StringArgumentType.word())
                                .then(
                                        Commands.argument("channel", StringArgumentType.word())
                                                .suggests(channels)
                                                .then(
                                                        Commands.argument(
                                                                        "text",
                                                                        StringArgumentType.greedyString())
                                                                .executes(
                                                                        c ->
                                                                                simulate(
                                                                                        c.getSource(),
                                                                                        StringArgumentType.getString(c, "name"),
                                                                                        StringArgumentType.getString(c, "channel"),
                                                                                        StringArgumentType.getString(c, "text"))))));
    }

    private int simulate(CommandSourceStack source, String name, String channelName, String text) {
        CommandSender sender = source.getSender();
        if (!(sender instanceof ConsoleCommandSender)) {
            send(sender, "Nur von der Konsole.");
            return Command.SINGLE_SUCCESS;
        }
        Channel channel;
        switch (channelName.toLowerCase(Locale.ROOT)) {
            case "public" -> channel = Channel.PUBLIC;
            case "private" -> channel = Channel.PRIVATE;
            default -> {
                send(sender, "Kanal muss public oder private sein.");
                return Command.SINGLE_SUCCESS;
            }
        }
        UUID id = host.registerSimulated(name, sender);
        plugin.getLogger()
                .info("[simulate] " + name + " (" + channel.name().toLowerCase(Locale.ROOT) + "): " + text);
        ClaudeRequest request = new ClaudeRequest(id, name, text, channel);
        // Same routing as real chat: trigger word, else an open conversation window.
        if (channel == Channel.PUBLIC) chat.handlePublic(request);
        else chat.handle(request);
        // A real chat line enters the public context after the request, see ChatTriggerListener.
        if (channel == Channel.PUBLIC) context.add(name, text);
        return Command.SINGLE_SUCCESS;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> literal(String name, String perm) {
        return Commands.literal(name).requires(s -> s.getSender().hasPermission(perm));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> player(
            String name, String perm, SuggestionProvider<CommandSourceStack> suggestions) {
        return Commands.argument(name, StringArgumentType.word())
                .requires(s -> s.getSender().hasPermission(perm))
                .suggests(suggestions);
    }

    private static void suggest(com.mojang.brigadier.suggestion.SuggestionsBuilder b, String name) {
        if (name.toLowerCase(Locale.ROOT).startsWith(b.getRemainingLowerCase())) b.suggest(name);
    }

    // ---- plumbing -------------------------------------------------------------------------

    private interface Action {
        void run(CommandSender sender);
    }

    private int run(CommandSourceStack source, Action action) {
        CommandSender sender = source.getSender();
        try {
            action.run(sender);
        } catch (RuntimeException e) {
            plugin.getLogger().warning("/claudechat failed: " + e);
            send(sender, "Da ist was schiefgelaufen, siehe Serverlog.");
        }
        return Command.SINGLE_SUCCESS;
    }

    private int target(CommandSourceStack source, String name, BiConsumer<CommandSender, Target> then) {
        CommandSender sender = source.getSender();
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            then.accept(sender, new Target(online.getUniqueId(), online.getName()));
            return Command.SINGLE_SUCCESS;
        }
        memory.findUuid(name)
                .thenAccept(
                        uuid -> {
                            if (uuid == null) {
                                send(sender, "Spieler " + name + " ist unbekannt.");
                            } else {
                                then.accept(sender, new Target(uuid, name));
                            }
                        });
        return Command.SINGLE_SUCCESS;
    }

    private record Target(UUID id, String name) {}

    /** Sends grey lines to the sender, hopping to the main thread when needed. */
    private void send(CommandSender sender, String... lines) {
        Runnable r =
                () -> {
                    for (String line : lines) {
                        sender.sendMessage(Component.text(line, NamedTextColor.GRAY));
                    }
                };
        if (Bukkit.isPrimaryThread()) {
            r.run();
        } else {
            try {
                Bukkit.getScheduler().runTask(plugin, r);
            } catch (RuntimeException e) {
                // Plugin disabled meanwhile.
            }
        }
    }

    // ---- commands -------------------------------------------------------------------------

    private void status(CommandSender sender) {
        var cfg = plugin.pluginConfig();
        var key = plugin.apiKey();
        var usage = chat.usage();
        List<String> errors = diagnostics.lastErrors();
        String search =
                !cfg.webSearch().enabled()
                        ? "aus (config)"
                        : client.webSearchDisabledAtRuntime()
                                ? "aus (API hat das Tool abgelehnt)"
                                : "an (max " + cfg.webSearch().maxUses() + " pro Anfrage)";
        String budget;
        if (!cfg.pricing().complete()) {
            budget = "Preise unvollständig, alle Anfragen gesperrt";
        } else {
            budget =
                    String.format(
                            Locale.ROOT,
                            "%.4f von %.2f USD%s",
                            usage.spentToday(),
                            cfg.limits().dailyBudgetUsd(),
                            usage.blocked() ? " (erreicht, gesperrt)" : "");
        }
        send(
                sender,
                "ClaudeChat " + plugin.getPluginMeta().getVersion(),
                "Key: "
                        + (key.present()
                                ? "vorhanden (" + key.source().orElseThrow().name().toLowerCase(Locale.ROOT) + ")"
                                : "fehlt (" + key.problem().orElse("unbekannt") + ")"),
                "Modell: "
                        + cfg.model()
                        + ", Thinking: "
                        + (client.thinkingFallbackActive() ? "adaptive (Fallback)" : "aus"),
                "Websuche: " + search,
                "API: " + (errors.isEmpty() ? "keine Fehler seit dem Start" : "letzter Fehler " + errors.get(0)),
                "Budget heute: " + budget,
                "Sperre: " + memory.lockMode().describe(cfg.lock().exemptGroups()));
    }

    /** {@code lock all}, {@code lock players} and {@code unlock}: switches the mode, also when already locked. */
    private void lock(CommandSender sender, LockMode mode) {
        List<String> exempt = plugin.pluginConfig().lock().exemptGroups();
        memory.setLock(mode)
                .thenRun(
                        () -> {
                            plugin.getLogger()
                                    .info(
                                            "Lock set to "
                                                    + mode.name().toLowerCase(Locale.ROOT)
                                                    + " by "
                                                    + sender.getName()
                                                    + ".");
                            send(
                                    sender,
                                    mode == LockMode.OFF
                                            ? "Claude ist wieder entsperrt."
                                            : "Claude ist jetzt gesperrt: " + mode.describe(exempt) + ".");
                        });
    }

    private void resetSelf(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            send(sender, "Von der Konsole: /claudechat reset <Spieler>");
            return;
        }
        resetPlayer(sender, p.getUniqueId(), "Dein Verlauf");
    }

    private void resetOther(CommandSender sender, Target t) {
        resetPlayer(sender, t.id(), "Verlauf von " + t.name());
    }

    private void resetPlayer(CommandSender sender, UUID id, String what) {
        mood.reset(id);
        chat.endConversation(id);
        memory.deleteHistory(id)
                .thenAccept(n -> send(sender, what + " wurde gelöscht (" + n + " Einträge)."));
    }

    private void usageSelf(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            send(sender, "Von der Konsole: /claudechat usage all");
            return;
        }
        long today = chat.usage().dayStartMillis();
        memory.totalsSince(p.getUniqueId(), today)
                .thenCombine(
                        memory.totalsSince(p.getUniqueId(), 0),
                        (t, all) ->
                                new String[] {
                                    "Heute: " + totals(t),
                                    "Gesamt (Request-Log): " + totals(all)
                                })
                .thenAccept(lines -> send(sender, lines));
    }

    private static String totals(SQLiteStorage.Totals t) {
        return t.requests()
                + " Anfragen, "
                + t.inputTokens()
                + " Token rein, "
                + t.outputTokens()
                + " raus, "
                + t.webSearches()
                + " Suchen";
    }

    private void usageAll(CommandSender sender) {
        long today = chat.usage().dayStartMillis();
        int days = plugin.pluginConfig().requestLogDays();
        if (days <= 0) days = LOG_DAYS_FALLBACK;
        long since = System.currentTimeMillis() - days * 86_400_000L;
        final int shown = days;
        memory.totalsByPlayer(today, since)
                .thenAccept(
                        rows -> {
                            List<String> lines = new ArrayList<>();
                            lines.add("Kosten pro Spieler (heute / " + shown + " Tage):");
                            if (rows.isEmpty()) lines.add("Noch keine Anfragen.");
                            double today$ = 0;
                            double all$ = 0;
                            for (var r : rows) {
                                today$ += r.costToday();
                                all$ += r.cost30();
                                lines.add(
                                        String.format(
                                                Locale.ROOT,
                                                "%s: %.4f / %.4f USD (%d / %d Anfragen)",
                                                r.name(),
                                                r.costToday(),
                                                r.cost30(),
                                                r.requestsToday(),
                                                r.requests30()));
                            }
                            if (!rows.isEmpty()) {
                                lines.add(
                                        String.format(
                                                Locale.ROOT, "Summe: %.4f / %.4f USD", today$, all$));
                            }
                            send(sender, lines.toArray(String[]::new));
                        });
    }

    private void block(CommandSender sender, Target t) {
        memory.block(t.id(), t.name())
                .thenRun(() -> send(sender, t.name() + " ist jetzt gesperrt."));
    }

    private void unblock(CommandSender sender, Target t) {
        memory.unblock(t.id())
                .thenAccept(
                        was ->
                                send(
                                        sender,
                                        was
                                                ? t.name() + " ist wieder entsperrt."
                                                : t.name() + " war nicht gesperrt."));
    }

    /** Names of everybody in the mood state or with an open window, resolved off the main thread. */
    private java.util.concurrent.CompletableFuture<Map<UUID, String>> resolve(
            List<MoodService.PlayerState> states, List<ConversationWindows.State> wins) {
        java.util.LinkedHashSet<UUID> ids = new java.util.LinkedHashSet<>();
        states.forEach(st -> ids.add(st.player()));
        wins.forEach(w -> ids.add(w.player()));
        List<UUID> list = List.copyOf(ids);
        return names.names(list)
                .thenApply(
                        resolved -> {
                            Map<UUID, String> out = new java.util.HashMap<>();
                            for (int i = 0; i < list.size(); i++) out.put(list.get(i), resolved.get(i));
                            return out;
                        });
    }

    /** REFUSE/REDIRECT flags, refuse cooldowns and open conversation windows as grey lines. */
    private static List<String> stateLines(
            List<MoodService.PlayerState> states,
            List<ConversationWindows.State> wins,
            Map<UUID, String> nameOf) {
        List<String> lines = new ArrayList<>();
        lines.add("Laune-Zustände:");
        if (states.isEmpty()) lines.add("Keine offenen Flags, keine Refuse-Cooldowns.");
        for (var s : states) {
            List<String> parts = new ArrayList<>();
            if (s.flag() == MoodService.Flag.REFUSED) {
                parts.add("nächste Anfrage wird beantwortet (nach Ablehnung)");
            } else if (s.flag() == MoodService.Flag.REDIRECTED) {
                parts.add("nächste Anfrage wird beantwortet (nach Weiterverweis)");
            }
            if (s.refuseCooldownMinutesLeft() > 0) {
                parts.add("Refuse-Cooldown noch " + s.refuseCooldownMinutesLeft() + " min");
            }
            lines.add(nameOf.get(s.player()) + ": " + String.join(", ", parts));
        }
        lines.add("Offene Gesprächsfenster: " + wins.size());
        for (var w : wins) {
            lines.add(
                    nameOf.get(w.player())
                            + ": Zug "
                            + w.turns()
                            + " von "
                            + w.maxTurns()
                            + ", noch "
                            + w.secondsLeft()
                            + " s");
        }
        return lines;
    }

    private void mood(CommandSender sender) {
        List<MoodService.PlayerState> states = mood.snapshot();
        List<ConversationWindows.State> wins = chat.windows().snapshot();
        // Names are resolved off the main thread, the output goes through send() (main thread).
        resolve(states, wins)
                .thenAccept(
                        resolved -> {
                            List<String> lines = stateLines(states, wins, resolved);
                            StringBuilder modes = new StringBuilder("Modi heute: ");
                            boolean first = true;
                            for (Map.Entry<Mode, Integer> e : diagnostics.modesToday().entrySet()) {
                                if (!first) modes.append(", ");
                                first = false;
                                modes.append(e.getKey().name().toLowerCase(Locale.ROOT)).append(' ').append(e.getValue());
                            }
                            lines.add(modes.toString());
                            lines.add("Davon continue mit skip: " + diagnostics.skipsToday());
                            lines.add("Rollenausfälle heute: " + diagnostics.roleBreaksToday());
                            send(sender, lines.toArray(String[]::new));
                        });
    }

    private void reload(CommandSender sender) {
        plugin.reloadAsync(
                result -> {
                    if (result.alreadyRunning()) {
                        send(sender, "Ein Reload läuft schon.");
                        return;
                    }
                    if (!result.ok()) {
                        plugin.getLogger()
                                .warning("Reload failed, keeping the old settings: " + result.error());
                        send(
                                sender,
                                "Reload fehlgeschlagen, die alten Einstellungen bleiben aktiv (siehe Serverlog).");
                        return;
                    }
                    var key = plugin.apiKey();
                    send(
                            sender,
                            "ClaudeChat neu geladen: config, persona.md, knowledge.md, refusals.txt, redirects.txt, Key.",
                            key.present()
                                    ? "Key: vorhanden ("
                                            + key.source().orElseThrow().name().toLowerCase(Locale.ROOT)
                                            + ")"
                                    : "Key: fehlt (" + key.problem().orElse("unbekannt") + ")");
                });
    }

    private void debug(CommandSender sender) {
        var limits = chat.limits();
        int max = Math.max(plugin.pluginConfig().limits().maxConcurrent(), 1);
        int free = limits.availableGlobal();
        List<Long> lat = diagnostics.latencies();
        String latency =
                lat.isEmpty()
                        ? "noch keine"
                        : "letzte "
                                + lat.size()
                                + ": Schnitt "
                                + (long) lat.stream().mapToLong(Long::longValue).average().orElse(0)
                                + " ms, Max "
                                + lat.stream().mapToLong(Long::longValue).max().orElse(0)
                                + " ms";
        List<MoodService.PlayerState> states = mood.snapshot();
        List<ConversationWindows.State> wins = chat.windows().snapshot();
        resolve(states, wins)
                .thenCompose(
                        debugNames ->
                                names.names(List.copyOf(limits.inFlightPlayers()))
                                        .thenCombine(
                                                memory.dbSizeBytes(),
                                                (inFlight, size) -> {
                            List<String> lines = new ArrayList<>();
                            lines.add(
                                    "In-flight: "
                                            + inFlight.size()
                                            + (inFlight.isEmpty() ? "" : " (" + String.join(", ", inFlight) + ")"));
                            lines.add("Semaphore: " + (max - free) + " von " + max + " belegt");
                            lines.add("Latenz: " + latency);
                            lines.addAll(stateLines(states, wins, debugNames));
                            List<String> errors = diagnostics.lastErrors();
                            lines.add(errors.isEmpty() ? "Letzte Fehler: keine" : "Letzte Fehler:");
                            for (String e : errors) lines.add("- " + e);
                            lines.add(
                                    "DB: "
                                            + (size < 0
                                                    ? "unbekannt"
                                                    : String.format(Locale.ROOT, "%.1f KB", size / 1024.0)));
                            send(sender, lines.toArray(String[]::new));
                            return null;
                                                }));
    }
}
