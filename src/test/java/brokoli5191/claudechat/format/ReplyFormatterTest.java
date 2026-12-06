package brokoli5191.claudechat.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class ReplyFormatterTest {

    private final ReplyFormatter f = new ReplyFormatter();

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    private static boolean hasEvents(Component c) {
        if (c.clickEvent() != null || c.hoverEvent() != null || c.insertion() != null) return true;
        return c.children().stream().anyMatch(ReplyFormatterTest::hasEvents);
    }

    @Test
    void plainTextPassesThrough() {
        assertEquals("na", plain(f.format("na")));
    }

    @Test
    void markdownIsScraped() {
        assertEquals("fett kursiv code", plain(f.format("**fett** *kursiv* `code`")));
        assertEquals("titel", plain(f.format("## titel")));
        assertEquals("punkt", plain(f.format("- punkt")));
        assertEquals("text", plain(f.format("[text](https://example.com)")));
        assertEquals("_Sanax fragen", plain(f.format("_Sanax fragen")));
    }

    @Test
    void clickAndHoverNeverFunction() {
        Component c = f.format("<click:run_command:/op x>hi</click> <hover:show_text:'x'>da</hover>");
        assertFalse(hasEvents(c));
        assertFalse(plain(c).isBlank());
    }

    @Test
    void insertionFontKeybindSelectorAreNotFunctional() {
        Component c =
                f.format("<insert:foo>a</insert><font:uniform>b<key:key.jump><selector:@a><newline>c");
        assertFalse(hasEvents(c));
        assertFalse(plain(c).contains("\n"));
    }

    /** Style of the first text node that contains the given text, inherited from parents. */
    private static net.kyori.adventure.text.format.Style styleOf(Component c, String text) {
        return find(c, net.kyori.adventure.text.format.Style.empty(), text);
    }

    private static net.kyori.adventure.text.format.Style find(
            Component c, net.kyori.adventure.text.format.Style parent, String text) {
        var merged =
                c.style().merge(parent, net.kyori.adventure.text.format.Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (c instanceof net.kyori.adventure.text.TextComponent t && t.content().contains(text)) {
            return merged;
        }
        for (Component ch : c.children()) {
            var r = find(ch, merged, text);
            if (r != null) return r;
        }
        return null;
    }

    @Test
    void namedColorsAndDecorationsWork() {
        Component c = f.format("<red>rot <bold>fett</bold></red> <italic>schief</italic>");
        assertEquals("rot fett schief", plain(c));
        assertEquals(NamedTextColor.RED, styleOf(c, "rot").color());
        assertEquals(NamedTextColor.RED, styleOf(c, "fett").color());
        assertEquals(TextDecoration.State.TRUE, styleOf(c, "fett").decoration(TextDecoration.BOLD));
        assertEquals(TextDecoration.State.TRUE, styleOf(c, "schief").decoration(TextDecoration.ITALIC));
        assertNull(styleOf(c, "schief").color());
    }

    @Test
    void hexGradientRainbowAreRemoved() {
        for (String in :
                new String[] {
                    "<#ff0000>x</#ff0000>",
                    "<color:#ff0000>x</color>",
                    "<gradient:red:blue>x</gradient>",
                    "<rainbow>x</rainbow>"
                }) {
            Component c = f.format(in);
            assertEquals("x", plain(c), in);
            assertNull(styleOf(c, "x").color(), in);
        }
    }

    @Test
    void sectionSignCodesFromTheModelAreStripped() {
        assertEquals("geheim rot", plain(f.format("\u00a7kgeheim \u00a74rot")));
        assertEquals("ende", plain(f.format("ende\u00a7")));
        assertEquals("ab", plain(f.format("a\u00a7lb")));
        // MiniMessage tags from the model still work next to it.
        assertEquals("rot", plain(f.format("<red>\u00a7krot</red>")));
    }
}
