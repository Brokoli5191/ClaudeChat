package brokoli5191.claudechat.output;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns one model reply into at most {@code maxLines} short chat lines (spec 2.1). */
public final class OutputSplitter {

    private static final Pattern COMMA_SPACE = Pattern.compile(",\\s+");
    private static final Pattern COMMA_NOT_DECIMAL = Pattern.compile("(?<![0-9]),|,(?![0-9])");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");

    private final int maxLines;
    private final int maxLineChars;

    public OutputSplitter(int maxLines, int maxLineChars) {
        this.maxLines = Math.max(1, maxLines);
        this.maxLineChars = Math.max(1, maxLineChars);
    }

    public List<String> split(String raw) {
        List<String> lines = new ArrayList<>();
        if (raw == null) return lines;
        for (String l : raw.split("\\R")) {
            String t = l.strip();
            if (!t.isEmpty()) lines.add(t);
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
