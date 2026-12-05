package brokoli5191.claudechat.service;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.format.ChatTemplate;
import brokoli5191.claudechat.format.ReplyFormatter;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.output.Humanizer;
import brokoli5191.claudechat.output.OutputSplitter;
import brokoli5191.claudechat.output.ReplyDispatcher;
import brokoli5191.claudechat.output.RoleBreakDetector;
import java.util.List;
import java.util.Random;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Entry point for every addressed message. Until the API client exists (phase 4) it answers with
 * a fixed three-line dummy reply, but sends it through the real output pipeline.
 */
public final class ChatService {

    static final String DUMMY_REPLY = "na\nwarte kurz\nokay";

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
    private Output output;

    public ChatService(ClaudeChatPlugin plugin) {
        this.plugin = plugin;
        this.dispatcher =
                new ReplyDispatcher(
                        (task, ticks) -> Bukkit.getScheduler().runTaskLater(plugin, task, ticks),
                        id -> Bukkit.getPlayer(id) != null,
                        this::send,
                        () -> plugin.pluginConfig().output());
    }

    /** Safe to call from any thread. */
    public void handle(ClaudeRequest request) {
        Bukkit.getScheduler().runTask(plugin, () -> reply(request, DUMMY_REPLY));
    }

    /** Main thread only. Runs a raw model reply through splitter and humanizer and queues it. */
    private void reply(ClaudeRequest request, String raw) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null) return;
        Output out = output();
        if (request.channel() == Channel.PRIVATE) echoWhisper(player, request.text(), out);
        List<String> lines = out.splitter().split(raw);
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
