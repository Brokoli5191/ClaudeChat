package brokoli5191.claudechat.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OutputSplitterTest {

    private final OutputSplitter splitter = new OutputSplitter(3, 100);

    @Test
    void splitsOnNewlinesAndDropsEmpty() {
        assertEquals(List.of("a", "b"), splitter.split("  a \n\n b\n"));
    }

    @Test
    void commaSplitsWhileBudgetAllows() {
        assertEquals(List.of("auf hoehe 15", "bitte sehr"), splitter.split("auf hoehe 15, bitte sehr"));
        assertEquals(List.of("a", "b", "c d"), splitter.split("a, b, c, d"));
    }

    @Test
    void commaBudgetCountsExistingLines() {
        assertEquals(List.of("a", "b", "c d"), splitter.split("a, b\nc, d"));
        // Already at max-lines: no splitting, commas are removed.
        assertEquals(List.of("a b", "c", "d"), splitter.split("a, b\nc\nd"));
    }

    @Test
    void commasRemovedExceptDecimals() {
        assertEquals(List.of("1,5 kg und mehr"), new OutputSplitter(1, 100).split("1,5 kg, und mehr,"));
        assertEquals("3,14", OutputSplitter.removeCommas("3,14"));
        assertEquals("ab", OutputSplitter.removeCommas("a,b"));
    }

    @Test
    void capsLineCount() {
        assertEquals(List.of("1", "2", "3"), splitter.split("1\n2\n3\n4\n5"));
    }

    @Test
    void truncatesAtWordBoundary() {
        OutputSplitter s = new OutputSplitter(3, 10);
        assertEquals(List.of("hallo"), s.split("hallo welten wie geht"));
        assertEquals(List.of("hallo welt"), s.split("hallo welt wie geht"));
        assertEquals(List.of("hallo welt"), s.split("hallo welt wie"));
        assertEquals(List.of("abcdefghij"), s.split("abcdefghijklmnop"));
    }

    @Test
    void longLineStaysWithinLimit() {
        String line = "wort ".repeat(60);
        for (String l : splitter.split(line)) assertTrue(l.length() <= 100);
    }

    @Test
    void nullAndBlankGiveNothing() {
        assertTrue(splitter.split(null).isEmpty());
        assertTrue(splitter.split(" \n ").isEmpty());
    }
}
