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

    public boolean matches(String text) {
        if (text == null) return false;
        for (Pattern p : patterns) {
            if (p.matcher(text).find()) return true;
        }
        return false;
    }
}
