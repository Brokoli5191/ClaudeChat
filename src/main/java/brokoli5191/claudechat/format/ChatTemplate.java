package brokoli5191.claudechat.format;

import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * LPC-style chat template (spec 2.2). Legacy {@code &} codes and {@code &#RRGGBB} are translated
 * to MiniMessage, then the full MiniMessage parser runs with {@code {name}} and {@code {message}}
 * inserted as components, never as strings.
 */
public final class ChatTemplate {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final Pattern LEAKED_TAG = Pattern.compile("<[/!?#a-zA-Z][^<>]*>");

    private static final Map<Character, String> LEGACY =
            Map.ofEntries(
                    Map.entry('0', "black"),
                    Map.entry('1', "dark_blue"),
                    Map.entry('2', "dark_green"),
                    Map.entry('3', "dark_aqua"),
                    Map.entry('4', "dark_red"),
                    Map.entry('5', "dark_purple"),
                    Map.entry('6', "gold"),
                    Map.entry('7', "gray"),
                    Map.entry('8', "dark_gray"),
                    Map.entry('9', "blue"),
                    Map.entry('a', "green"),
                    Map.entry('b', "aqua"),
                    Map.entry('c', "red"),
                    Map.entry('d', "light_purple"),
                    Map.entry('e', "yellow"),
                    Map.entry('f', "white"));

    private static final Map<Character, String> FORMATS =
            Map.of(
                    'k', "obfuscated",
                    'l', "bold",
                    'm', "strikethrough",
                    'n', "underlined",
                    'o', "italic",
                    'r', "reset");

    private static final Pattern HEX = Pattern.compile("(?i)#([0-9a-f]{6})");

    private final String miniMessage;

    private ChatTemplate(String miniMessage) {
        this.miniMessage = miniMessage;
    }

    /** Converts and validates a template. Throws if it is unusable. */
    public static ChatTemplate parse(String template) {
        if (template == null || !template.contains("{message}")) {
            throw new IllegalArgumentException("template must contain {message}");
        }
        ChatTemplate t = new ChatTemplate(toMiniMessage(template));
        String plain =
                PlainTextComponentSerializer.plainText()
                        .serialize(t.render(Component.text("x"), Component.text("y")));
        Matcher m = LEAKED_TAG.matcher(plain);
        if (m.find()) {
            throw new IllegalArgumentException("unknown or malformed tag: " + m.group());
        }
        return t;
    }

    /** Parses {@code template}; on failure warns and returns the parsed default. */
    public static ChatTemplate parseOrDefault(
            String template, String defaultTemplate, Consumer<String> warn) {
        try {
            return parse(template);
        } catch (RuntimeException e) {
            warn.accept("Invalid chat format '" + template + "': " + e.getMessage() + ". Using default.");
            return parse(defaultTemplate);
        }
    }

    public Component render(Component name, Component message) {
        return MINI.deserialize(
                miniMessage,
                Placeholder.component("cc_name", name),
                Placeholder.component("cc_message", message));
    }

    /** Legacy codes to MiniMessage; a color code resets formatting first, like in legacy chat. */
    static String toMiniMessage(String template) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        int n = template.length();
        while (i < n) {
            char c = template.charAt(i);
            if (c == '{') {
                if (template.startsWith("{name}", i)) {
                    out.append("<cc_name>");
                    i += 6;
                    continue;
                }
                if (template.startsWith("{message}", i)) {
                    out.append("<cc_message>");
                    i += 9;
                    continue;
                }
            }
            if (c == '&' && i + 1 < n) {
                char next = template.charAt(i + 1);
                if (next == '&') {
                    out.append('&');
                    i += 2;
                    continue;
                }
                if (next == '#') {
                    Matcher m = HEX.matcher(template).region(i + 1, n);
                    if (m.lookingAt()) {
                        out.append("<reset><#").append(m.group(1).toLowerCase()).append('>');
                        i = m.end();
                        continue;
                    }
                }
                char code = Character.toLowerCase(next);
                String color = LEGACY.get(code);
                if (color != null) {
                    out.append("<reset><").append(color).append('>');
                    i += 2;
                    continue;
                }
                String format = FORMATS.get(code);
                if (format != null) {
                    out.append('<').append(format).append('>');
                    i += 2;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }
}
