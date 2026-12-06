package brokoli5191.claudechat.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * {@link ChatHost} on top of Bukkit. Also knows simulated players (see {@code /claudechat
 * simulate}): they count as online, and what is sent to them goes to the console that created them.
 */
public final class BukkitChatHost implements ChatHost {

    private record Simulated(String name, CommandSender console) {}

    private final Plugin plugin;
    private final Map<UUID, Simulated> simulated = new ConcurrentHashMap<>();

    public BukkitChatHost(Plugin plugin) {
        this.plugin = plugin;
    }

    /** The fixed id of a simulated player with this name. */
    public static UUID simulatedId(String name) {
        return UUID.nameUUIDFromBytes(("simulated:" + name.toLowerCase(java.util.Locale.ROOT)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Registers (or re-registers) a simulated player and returns its id. */
    public UUID registerSimulated(String name, CommandSender console) {
        UUID id = simulatedId(name);
        simulated.put(id, new Simulated(name, console));
        return id;
    }

    @Override
    public boolean isPrimaryThread() {
        return Bukkit.isPrimaryThread();
    }

    @Override
    public void runMain(Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public void runLater(Runnable task, long ticks) {
        Bukkit.getScheduler().runTaskLater(plugin, task, ticks);
    }

    @Override
    public boolean isOnline(UUID id) {
        return simulated.containsKey(id) || Bukkit.getPlayer(id) != null;
    }

    @Override
    public boolean hasPermission(UUID id, String permission) {
        // Simulated players come from the console only (/claudechat simulate, used by the E2E
        // test). The console may talk to Claude, but gets no other permission, so cooldowns and
        // everything else behave as before.
        if (simulated.containsKey(id)) return "claudechat.use".equals(permission);
        Player p = Bukkit.getPlayer(id);
        return p != null && p.hasPermission(permission);
    }

    @Override
    public List<String> onlineNames() {
        List<String> names = new java.util.ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
        for (Simulated s : simulated.values()) names.add(s.name());
        return names;
    }

    @Override
    public void send(UUID id, Component message) {
        Simulated sim = simulated.get(id);
        if (sim != null) {
            sim.console().sendMessage(message);
            return;
        }
        Player p = Bukkit.getPlayer(id);
        if (p != null) p.sendMessage(message);
    }

    @Override
    public void broadcast(Component message) {
        Bukkit.broadcast(message);
    }

    @Override
    public void sendToAdmins(Component message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission("claudechat.admin")) p.sendMessage(message);
        }
    }
}
