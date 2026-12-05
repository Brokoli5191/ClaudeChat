package brokoli5191.claudechat.service;

import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.mood.Mode;
import java.util.List;

/** Builds the system prompt and the current user turn (spec 5). */
public final class PromptBuilder {

    /** Warn threshold for persona plus knowledge, in characters of UTF-8 bytes (spec 5.1). */
    public static final int SIZE_WARNING_BYTES = 20 * 1024;

    /** Upper bound for the estimated prompt size, in tokens (spec 11). */
    public static final int MAX_PROMPT_TOKENS = 50_000;

    private PromptBuilder() {}

    /** Rough token estimate: characters of the whole prompt divided by 3 (spec 11). */
    public static int estimateTokens(String system, List<ChatTurn> history, String userTurn) {
        long chars = system.length() + userTurn.length();
        for (ChatTurn t : history) {
            chars += (t.user() == null ? 0 : t.user().length());
            chars += (t.assistant() == null ? 0 : t.assistant().length());
        }
        return (int) Math.min(Integer.MAX_VALUE, chars / 3);
    }

    /**
     * The history as it may be sent: the oldest pairs are dropped until the estimated prompt is
     * below {@link #MAX_PROMPT_TOKENS} or no history is left (spec 11).
     */
    public static List<ChatTurn> fitHistory(String system, List<ChatTurn> history, String userTurn) {
        int from = 0;
        while (from < history.size()
                && estimateTokens(system, history.subList(from, history.size()), userTurn)
                        > MAX_PROMPT_TOKENS) {
            from++;
        }
        return from == 0 ? history : List.copyOf(history.subList(from, history.size()));
    }

    /** Core prompt (with {server_version} filled in), then persona and server notes. */
    public static String buildSystem(
            String corePrompt, String serverVersion, String persona, String knowledge) {
        String core = corePrompt.replace("{server_version}", serverVersion).strip();
        return core + "\n\n# Persona\n" + persona.strip() + "\n\n# Server notes\n" + knowledge.strip();
    }

    /** What the player sent, plus the context blocks. Empty blocks are left out. */
    public record Turn(
            Mode mode,
            int attempt,
            List<String> events,
            List<String> chat,
            String originalQuestion,
            String playerName,
            Channel channel,
            String text) {}

    public static String buildUserTurn(Turn t) {
        StringBuilder sb = new StringBuilder();
        sb.append("[mode: ").append(t.mode().name());
        if (t.mode() == Mode.PLEAD) sb.append(", attempt ").append(t.attempt());
        sb.append("]\n");
        if (t.events() != null && !t.events().isEmpty()) {
            sb.append("[recent events]\n");
            t.events().forEach(l -> sb.append(l).append('\n'));
        }
        if (t.chat() != null && !t.chat().isEmpty() && t.channel() == Channel.PUBLIC) {
            sb.append("[recent chat]\n");
            t.chat().forEach(l -> sb.append(l).append('\n'));
        }
        boolean sulk = t.mode() == Mode.PLEAD || t.mode() == Mode.FORCED_YIELD;
        if (sulk && t.originalQuestion() != null && !t.originalQuestion().isBlank()) {
            sb.append("[original question] ").append(t.originalQuestion()).append('\n');
        }
        sb.append(t.channel() == Channel.PRIVATE ? "[private message from " : "[message from ")
                .append(t.playerName())
                .append("]\n")
                .append(t.text());
        return sb.toString();
    }
}
