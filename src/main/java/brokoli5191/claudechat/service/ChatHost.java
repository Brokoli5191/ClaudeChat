package brokoli5191.claudechat.service;

import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;

/**
 * The part of the server that {@link ChatService} talks to: threads, players and message
 * delivery. Kept small so that tests can replace it with a fake. All methods except
 * {@link #isPrimaryThread} and {@link #runMain} must be called on the main thread.
 */
public interface ChatHost {

    boolean isPrimaryThread();

    /** Runs a task on the main thread at the next tick. May throw when the plugin is disabled. */
    void runMain(Runnable task);

    /** Runs a task on the main thread after the given number of ticks. */
    void runLater(Runnable task, long ticks);

    boolean isOnline(UUID player);

    boolean hasPermission(UUID player, String permission);

    /**
     * Whether the player is a member of the permission group (LuckPerms: the node
     * {@code group.<name>}, spec 9). No dependency on LuckPerms. Simulated players are in no group.
     */
    default boolean isInGroup(UUID player, String group) {
        return hasPermission(player, "group." + group);
    }

    /** Names of everyone who is online. */
    List<String> onlineNames();

    /** Sends a message to one player. Does nothing when the player is not online. */
    void send(UUID player, Component message);

    /** Sends a message to everybody (public chat). */
    void broadcast(Component message);

    /** Sends a message to every online player with {@code claudechat.admin}. */
    void sendToAdmins(Component message);
}
