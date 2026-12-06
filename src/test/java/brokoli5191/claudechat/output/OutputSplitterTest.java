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

    private static String strip(String line) {
        return OutputSplitter.stripPrefixes(line);
    }

    @Test
    void speakerPrefixesAreStripped() {
        assertEquals(List.of("hi"), splitter.split("claude: hi"));
        assertEquals(List.of("hi"), splitter.split("Claude: hi"));
        assertEquals(List.of("hi"), splitter.split("CLAUDE:hi"));
        assertEquals(List.of("hi"), splitter.split("[AI] Claude: claude: hi"));
        assertEquals(List.of("hi"), splitter.split("<claude> hi"));
        assertEquals(List.of("hi"), splitter.split("du: hi"));
        assertEquals(List.of("hi"), splitter.split("Antwort: hi"));
        assertEquals(List.of("hi"), splitter.split("→ hi"));
        assertEquals(List.of("hi"), splitter.split("- hi"));
        assertEquals(List.of("hi"), splitter.split("→ \"hi\""));
    }

    @Test
    void prefixesAreStrippedAtTheStartOfEveryLineAndRepeatedly() {
        assertEquals(List.of("a", "b"), splitter.split("claude: a\n- → \"b\""));
        assertEquals("hi", strip("  claude:  [ai] claude: du: antwort: → - \"hi\"  "));
    }

    @Test
    void linesThatAreEmptyAfterStrippingAreDropped() {
        assertEquals(List.of("b"), splitter.split("claude:\n→\n\"\"\nb"));
        assertTrue(splitter.split("claude: ").isEmpty());
    }

    @Test
    void dashIsOnlyAListMarkerBeforeWhitespace() {
        assertEquals("-200 64 -300", strip("-200 64 -300"));
        assertEquals(List.of("-200 64 -300"), splitter.split("-200 64 -300"));
        assertEquals("-x", strip("-x"));
        assertEquals("200 64", strip("- 200 64"));
    }

    @Test
    void enclosingQuotesInAllPairsAreStrippedOnlyAroundTheWholeLine() {
        assertEquals("hi", strip("\"hi\""));
        assertEquals("hi", strip("\u201Ehi\u201C"));
        assertEquals("hi", strip("\u201Chi\u201D"));
        assertEquals("hi", strip("\u00BBhi\u00AB"));
        assertEquals("hi", strip("'hi'"));
        assertEquals("'hi' und 'du'", strip("'hi' und 'du'"));
        assertEquals("sie sagt \"hi\"", strip("sie sagt \"hi\""));
        assertEquals("\"hi", strip("\"hi"));
    }

    @Test
    void prefixesInTheMiddleOfALineStay() {
        assertEquals("ich bin claude: ja", strip("ich bin claude: ja"));
        assertEquals("duzen: ok", strip("duzen: ok"));
    }

    @Test
    void poolLinesKeepAllPartsAndAreNotStripped() {
        OutputSplitter two = new OutputSplitter(2, 100);
        assertEquals(
                List.of("bin afk", "eig nd", "aber für dich schon"),
                two.splitPool("bin afk\neig nd\naber für dich schon"));
        assertEquals(List.of("claude: kp"), two.splitPool("claude: kp"));
        // The same text as model output is cut to two lines.
        assertEquals(List.of("bin afk", "eig nd"), two.split("bin afk\neig nd\naber für dich schon"));
        assertTrue(two.splitPool(null).isEmpty());
    }

    @Test
    void nullAndBlankGiveNothing() {
        assertTrue(splitter.split(null).isEmpty());
        assertTrue(splitter.split(" \n ").isEmpty());
    }

    @Test
    void splitsAtAMidLinePrefix() {
        assertEquals(
                List.of("ich schau kurz nach welche version aktuell die neueste ist.", "java 26.3 ist die neueste"),
                new OutputSplitter(2, 100)
                        .split("ich schau kurz nach welche version aktuell die neueste ist.claude: java 26.3 ist die neueste"));
        assertEquals(List.of("a", "b"), new OutputSplitter(2, 100).split("a CLAUDE: b"));
    }

    @Test
    void midLineSplitHappensBeforeMaxLines() {
        assertEquals(List.of("a", "b"), new OutputSplitter(2, 100).split("a claude: b claude: c").subList(0, 2));
        assertEquals(2, new OutputSplitter(2, 100).split("a claude: b claude: c").size());
    }

    @Test
    void midLinePrefixNeedsABoundaryBefore() {
        assertEquals(List.of("aiclaude: hi"), new OutputSplitter(2, 100).split("aiclaude: hi"));
        assertEquals(List.of("x1claude: hi"), new OutputSplitter(2, 100).split("x1claude: hi"));
        assertEquals(List.of("a_claude: hi"), new OutputSplitter(2, 100).split("a_claude: hi"));
    }

    @Test
    void emptyPiecesOfAMidLineSplitAreDropped() {
        assertEquals(List.of("a"), new OutputSplitter(3, 100).split("a claude:"));
        assertEquals(List.of("a", "b"), new OutputSplitter(3, 100).split("a claude: claude: b"));
        assertEquals(List.of("hi"), new OutputSplitter(3, 100).split("[AI] claude: hi"));
    }

    // ---- " / " is a line break (fix-6, spec 2.1) ----

    @Test
    void spacedSlashSplitsLikeANewline() {
        OutputSplitter two = new OutputSplitter(2, 100);
        assertEquals(
                List.of(
                        "du meinst wohl das gelbe und ich hab das falsch gesagt",
                        "dann geht das mit dem block direkt unter"),
                two.split(
                        "du meinst wohl das gelbe und ich hab das falsch gesagt / dann geht das mit dem block direkt unter"));
    }

    @Test
    void threePartsAreCutToMaxLines() {
        assertEquals(List.of("a", "b"), new OutputSplitter(2, 100).split("a / b / c"));
        assertEquals(List.of("a", "b", "c"), new OutputSplitter(3, 100).split("a / b / c"));
    }

    @Test
    void slashesWithoutWhitespaceOnBothSidesStay() {
        OutputSplitter two = new OutputSplitter(2, 100);
        assertEquals(List.of("1/2"), two.split("1/2"));
        assertEquals(List.of("und/oder"), two.split("und/oder"));
        assertEquals(List.of("a /b"), two.split("a /b"));
        assertEquals(List.of("a/ b"), two.split("a/ b"));
    }

    @Test
    void slashBreakAcceptsSeveralBlanksAndDropsEmptyParts() {
        OutputSplitter two = new OutputSplitter(2, 100);
        assertEquals(List.of("a", "b"), two.split("a \t /   b"));
        assertEquals(List.of("a"), two.split("a / "));
        assertEquals(List.of("a", "b"), two.split(" / a / b"));
    }

    @Test
    void partsOfASlashBreakGetPrefixStripping() {
        assertEquals(List.of("a", "b"), new OutputSplitter(2, 100).split("a / claude: b"));
        assertEquals(List.of("a", "b"), new OutputSplitter(2, 100).split("claude: a / \"b\""));
    }

    @Test
    void poolLinesKeepTheirSlashes() {
        assertEquals(List.of("bin afk / eig nd"), splitter.splitPool("bin afk / eig nd"));
    }
}
