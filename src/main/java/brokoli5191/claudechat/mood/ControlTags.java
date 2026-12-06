package brokoli5191.claudechat.mood;

import java.util.regex.Pattern;

/** Handles control tags of the form {@code <<...>>} in model replies (spec 3.2). */
public final class ControlTags {

    private static final Pattern TAG = Pattern.compile("<<[^<>\\n]*>>");
    private static final Pattern SKIP = Pattern.compile("(?i)<<\\s*skip\\s*>>");

    /** The reply without control tags, and whether it contained {@code <<skip>>} anywhere. */
    public record Parsed(String text, boolean skip) {}

    private ControlTags() {}

    public static Parsed parse(String raw) {
        if (raw == null) return new Parsed("", false);
        boolean skip = SKIP.matcher(raw).find();
        String stripped = TAG.matcher(raw).replaceAll("");
        return new Parsed(stripped.strip(), skip);
    }
}
