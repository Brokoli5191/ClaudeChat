package brokoli5191.claudechat.output;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one model reply into at most {@code maxLines} short chat lines (spec 2.1). Speaker prefixes
 * the model may add are stripped first. Lines from the local pools go through {@link #splitPool}
 * instead: they are not model output and keep all their parts.
 */
public final class OutputSplitter {

    private static final Pattern COMMA_SPACE = Pattern.compile(",\\s+");
    private static final Pattern COMMA_NOT_DECIMAL = Pattern.compile("(?<![0-9]),|,(?![0-9])");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");

    /** A slash with horizontal whitespace on both sides acts like a line break (spec 2.1). */
    private static final Pattern SLASH_BREAK = Pattern.compile("\\h+/\\h+");

    private static final Pattern MID_PREFIX =
            Pattern.compile("(?<![\\p{L}\\p{N}_])claude:", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Case-insensitive text prefixes, stripped at the start of every model line (spec 2.1). */
    private static final String[] PREFIXES = {"claude:", "<claude>", "[ai] claude:", "du:", "antwort:"};

    /** Pairs of quotes that may enclose a whole line: opening, closing. */
    private static final char[][] QUOTES = {
        {'"', '"'}, {'\u201E', '\u201C'}, {'\u201C', '\u201D'}, {'\u00BB', '\u00AB'}, {'\'', '\''}
    };

    private final int maxLines;
    private final int maxLineChars;

    public OutputSplitter(int maxLines, int maxLineChars) {
        this.maxLines = Math.max(1, maxLines);
        this.maxLineChars = Math.max(1, maxLineChars);
    }

    public List<String> split(String raw) {
        List<String> lines = new ArrayList<>();
        if (raw == null) return lines;
        for (String rawLine : raw.split("\\R")) {
            for (String l : SLASH_BREAK.split(rawLine)) {
                for (String piece : splitAtMidLinePrefix(stripPrefixes(l))) {
                    String t = stripPrefixes(piece);
                    if (!t.isEmpty()) lines.add(t);
                }
            }
        }

        // Each ", " split adds one line; the budget is what is left below maxLines.
        int extra = Math.max(0, maxLines - lines.size());
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            String rest = line;
            List<String> parts = new ArrayList<>();
            while (extra > 0) {
                Matcher m = COMMA_SPACE.matcher(rest);
                if (!m.find()) break;
                String head = rest.substring(0, m.start());
                String tail = rest.substring(m.end());
                if (head.isBlank()) {
                    rest = tail;
                    continue;
                }
                if (tail.isBlank()) {
                    rest = head;
                    break;
                }
                parts.add(head);
                rest = tail;
                extra--;
            }
            parts.add(rest);
            for (String p : parts) {
                String cleaned = removeCommas(p);
                if (!cleaned.isEmpty()) out.add(cleaned);
            }
        }

        List<String> capped = new ArrayList<>();
        for (int i = 0; i < Math.min(maxLines, out.size()); i++) {
            String t = truncate(out.get(i));
            if (!t.isEmpty()) capped.add(t);
        }
        return capped;
    }

    /**
     * Splits at every "claude:" inside a line and removes it. Needed when text blocks were glued
     * together ("...neueste ist.claude: java 26.3") and harmless otherwise. Case-insensitive, and
     * not when a letter, digit or underscore comes right before it ("aiclaude:" is a word).
     */
    private static List<String> splitAtMidLinePrefix(String line) {
        List<String> pieces = new ArrayList<>();
        Matcher m = MID_PREFIX.matcher(line);
        int from = 0;
        while (m.find()) {
            pieces.add(line.substring(from, m.start()));
            from = m.end();
        }
        pieces.add(line.substring(from));
        return pieces;
    }

    /**
     * A line of a local pool (refusals, redirects, typing lines, fallbacks): split at newlines
     * (the pool's {@code |}), commas removed, each line shortened. No prefix stripping and no
     * {@code max-lines} limit, because cutting "bin afk | eig nd | aber für dich schon" inverts it.
     */
    public List<String> splitPool(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String l : raw.split("\\R")) {
            String t = truncate(removeCommas(l.strip()));
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    /**
     * Strips speaker prefixes at the start of a line until none is left: "claude:", "&lt;claude&gt;",
     * "[ai] claude:", "du:", "antwort:", an arrow, a list dash (only when followed by whitespace,
     * so "-200 64 -300" stays) and quotes that enclose the whole line. Whitespace is trimmed after
     * each step.
     */
    static String stripPrefixes(String line) {
        String s = line.strip();
        boolean changed = true;
        while (changed && !s.isEmpty()) {
            changed = false;
            for (String p : PREFIXES) {
                if (s.regionMatches(true, 0, p, 0, p.length())) {
                    s = s.substring(p.length()).strip();
                    changed = true;
                    break;
                }
            }
            if (changed || s.isEmpty()) continue;
            char c = s.charAt(0);
            if (c == '\u2192') {
                s = s.substring(1).strip();
                changed = true;
            } else if (c == '-' && (s.length() == 1 || Character.isWhitespace(s.charAt(1)))) {
                s = s.substring(1).strip();
                changed = true;
            } else if (s.length() >= 2) {
                for (char[] q : QUOTES) {
                    char last = s.charAt(s.length() - 1);
                    if (c != q[0] || last != q[1]) continue;
                    String inner = s.substring(1, s.length() - 1);
                    if (inner.indexOf(q[1]) >= 0) continue; // two quotations, not one enclosing pair
                    s = inner.strip();
                    changed = true;
                    break;
                }
            }
        }
        return s;
    }

    /** Removes every comma except between two digits. */
    static String removeCommas(String s) {
        String r = COMMA_NOT_DECIMAL.matcher(s).replaceAll("");
        return MULTI_SPACE.matcher(r).replaceAll(" ").strip();
    }

    String truncate(String s) {
        if (s.length() <= maxLineChars) return s;
        int cut = maxLineChars;
        if (Character.isWhitespace(s.charAt(cut))) {
            return s.substring(0, cut).stripTrailing();
        }
        int space = s.lastIndexOf(' ', cut);
        if (space > 0) {
            cut = space;
        } else if (Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        return s.substring(0, cut).stripTrailing();
    }
}
