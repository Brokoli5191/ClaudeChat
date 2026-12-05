package brokoli5191.claudechat.listener;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.service.ChatService;
import java.time.Clock;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Private trigger: /msg Claude and, while it applies, /r. Console and command blocks never get here. */
public final class MsgInterceptListener implements Listener {

    static final String USAGE = "Verwendung: /msg Claude <Nachricht>";

    private final ClaudeChatPlugin plugin;
    private final ChatService chat;
    private final WhisperTracker tracker = new WhisperTracker(Clock.systemUTC());

    public MsgInterceptListener(ClaudeChatPlugin plugin, ChatService chat) {
        this.plugin = plugin;
        this.chat = chat;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        PluginConfig.Triggers t = plugin.pluginConfig().triggers();
        if (!t.msgCommand()) return;
        var parsed =
                MsgCommandParser.parse(
                        event.getMessage(), lower(t.msgAliases()), lower(t.replyAliases()));
        if (parsed.isEmpty()) return;
        MsgCommandParser.Parsed cmd = parsed.get();
        Player p = event.getPlayer();

        boolean forClaude;
        if (cmd.kind() == MsgCommandParser.Kind.REPLY) {
            forClaude = tracker.replyActive(p.getUniqueId(), t.replyWindowMinutes());
        } else {
            forClaude = cmd.targetsClaude();
            if (!forClaude && !cmd.target().isEmpty()) tracker.clear(p.getUniqueId());
        }
        if (!forClaude) return;

        event.setCancelled(true);
        if (cmd.message().isEmpty()) {
            p.sendMessage(Component.text(USAGE, NamedTextColor.GRAY));
            return;
        }
        tracker.markClaude(p.getUniqueId());
        chat.handle(
                new ClaudeRequest(p.getUniqueId(), p.getName(), cmd.message(), Channel.PRIVATE));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        tracker.clear(event.getPlayer().getUniqueId());
    }

    private static Set<String> lower(java.util.List<String> in) {
        Set<String> out = new HashSet<>();
        for (String s : in) out.add(s.toLowerCase(Locale.ROOT));
        return out;
    }
}
