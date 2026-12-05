package brokoli5191.claudechat.service;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.api.AnthropicClient;
import brokoli5191.claudechat.api.ApiResult;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.config.SaltStore;
import brokoli5191.claudechat.mood.Mode;
import brokoli5191.claudechat.format.ChatTemplate;
import brokoli5191.claudechat.format.ReplyFormatter;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.output.Humanizer;
import brokoli5191.claudechat.output.OutputSplitter;
import brokoli5191.claudechat.output.ReplyDispatcher;
import brokoli5191.claudechat.output.RoleBreakDetector;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Random;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Entry point for every addressed message: asks the API and sends the reply through the output
 * pipeline. Memory is wired in (phase 5). Mood and limits (phases 6 and 7) are not yet, so every
 * request is still an ANSWER.
 */
public final class ChatService {

    private static final String FALLBACK_REFUSAL = "na";

    private static final String DEFAULT_PUBLIC = "&7[&cAI&7] &f{name}&7: &f{message}";

    /** Everything derived from one PluginConfig snapshot. */
    private record Output(
            PluginConfig config,
            OutputSplitter splitter,
            Humanizer humanizer,
            RoleBreakDetector roleBreak,
            ChatTemplate publicTemplate,
            ChatTemplate whisperIncoming,
            ChatTemplate whisperOutgoing) {}

    private final ClaudeChatPlugin plugin;
    private final Random random = new Random();
    private final ReplyFormatter formatter = new ReplyFormatter();
    private final ReplyDispatcher dispatcher;
    private final AnthropicClient client;
    private final MemoryService memory;
    private final ChannelContext context;
    private Output output;

    public ChatService(ClaudeChatPlugin plugin, MemoryService memory, ChannelContext context) {
        this.plugin = plugin;
        this.memory = memory;
        this.context = context;
        this.dispatcher =
                new ReplyDispatcher(
                        (task, ticks) -> Bukkit.getScheduler().runTaskLater(plugin, task, ticks),
                        id -> Bukkit.getPlayer(id) != null,
                        this::send,
                        () -> plugin.pluginConfig().output());
        this.client =
                new AnthropicClient(
                        HttpClient.newHttpClient(),
                        () -> AnthropicClient.Settings.from(plugin.pluginConfig()),
                        () -> plugin.apiKey().key().orElse(null),
                        loadSalt(),
                        plugin.getLogger()::warning);
    }

    private String loadSalt() {
        try {
            return SaltStore.loadOrCreate(plugin.getDataFolder().toPath().resolve("salt"));
        } catch (java.io.IOException e) {
            plugin.getLogger()
                    .warning("Could not persist the user-id salt (" + e.getMessage() + "). Using a temporary one.");
            return java.util.UUID.randomUUID().toString();
        }
    }

    /** Safe to call from any thread. */
    public void handle(ClaudeRequest request) {
        // Snapshot now, before later chat lines arrive while the history loads.
        List<String> chat = request.channel() == Channel.PUBLIC ? context.snapshot() : List.of();
        String userTurn =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                Mode.ANSWER,
                                0,
                                List.of(),
                                chat,
                                null,
                                request.playerName(),
                                request.channel(),
                                request.text()));
        memory.history(request.playerId())
                .thenCompose(
                        history ->
                                client.send(
                                        new AnthropicClient.Request(
                                                request.playerId(),
                                                plugin.systemPrompt(),
                                                history,
                                                userTurn)))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(plugin, () -> complete(request, result, error)));
    }

    /** Main thread only. */
    private void complete(ClaudeRequest request, ApiResult result, Throwable error) {
        if (error != null || result == null) {
            plugin.getLogger().warning("API request failed unexpectedly: " + error);
            systemMessage(request, plugin.pluginConfig().messages().error());
            return;
        }
        switch (result) {
            case ApiResult.Success ok -> {
                String text = ok.text();
                boolean refuse = ok.localRefusal();
                if (!refuse && output().roleBreak().matches(text)) {
                    plugin.getLogger()
                            .fine("Role break in reply, request " + ok.requestId() + ". Replaced.");
                    refuse = true;
                }
                reply(request, refuse ? plugin.refusals().next(FALLBACK_REFUSAL) : text, true);
            }
            case ApiResult.Failure f -> {
                plugin.getLogger()
                        .warning(
                                "API call failed: "
                                        + f.kind()
                                        + " ("
                                        + f.detail()
                                        + ")"
                                        + (f.requestId() == null ? "" : ", request " + f.requestId()));
                systemMessage(request, playerMessage(f.kind()));
            }
        }
    }

    private String playerMessage(ApiResult.Kind kind) {
        PluginConfig.Messages m = plugin.pluginConfig().messages();
        return switch (kind) {
            case NO_KEY, INVALID_KEY -> m.offline();
            case NO_CREDIT -> m.budget();
            case RATE_LIMITED, OVERLOADED -> m.busy();
            default -> m.error();
        };
    }

    /** Operational notice, grey, only to the requesting player (spec 2.4). */
    private void systemMessage(ClaudeRequest request, String text) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player != null) player.sendMessage(Component.text(text, NamedTextColor.GRAY));
    }

    /** Main thread only. Runs a raw model reply through splitter and humanizer and queues it. */
    private void reply(ClaudeRequest request, String raw, boolean remember) {
        Output out = output();
        List<String> lines = out.splitter().split(raw);
        // Spec 6.1: the stored assistant part is the lines before the humanizer.
        if (remember) {
            memory.record(
                    request.playerId(), request.playerName(), request.text(), String.join("\n", lines));
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null) return;
        if (request.channel() == Channel.PRIVATE) echoWhisper(player, request.text(), out);
        lines = lines.stream().map(out.humanizer()::humanize).toList();
        dispatcher.submit(
                new ReplyDispatcher.Reply(request.channel(), request.playerId(), lines, null));
    }

    private void echoWhisper(Player player, String text, Output out) {
        Component bot = Component.text(out.config().botName());
        Component msg = Component.text(text);
        if (out.whisperOutgoing() != null) {
            player.sendMessage(out.whisperOutgoing().render(bot, msg));
        } else {
            player.sendMessage(vanillaWhisper("commands.message.display.outgoing", bot, msg));
        }
    }

    /** Sends one finished line. Called by the dispatcher on the main thread. */
    private void send(ReplyDispatcher.Reply reply, String line) {
        Output out = output();
        Component bot = Component.text(out.config().botName());
        Component message = formatter.format(line);
        if (reply.channel() == Channel.PUBLIC) {
            context.add(out.config().botName(), line);
            Bukkit.broadcast(out.publicTemplate().render(bot, message));
            return;
        }
        Player player = Bukkit.getPlayer(reply.playerId());
        if (player == null) return;
        if (out.whisperIncoming() != null) {
            player.sendMessage(out.whisperIncoming().render(bot, message));
        } else {
            player.sendMessage(vanillaWhisper("commands.message.display.incoming", bot, message));
        }
    }

    private static Component vanillaWhisper(String key, Component name, Component message) {
        return Component.translatable(key, name, message)
                .color(NamedTextColor.GRAY)
                .decorate(TextDecoration.ITALIC);
    }

    /** Rebuilds the pipeline pieces when the config snapshot changed (reload). */
    private Output output() {
        PluginConfig cfg = plugin.pluginConfig();
        Output current = output;
        if (current != null && current.config() == cfg) return current;
        var log = plugin.getLogger();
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
                                () ->
                                        Bukkit.getOnlinePlayers().stream()
                                                .map(Player::getName)
                                                .toList()),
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
            plugin.getLogger()
                    .warning(
                            "Invalid whisper chat format '"
                                    + template
                                    + "': "
                                    + e.getMessage()
                                    + ". Using the vanilla format.");
            return null;
        }
    }
}
