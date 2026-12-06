package brokoli5191.claudechat.output;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns roman enchantment levels into digits (spec 4): "fortune iii" becomes "fortune 3". The
 * tokens ii, iii and iv are unambiguous and change everywhere. i, v and x only change directly
 * after an enchantment name, because "ich bin x" or "i think" are ordinary text. Runs before the
 * line is lowercased, matching is case-insensitive.
 */
final class RomanLevels {

    private static final String BOUNDARY_BEFORE = "(?<![\\p{L}\\p{N}_])";
    private static final String BOUNDARY_AFTER = "(?![\\p{L}\\p{N}_])";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern ALWAYS = Pattern.compile(BOUNDARY_BEFORE + "(iii|ii|iv)" + BOUNDARY_AFTER, FLAGS);
    private static final Pattern AFTER_NAME = afterNamePattern();

    private RomanLevels() {}

    static String convert(String line) {
        String s = replace(ALWAYS, line);
        return replace(AFTER_NAME, s);
    }

    /** Replaces the last group of every match with its digit value. */
    private static String replace(Pattern p, String s) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        int from = 0;
        while (m.find()) {
            int g = m.groupCount();
            sb.append(s, from, m.start(g)).append(digits(m.group(g)));
            from = m.end(g);
            // Anything after the group inside the match: nothing, the group ends the pattern.
        }
        return sb.append(s, from, s.length()).toString();
    }

    private static String digits(String roman) {
        return switch (roman.toLowerCase(Locale.ROOT)) {
            case "i" -> "1";
            case "ii" -> "2";
            case "iii" -> "3";
            case "iv" -> "4";
            case "v" -> "5";
            case "x" -> "10";
            default -> roman;
        };
    }

    private static Pattern afterNamePattern() {
        List<String> names = new ArrayList<>(EnchantmentNames.ENGLISH);
        names.addAll(EnchantmentNames.GERMAN_UNVERIFIED);
        // Longest first, so "Glück des Meeres" wins over "Glück".
        names.sort(Comparator.comparingInt(String::length).reversed());
        StringBuilder alt = new StringBuilder();
        for (String n : names) {
            if (alt.length() > 0) alt.append('|');
            alt.append(Pattern.quote(n).replace(" ", "\\E\\s\\Q"));
        }
        return Pattern.compile(
                BOUNDARY_BEFORE + "(?:" + alt + ")\\s(i|v|x)" + BOUNDARY_AFTER, FLAGS);
    }
}
