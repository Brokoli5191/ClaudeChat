package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class BukkitChatHostTest {

    @Test
    void simulatedPlayersMayTalkButHaveNoOtherPermissions() {
        BukkitChatHost host = new BukkitChatHost(null);
        UUID id = host.registerSimulated("TestPlayer", null);
        // /claudechat simulate is console only and drives the E2E test: the console may use Claude.
        assertTrue(host.hasPermission(id, "claudechat.use"));
        // Everything else stays as before, so the cooldown still applies to simulated players.
        assertFalse(host.hasPermission(id, "claudechat.bypass.cooldown"));
    }

    private static final class Rec implements net.kyori.adventure.audience.Audience {
        final java.util.List<net.kyori.adventure.text.Component> got = new java.util.ArrayList<>();

        @Override
        public void sendMessage(net.kyori.adventure.text.Component message) {
            got.add(message);
        }
    }

    @Test
    void publicLineGoesToEveryOnlinePlayerAndTheConsoleOnce() {
        // Players are plain audiences here: no permission is consulted, so a player without
        // bukkit.broadcast.user (or any permission) gets the line like normal chat.
        Rec a = new Rec();
        Rec b = new Rec();
        Rec console = new Rec();
        BukkitChatHost host = new BukkitChatHost(null, () -> java.util.List.of(a, b), () -> console);
        net.kyori.adventure.text.Component line = net.kyori.adventure.text.Component.text("hi");
        host.broadcast(line);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(line), a.got);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(line), b.got);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(line), console.got);
    }
}
