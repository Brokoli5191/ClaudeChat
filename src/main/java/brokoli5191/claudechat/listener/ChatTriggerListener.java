package brokoli5191.claudechat.listener;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ClaudeRequest;
import brokoli5191.claudechat.service.ChannelContext;
import brokoli5191.claudechat.service.ChatService;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Public trigger: the word "claude" in a chat message, or an untriggered message inside the
 * player's conversation window. Never cancels the message.
 */
public final class ChatTriggerListener implements Listener {

    private final ClaudeChatPlugin plugin;
    private final ChatService chat;
    private final ChannelContext context;

    public ChatTriggerListener(ClaudeChatPlugin plugin, ChatService chat, ChannelContext context) {
        this.plugin = plugin;
        this.chat = chat;
        this.context = context;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        Player p = event.getPlayer();
        // handle() snapshots the context synchronously, so the message is added afterwards and
        // does not show up twice in the prompt.
        // The routing (trigger word, else open window) lives in ChatService.handlePublic.
        chat.handlePublic(new ClaudeRequest(p.getUniqueId(), p.getName(), text, Channel.PUBLIC));
        context.add(p.getName(), text);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        chat.playerQuit(event.getPlayer().getUniqueId());
    }
}
