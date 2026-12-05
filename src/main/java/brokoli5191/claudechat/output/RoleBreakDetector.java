package brokoli5191.claudechat.output;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Detects replies where the model fell out of its role (spec 2.5). */
public final class RoleBreakDetector {

    private final List<Pattern> patterns;

    public RoleBreakDetector(List<String> regexes, Consumer<String> onInvalid) {
        List<Pattern> compiled = new ArrayList<>();
        for (String r : regexes) {
            try {
                compiled.add(Pattern.compile(r, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
            } catch (PatternSyntaxException e) {
                onInvalid.accept("Ignoring invalid role-break pattern '" + r + "': " + e.getDescription());
            }
        }
        this.patterns = List.copyOf(compiled);
    }

    private static final Pattern TAGS = Pattern.compile("</?[A-Za-z][^<>]*>");
    private static final Pattern EMPHASIS = Pattern.compile("[*_~`]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * Matches the raw text and a normalised copy: tag markup and Markdown emphasis removed, all
     * whitespace (newlines included) collapsed to single spaces. The model splits sentences into
     * lines and may add markup, the configured patterns expect plain running text.
     */
    public boolean matches(String text) {
        if (text == null) return false;
        String plain = normalise(text);
        for (Pattern p : patterns) {
            if (p.matcher(text).find() || p.matcher(plain).find()) return true;
        }
        return false;
    }

    static String normalise(String text) {
        String s = TAGS.matcher(text).replaceAll("");
        s = EMPHASIS.matcher(s).replaceAll("");
        return WHITESPACE.matcher(s).replaceAll(" ").strip();
    }
}
