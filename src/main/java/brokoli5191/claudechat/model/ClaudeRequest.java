package brokoli5191.claudechat.model;

import java.util.UUID;

/** One addressed message to Claude, from either the public chat or a whisper. */
public record ClaudeRequest(UUID playerId, String playerName, String text, Channel channel) {}
