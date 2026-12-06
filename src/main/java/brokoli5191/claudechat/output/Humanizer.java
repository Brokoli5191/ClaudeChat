package brokoli5191.claudechat.output;

import brokoli5191.claudechat.config.PluginConfig;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Per-line post-processing that makes the text look typed by a person (spec 4). */
public final class Humanizer {

    /** Typos only in lines of at least this many words (spec 4). */
    static final int MIN_TYPO_WORDS = 4;

    /** A line that ends in lol, xd or haha (any case) after other text, with optional punctuation. */
    private static final Pattern TRAILING_LOL =
            Pattern.compile(
                    "^(.*\\S)\\s+(?:lol|xd|haha)[\\p{P}\\p{S}]*$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern TOKEN = Pattern.compile("\\S+");
    private static final Map<Character, String> NEIGHBORS = buildNeighbors();

    private final PluginConfig.Humanize cfg;
    private final Random random;
    private final Supplier<? extends Collection<String>> onlineNames;

    public Humanizer(
            PluginConfig.Humanize cfg,
            Random random,
            Supplier<? extends Collection<String>> onlineNames) {
        this.cfg = cfg;
        this.random = random;
        this.onlineNames = onlineNames;
    }

    /** A line of model output: all steps. */
    public String humanize(String line) {
        return humanize(line, true);
    }

    /**
     * A line from a local pool (refusals, redirects, typing lines): supplied content, so the
     * trailing "lol" stays. Everything else as for {@link #humanize(String)}.
     */
    public String humanizePool(String line) {
        return humanize(line, false);
    }

    private String humanize(String line, boolean modelOutput) {
        if (!cfg.enabled() || line == null || line.isEmpty()) return line;
        String s = line;
        // Only rolled for a line that has the token, so other lines draw no random number.
        Matcher lol = TRAILING_LOL.matcher(s);
        if (modelOutput && lol.matches() && random.nextDouble() < cfg.stripTrailingLolChance()) {
            s = lol.group(1);
        }
        s = RomanLevels.convert(s);
        if (random.nextDouble() < cfg.lowercaseChance() && !isShout(s)) {
            s = s.toLowerCase(Locale.ROOT);
        }
        if (s.endsWith(".")
                && !s.endsWith("..")
                && random.nextDouble() < cfg.stripFinalPeriodChance()) {
            s = s.substring(0, s.length() - 1).stripTrailing();
        }
        if (wordCount(s) >= MIN_TYPO_WORDS && random.nextDouble() < cfg.typoChance()) {
            s = typo(s);
        }
        return s;
    }

    static int wordCount(String s) {
        int n = 0;
        Matcher m = TOKEN.matcher(s);
        while (m.find()) n++;
        return n;
    }

    /** All caps with at least three letters: shouting is intentional. */
    static boolean isShout(String s) {
        int letters = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) {
                letters++;
                if (Character.isLowerCase(c)) return false;
            }
        }
        return letters >= 3;
    }

    private enum Kind {
        NEIGHBOR,
        SWAP,
        OMIT,
        DOUBLE
    }

    private String typo(String s) {
        Kind kind;
        double r = random.nextDouble();
        if (r < 0.4) kind = Kind.NEIGHBOR;
        else if (r < 0.7) kind = Kind.SWAP;
        else if (r < 0.9) kind = Kind.OMIT;
        else kind = Kind.DOUBLE;

        Set<String> names = new HashSet<>();
        for (String n : onlineNames.get()) names.add(n.toLowerCase(Locale.ROOT));

        // Candidate positions: absolute string indexes where the edit applies.
        List<Integer> candidates = new ArrayList<>();
        Matcher m = TOKEN.matcher(s);
        while (m.find()) {
            String token = m.group();
            if (!eligible(token, names)) continue;
            int first = firstLetter(token);
            for (int i = first + 1; i < token.length(); i++) {
                char c = token.charAt(i);
                if (!Character.isLetter(c)) continue;
                boolean ok =
                        switch (kind) {
                            case NEIGHBOR -> NEIGHBORS.containsKey(Character.toLowerCase(c));
                            case SWAP ->
                                    i + 1 < token.length()
                                            && Character.isLetter(token.charAt(i + 1))
                                            && token.charAt(i + 1) != c;
                            case OMIT, DOUBLE -> true;
                        };
                if (ok) candidates.add(m.start() + i);
            }
        }
        if (candidates.isEmpty()) return s;

        int pos = candidates.get(random.nextInt(candidates.size()));
        char c = s.charAt(pos);
        StringBuilder sb = new StringBuilder(s);
        switch (kind) {
            case NEIGHBOR -> {
                String options = NEIGHBORS.get(Character.toLowerCase(c));
                char n = options.charAt(random.nextInt(options.length()));
                sb.setCharAt(pos, Character.isUpperCase(c) ? Character.toUpperCase(n) : n);
            }
            case SWAP -> {
                sb.setCharAt(pos, s.charAt(pos + 1));
                sb.setCharAt(pos + 1, c);
            }
            case OMIT -> sb.deleteCharAt(pos);
            case DOUBLE -> sb.insert(pos, c);
        }
        return sb.toString();
    }

    private static boolean eligible(String token, Set<String> onlineNames) {
        int letters = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (Character.isDigit(c) || c == '<' || c == '>' || c == ':') return false;
            if (Character.isLetter(c)) letters++;
        }
        if (letters < 4) return false;
        return !onlineNames.contains(bare(token));
    }

    /** Token without surrounding punctuation, lowercased, for comparing with player names. */
    private static String bare(String token) {
        int a = 0;
        int b = token.length();
        while (a < b && !isNameChar(token.charAt(a))) a++;
        while (b > a && !isNameChar(token.charAt(b - 1))) b--;
        return token.substring(a, b).toLowerCase(Locale.ROOT);
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int firstLetter(String token) {
        for (int i = 0; i < token.length(); i++) {
            if (Character.isLetter(token.charAt(i))) return i;
        }
        return token.length();
    }

    private static Map<Character, String> buildNeighbors() {
        String[] rows = {"qwertzuiop", "asdfghjkl", "yxcvbnm"};
        Map<Character, String> map = new HashMap<>();
        for (int r = 0; r < rows.length; r++) {
            for (int i = 0; i < rows[r].length(); i++) {
                StringBuilder n = new StringBuilder();
                add(n, rows[r], i - 1);
                add(n, rows[r], i + 1);
                if (r > 0) {
                    add(n, rows[r - 1], i);
                    add(n, rows[r - 1], i + 1);
                }
                if (r < rows.length - 1) {
                    add(n, rows[r + 1], i - 1);
                    add(n, rows[r + 1], i);
                }
                map.put(rows[r].charAt(i), n.toString());
            }
        }
        return Map.copyOf(map);
    }

    private static void add(StringBuilder sb, String row, int idx) {
        if (idx >= 0 && idx < row.length()) sb.append(row.charAt(idx));
    }
}
