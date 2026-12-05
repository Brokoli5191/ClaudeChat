package brokoli5191.claudechat.mood;

import java.util.regex.Pattern;

/** Handles control tags of the form {@code <<...>>} in model replies (spec 3.2). */
public final class ControlTags {

    private static final Pattern TAG = Pattern.compile("<<[^<>\\n]*>>");

    /** The reply without control tags, and whether it began with the line {@code <<yield>>}. */
    public record Parsed(String text, boolean yield) {}

    private ControlTags() {}

    public static Parsed parse(String raw) {
        if (raw == null) return new Parsed("", false);
        String firstLine = raw.stripLeading().lines().findFirst().orElse("").strip();
        boolean yield = firstLine.equalsIgnoreCase("<<yield>>");
        String stripped = TAG.matcher(raw).replaceAll("");
        return new Parsed(stripped.strip(), yield);
    }
}
