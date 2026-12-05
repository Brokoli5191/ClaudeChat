package brokoli5191.claudechat.service;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Entry point for every addressed message. Phase 2 only answers with a fixed dummy line; later
 * phases replace the body with mood, limits, API call and output pipeline.
 */
public final class ChatService {

    static final String DUMMY_REPLY = "na";

    private final ClaudeChatPlugin plugin;

    public ChatService(ClaudeChatPlugin plugin) {
        this.plugin = plugin;
    }

    /** Safe to call from any thread. */
    public void handle(ClaudeRequest request) {
        Bukkit.getScheduler().runTask(plugin, () -> deliverDummy(request));
    }

    private void deliverDummy(ClaudeRequest request) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null) return;
        String bot = plugin.pluginConfig().botName();
        if (request.channel() == Channel.PRIVATE) {
            // Vanilla whisper format: gray italic, translatable keys of /msg.
            Component botName = Component.text(bot);
            player.sendMessage(
                    Component.translatable(
                                    "commands.message.display.outgoing",
                                    botName,
                                    Component.text(request.text()))
                            .color(NamedTextColor.GRAY)
                            .decorate(TextDecoration.ITALIC));
            player.sendMessage(
                    Component.translatable(
                                    "commands.message.display.incoming",
                                    botName,
                                    Component.text(DUMMY_REPLY))
                            .color(NamedTextColor.GRAY)
                            .decorate(TextDecoration.ITALIC));
        } else {
            // Placeholder look until ChatTemplate exists (phase 3).
            Bukkit.broadcast(
                    Component.text("[AI] " + bot + ": " + DUMMY_REPLY, NamedTextColor.GRAY));
        }
    }
}
