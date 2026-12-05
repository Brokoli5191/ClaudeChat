package brokoli5191.claudechat.listener;

import java.util.regex.Pattern;

/** Detects the whole word "claude" anywhere in a chat message. */
public final class ChatTrigger {

    private static final Pattern WORD =
            Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])claude(?![\\p{L}\\p{N}_])");

    private ChatTrigger() {}

    public static boolean matches(String message) {
        return message != null && WORD.matcher(message).find();
    }
}
