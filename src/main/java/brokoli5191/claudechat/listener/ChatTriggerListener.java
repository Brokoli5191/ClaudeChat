package brokoli5191.claudechat.listener;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.service.ChatService;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/** Public trigger: the word "claude" in a chat message. Never cancels the message. */
public final class ChatTriggerListener implements Listener {

    private final ClaudeChatPlugin plugin;
    private final ChatService chat;

    public ChatTriggerListener(ClaudeChatPlugin plugin, ChatService chat) {
        this.plugin = plugin;
        this.chat = chat;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        if (!plugin.pluginConfig().triggers().chatWord()) return;
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (!ChatTrigger.matches(text)) return;
        Player p = event.getPlayer();
        chat.handle(new ClaudeRequest(p.getUniqueId(), p.getName(), text, Channel.PUBLIC));
    }
}
