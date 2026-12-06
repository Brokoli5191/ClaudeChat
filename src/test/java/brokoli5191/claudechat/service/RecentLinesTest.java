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
        r.record(a, true, List.of("Höhe 15"));
        assertTrue(r.repeats(a, List.of("höhe 15!")));
        assertTrue(r.repeats(b, List.of("höhe 15")), "public lines count for everybody");
        r.record(a, false, List.of("privat 1"));
        assertTrue(r.repeats(a, List.of("privat 1")));
        assertFalse(r.repeats(b, List.of("privat 1")), "private lines only for that player");
    }

    @Test
    void emptyNormalisedLinesNeverMatchAndAreNotRecorded() {
        RecentLines r = new RecentLines();
        r.record(a, true, List.of("?!", "..."));
        assertFalse(r.repeats(a, List.of("?!", "")));
    }

    @Test
    void keepsOnlyTheLastEight() {
        RecentLines r = new RecentLines();
        for (int i = 0; i < 9; i++) r.record(a, true, List.of("zeile " + i));
        assertFalse(r.repeats(a, List.of("zeile 0")));
        assertTrue(r.repeats(a, List.of("zeile 1")));
        assertTrue(r.repeats(a, List.of("zeile 8")));
    }

    @Test
    void clearForgetsOnlyThatPlayersPrivateRecord() {
        RecentLines r = new RecentLines();
        r.record(a, false, List.of("nur a"));
        r.record(a, true, List.of("fuer alle"));
        r.clear(a);
        assertFalse(r.repeats(a, List.of("nur a")));
        assertTrue(r.repeats(a, List.of("fuer alle")));
    }
}
