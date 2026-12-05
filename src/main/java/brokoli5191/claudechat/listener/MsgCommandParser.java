package brokoli5191.claudechat.listener;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Recognizes /msg-style and /r-style commands in a raw command line. */
public final class MsgCommandParser {

    public enum Kind {
        /** {@code /msg <target> <text>} */
        MSG,
        /** {@code /r <text>} */
        REPLY
    }

    /** {@code target} is empty for REPLY or when a MSG has no target. */
    public record Parsed(Kind kind, String target, String message) {
        public boolean targetsClaude() {
            return kind == Kind.MSG && target.equalsIgnoreCase("claude");
        }
    }

    private static final String VANILLA_PREFIX = "minecraft:";

    private MsgCommandParser() {}

    /**
     * @param raw command line as in PlayerCommandPreprocessEvent, with or without leading slash
     * @param msgAliases lower-case labels such as msg, tell, w
     * @param replyAliases lower-case labels such as r, reply
     */
    public static Optional<Parsed> parse(
            String raw, Set<String> msgAliases, Set<String> replyAliases) {
        if (raw == null) return Optional.empty();
        String s = raw.strip();
        if (s.startsWith("/")) s = s.substring(1);
        if (s.isEmpty()) return Optional.empty();

        String[] head = s.split("\\s+", 2);
        String label = head[0].toLowerCase(Locale.ROOT);
        if (label.startsWith(VANILLA_PREFIX)) label = label.substring(VANILLA_PREFIX.length());
        String rest = head.length > 1 ? head[1].strip() : "";

        if (msgAliases.contains(label)) {
            String[] parts = rest.split("\\s+", 2);
            String target = parts[0];
            String message = parts.length > 1 ? parts[1].strip() : "";
            return Optional.of(new Parsed(Kind.MSG, target, message));
        }
        if (replyAliases.contains(label)) {
            return Optional.of(new Parsed(Kind.REPLY, "", rest));
        }
        return Optional.empty();
    }
}
