package brokoli5191.claudechat.listener;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers per player when they last whispered with Claude, so /r can be answered by Claude only
 * while that is the latest whisper interaction.
 */
public final class WhisperTracker {

    private final Clock clock;
    private final Map<UUID, Instant> lastClaudeWhisper = new ConcurrentHashMap<>();

    public WhisperTracker(Clock clock) {
        this.clock = clock;
    }

    public void markClaude(UUID player) {
        lastClaudeWhisper.put(player, clock.instant());
    }

    /** The player whispered someone else, /r no longer belongs to Claude. */
    public void clear(UUID player) {
        lastClaudeWhisper.remove(player);
    }

    public boolean replyActive(UUID player, int windowMinutes) {
        Instant at = lastClaudeWhisper.get(player);
        if (at == null) return false;
        return Duration.between(at, clock.instant()).compareTo(Duration.ofMinutes(windowMinutes)) <= 0;
    }
}
