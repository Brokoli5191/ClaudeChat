package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RecentLinesTest {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Test
    void normalizeLowercasesDropsPunctuationAndCollapsesWhitespace() {
        assertEquals("höhe 15 im nether", RecentLines.normalize("Höhe 15, im Nether!"));
        assertEquals("höhe 15 im nether", RecentLines.normalize("  höhe   15 im\tnether... "));
        assertEquals("", RecentLines.normalize("?!..."));
        assertEquals("", RecentLines.normalize(null));
    }

    @Test
    void matchesPerPlayerAndPublic() {
        RecentLines r = new RecentLines();
        r.record(a, true, List.of("Höhe 15 im Nether"));
        assertTrue(r.repeats(a, List.of("höhe 15 im nether!")));
        assertTrue(r.repeats(b, List.of("höhe 15 im nether")), "public lines count for everybody");
        r.record(a, false, List.of("das ist privat 1"));
        assertTrue(r.repeats(a, List.of("das ist privat 1")));
        assertFalse(r.repeats(b, List.of("das ist privat 1")), "private lines only for that player");
    }

    @Test
    void emptyNormalisedLinesNeverMatchAndAreNotRecorded() {
        RecentLines r = new RecentLines();
        r.record(a, true, List.of("?!", "..."));
        assertFalse(r.repeats(a, List.of("?!", "")));
    }

    @Test
    void linesWithAtMostTwoWordsNeverMatch() {
        RecentLines r = new RecentLines();
        r.record(a, true, List.of("jo", "jo passt", "Hm, ok!"));
        assertFalse(r.repeats(a, List.of("jo")));
        assertFalse(r.repeats(a, List.of("Jo, passt!")));
        assertFalse(r.repeats(a, List.of("hm ok")));
        r.record(a, true, List.of("jo das passt"));
        assertTrue(r.repeats(a, List.of("Jo, das passt!")), "three words count");
        assertTrue(r.repeats(a, List.of("na", "jo das passt")), "one long line is enough");
    }

    @Test
    void wordsAreCountedAfterNormalising() {
        assertEquals(0, RecentLines.wordCount(RecentLines.normalize("?!")));
        assertEquals(2, RecentLines.wordCount(RecentLines.normalize("ja ... klar !!")));
        assertEquals(3, RecentLines.wordCount(RecentLines.normalize("ja, klar - sicher")));
    }

    @Test
    void keepsOnlyTheLastEight() {
        RecentLines r = new RecentLines();
        for (int i = 0; i < 9; i++) r.record(a, true, List.of("das ist zeile " + i));
        assertFalse(r.repeats(a, List.of("das ist zeile 0")));
        assertTrue(r.repeats(a, List.of("das ist zeile 1")));
        assertTrue(r.repeats(a, List.of("das ist zeile 8")));
    }

    @Test
    void clearForgetsOnlyThatPlayersPrivateRecord() {
        RecentLines r = new RecentLines();
        r.record(a, false, List.of("das nur a"));
        r.record(a, true, List.of("das fuer alle"));
        r.clear(a);
        assertFalse(r.repeats(a, List.of("das nur a")));
        assertTrue(r.repeats(a, List.of("das fuer alle")));
    }
}
