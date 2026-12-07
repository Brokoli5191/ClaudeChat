package brokoli5191.claudechat.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.junit.jupiter.api.Test;

class ChatTemplateTest {

    record Seg(String text, TextColor color, boolean bold) {}

    /** Flattens a component tree into text segments with inherited style. */
    private static List<Seg> flatten(Component c) {
        List<Seg> raw = new ArrayList<>();
        walk(c, Style.empty(), raw);
        // merge neighbours with the same style so tests do not depend on tree shape
        List<Seg> out = new ArrayList<>();
        for (Seg s : raw) {
            Seg last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null
                    && java.util.Objects.equals(last.color(), s.color())
                    && last.bold() == s.bold()) {
                out.set(out.size() - 1, new Seg(last.text() + s.text(), s.color(), s.bold()));
            } else {
                out.add(s);
            }
        }
        return out;
    }

    private static void walk(Component c, Style parent, List<Seg> out) {
        Style merged = c.style().merge(parent, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (c instanceof TextComponent t && !t.content().isEmpty()) {
            out.add(
                    new Seg(
                            t.content(),
                            merged.color(),
                            merged.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE));
        }
        for (Component ch : c.children()) walk(ch, merged, out);
    }

    private static Component render(String template, String name, Component message) {
        return ChatTemplate.parse(template).render(Component.text(name), message);
    }

    private static boolean hasEvents(Component c) {
        if (c.clickEvent() != null || c.hoverEvent() != null) return true;
        return c.children().stream().anyMatch(ChatTemplateTest::hasEvents);
    }

    private static String plain(Component c) {
        return flatten(c).stream().map(Seg::text).reduce("", String::concat);
    }

    @Test
    void defaultTemplateLooksLikeLpc() {
        Component c =
                render("&7[&cAI&7] &f{name}&7: &f{message}", "Claude", Component.text("na"));
        List<Seg> segs = flatten(c);
        assertEquals("[AI] Claude: na", plain(c));
        assertEquals(
                List.of(
                        new Seg("[", NamedTextColor.GRAY, false),
                        new Seg("AI", NamedTextColor.RED, false),
                        new Seg("] ", NamedTextColor.GRAY, false),
                        new Seg("Claude", NamedTextColor.WHITE, false),
                        new Seg(": ", NamedTextColor.GRAY, false),
                        new Seg("na", NamedTextColor.WHITE, false)),
                segs);
    }

    @Test
    void hexColor() {
        Component c = render("&#ff8800{name}: {message}", "X", Component.text("y"));
        assertEquals(TextColor.color(0xff8800), flatten(c).get(0).color());
        assertEquals("X: y", plain(c));
    }

    @Test
    void formatCodeAndResetAndColorResetsFormatting() {
        Component c = render("&c&lA&rB&lC&7D{message}", "n", Component.text("m"));
        List<Seg> s = flatten(c);
        assertEquals("ABCDm", plain(c));
        assertEquals(new Seg("A", NamedTextColor.RED, true), s.get(0));
        assertEquals(new Seg("B", null, false), s.get(1));
        assertEquals(new Seg("C", null, true), s.get(2));
        // a color code clears the bold set before it
        assertEquals(new Seg("Dm", NamedTextColor.GRAY, false), s.get(3));
    }

    @Test
    void doubleAmpersandIsLiteral() {
        Component c = render("a && b &&c {message}", "n", Component.text("m"));
        assertEquals("a & b &c m", plain(c));
        assertEquals(null, flatten(c).get(0).color());
    }

    @Test
    void mixedMiniMessage() {
        Component c = render("<red>[<bold>AI</bold>]</red> &f{name}: {message}", "n", Component.text("m"));
        List<Seg> s = flatten(c);
        assertEquals("[AI] n: m", plain(c));
        assertEquals(new Seg("[", NamedTextColor.RED, false), s.get(0));
        assertEquals(new Seg("AI", NamedTextColor.RED, true), s.get(1));
        assertEquals(new Seg("]", NamedTextColor.RED, false), s.get(2));
        assertEquals(new Seg(" ", null, false), s.get(3));
        assertEquals(new Seg("n: m", NamedTextColor.WHITE, false), s.get(4));
    }

    @Test
    void messageWithTagsOrAmpersandCodesStaysText() {
        Component c =
                render(
                        "&7{name}: &f{message}",
                        "<click:run_command:/op x>Evil</click>",
                        Component.text("<click:run_command:/op x>hi</click> &c<red>x"));
        assertFalse(hasEvents(c));
        assertEquals(
                "<click:run_command:/op x>Evil</click>: <click:run_command:/op x>hi</click> &c<red>x",
                plain(c));
        // the message text keeps the template color, no red
        for (Seg seg : flatten(c)) {
            assertTrue(seg.color() == NamedTextColor.GRAY || seg.color() == NamedTextColor.WHITE);
        }
    }

    @Test
    void messageComponentStyleIsKept() {
        Component msg = Component.text("hi", NamedTextColor.RED);
        List<Seg> s = flatten(render("&f{message}", "n", msg));
        assertEquals(new Seg("hi", NamedTextColor.RED, false), s.get(0));
    }

    @Test
    void invalidTemplatesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ChatTemplate.parse("no placeholder"));
        assertThrows(IllegalArgumentException.class, () -> ChatTemplate.parse("<bogus>{message}"));
    }

    @Test
    void invalidTemplateFallsBackToDefaultWithWarning() {
        List<String> warnings = new ArrayList<>();
        ChatTemplate t =
                ChatTemplate.parseOrDefault("<bogus>{message}", "&7{name}: {message}", warnings::add);
        assertEquals(1, warnings.size());
        assertEquals("n: m", plain(t.render(Component.text("n"), Component.text("m"))));
    }

    // ---- the default public format (fix-7) -------------------------------------------------

    private static String bundledPublicFormat() throws Exception {
        var y = new org.bukkit.configuration.file.YamlConfiguration();
        try (var r =
                new java.io.InputStreamReader(
                        ChatTemplateTest.class.getResourceAsStream("/config.yml"),
                        java.nio.charset.StandardCharsets.UTF_8)) {
            y.load(r);
        }
        return y.getString("chat-format.public");
    }

    @Test
    void theDefaultPublicFormatLooksLikeAPlayerWithARank() throws Exception {
        String format = bundledPublicFormat();
        assertEquals("&8&l[&c&l\u1d00\u026a&8&l] &7{name} &8\u00bb &f{message}", format);
        // The same call ChatService makes for chat-format.public.
        ChatTemplate t = ChatTemplate.parseOrDefault(format, format, w -> org.junit.jupiter.api.Assertions.fail(w));
        Component c = t.render(Component.text("Claude"), Component.text("hallo zusammen"));
        assertEquals(
                "[\u1d00\u026a] Claude \u00bb hallo zusammen",
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c));
        List<Seg> segs = flatten(c);
        Seg open = segs.get(0);
        assertEquals("[", open.text());
        assertEquals(NamedTextColor.DARK_GRAY, open.color());
        assertTrue(open.bold(), "the opening bracket is bold");
        Seg tag = segs.get(1);
        assertEquals("\u1d00\u026a", tag.text());
        assertEquals(NamedTextColor.RED, tag.color());
        assertTrue(tag.bold(), "the tag is bold");
        Seg close = segs.get(2);
        assertEquals("] ", close.text());
        assertEquals(NamedTextColor.DARK_GRAY, close.color());
        assertTrue(close.bold(), "the closing bracket is bold");
        Seg name = segs.get(3);
        assertEquals("Claude ", name.text());
        assertEquals(NamedTextColor.GRAY, name.color());
        assertNotBoldTrue(c, "Claude");
        assertFalse(name.bold(), "bold is not inherited from the badge");
        Seg arrow = segs.get(4);
        assertEquals("\u00bb ", arrow.text());
        assertEquals(NamedTextColor.DARK_GRAY, arrow.color());
        assertFalse(arrow.bold(), "the arrow is not bold");
        Seg message = segs.get(segs.size() - 1);
        assertEquals("hallo zusammen", message.text());
        assertEquals(NamedTextColor.WHITE, message.color());
        assertFalse(message.bold());
        assertEquals(6, segs.size(), segs.toString());
    }

    private static void assertNotBoldTrue(Component c, String text) {
        if (c instanceof TextComponent t && t.content().contains(text)) {
            assertTrue(t.decoration(TextDecoration.BOLD) != TextDecoration.State.TRUE, text);
        }
        for (Component ch : c.children()) assertNotBoldTrue(ch, text);
    }
}
