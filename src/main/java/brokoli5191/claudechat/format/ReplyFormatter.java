package brokoli5191.claudechat.format;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import java.util.regex.Pattern;

/**
 * Turns one model line into a Component with a very restricted tag set (spec 2.3). Only the 16
 * named colors and the decorations bold, italic, underlined, strikethrough and reset work.
 * Everything else (click, hover, hex, gradient, ...) ends up as plain text or is removed.
 */
public final class ReplyFormatter {

    private static final MiniMessage RESTRICTED =
            MiniMessage.builder()
                    .tags(
                            TagResolver.resolver(
                                    StandardTags.color(),
                                    StandardTags.decorations(),
                                    StandardTags.reset()))
                    .build();

    private static final Pattern FENCE = Pattern.compile("```[a-zA-Z0-9]*");
    private static final Pattern INLINE_CODE = Pattern.compile("`([^`]*)`");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)\\]\\([^)]*\\)");
    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+");
    private static final Pattern QUOTE = Pattern.compile("^>\\s+");
    private static final Pattern BULLET = Pattern.compile("^[-*+]\\s+");
    private static final Pattern BOLD_STAR = Pattern.compile("\\*\\*(.+?)\\*\\*");
    private static final Pattern BOLD_UNDERSCORE = Pattern.compile("__(.+?)__");
    private static final Pattern STRIKE = Pattern.compile("~~(.+?)~~");
    private static final Pattern ITALIC_STAR = Pattern.compile("\\*(\\S(?:.*?\\S)?)\\*");
    private static final Pattern ITALIC_UNDERSCORE =
            Pattern.compile("(?<![\\p{L}\\p{N}_])_(\\S(?:.*?\\S)?)_(?![\\p{L}\\p{N}_])");

    private static final Pattern HEX_TAG = Pattern.compile("(?i)</?#[0-9a-f]{6}>");
    private static final Pattern HEX_COLOR_TAG =
            Pattern.compile("(?i)</?(?:color|colour|c):#[0-9a-f]{6}>");
    private static final Pattern COLOR_CLOSE = Pattern.compile("(?i)</(?:color|colour|c)>");
    private static final Pattern FANCY_TAG =
            Pattern.compile("(?i)</?(?:gradient|rainbow|transition)(?::[^>]*)?>");

    /** A section sign and the character after it, or a dangling one at the end: legacy codes. */
    private static final Pattern SECTION_CODE = Pattern.compile("\u00a7(?:.|$)", Pattern.DOTALL);

    public Component format(String line) {
        return RESTRICTED.deserialize(sanitize(line));
    }

    /** Markdown scraping and removal of hex, gradient and rainbow tags. */
    static String sanitize(String line) {
        // Legacy codes from the model (including the obfuscation code) must never reach the
        // client. Player input is not parsed here at all.
        String s = scrapeMarkdown(SECTION_CODE.matcher(line).replaceAll(""));
        s = HEX_TAG.matcher(s).replaceAll("");
        if (HEX_COLOR_TAG.matcher(s).find()) {
            s = HEX_COLOR_TAG.matcher(s).replaceAll("");
            s = COLOR_CLOSE.matcher(s).replaceAll("");
        }
        s = FANCY_TAG.matcher(s).replaceAll("");
        return s.strip();
    }

    static String scrapeMarkdown(String line) {
        String s = FENCE.matcher(line).replaceAll("");
        s = INLINE_CODE.matcher(s).replaceAll("$1");
        s = LINK.matcher(s).replaceAll("$1");
        s = HEADING.matcher(s.stripLeading()).replaceAll("");
        s = QUOTE.matcher(s).replaceAll("");
        s = BULLET.matcher(s).replaceAll("");
        s = BOLD_STAR.matcher(s).replaceAll("$1");
        s = BOLD_UNDERSCORE.matcher(s).replaceAll("$1");
        s = STRIKE.matcher(s).replaceAll("$1");
        s = ITALIC_STAR.matcher(s).replaceAll("$1");
        s = ITALIC_UNDERSCORE.matcher(s).replaceAll("$1");
        return s;
    }
}
