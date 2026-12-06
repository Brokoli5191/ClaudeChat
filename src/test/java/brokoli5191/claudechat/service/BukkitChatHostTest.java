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
}
