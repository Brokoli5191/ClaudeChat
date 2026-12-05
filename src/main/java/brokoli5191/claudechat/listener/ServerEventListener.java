package brokoli5191.claudechat.listener;

import brokoli5191.claudechat.ClaudeChatPlugin;
import brokoli5191.claudechat.event.EventFeed;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Feeds the EventFeed from vanilla events (spec 6.3). Never changes an event. */
public final class ServerEventListener implements Listener {

    private final ClaudeChatPlugin plugin;
    private final EventFeed feed;

    public ServerEventListener(ClaudeChatPlugin plugin, EventFeed feed) {
        this.plugin = plugin;
        this.feed = feed;
    }

    /** Vanilla message as plain text. Translatable parts are rendered in English first. */
    static String plain(Component c) {
        if (c == null) return null;
        return PlainTextComponentSerializer.plainText()
                .serialize(GlobalTranslator.render(c, Locale.US));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!plugin.pluginConfig().events().deaths()) return;
        String text = plain(event.deathMessage());
        feed.add(text != null ? text : event.getPlayer().getName() + " died");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        if (!plugin.pluginConfig().events().advancements()) return;
        var display = event.getAdvancement().getDisplay();
        if (display == null || !display.doesAnnounceToChat()) return;
        feed.add(plain(event.message()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!plugin.pluginConfig().events().joinQuit()) return;
        String text = plain(event.joinMessage());
        feed.add(text != null ? text : event.getPlayer().getName() + " joined the game");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (!plugin.pluginConfig().events().joinQuit()) return;
        String text = plain(event.quitMessage());
        feed.add(text != null ? text : event.getPlayer().getName() + " left the game");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBed(PlayerBedEnterEvent event) {
        if (!plugin.pluginConfig().events().sleep()) return;
        if (event.getBedEnterResult() != PlayerBedEnterEvent.BedEnterResult.OK) return;
        feed.add(event.getPlayer().getName() + " went to sleep");
    }
}
