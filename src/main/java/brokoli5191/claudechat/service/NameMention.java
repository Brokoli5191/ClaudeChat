package brokoli5191.claudechat.service;

import java.util.Collection;
import java.util.regex.Pattern;

/**
 * Finds player names in a chat message: whole word, case-insensitive, with the same boundary rule
 * as the trigger word (a neighbouring letter, digit or underscore means no match). "_Sanax" and
 * "Max" match, "Maxi" does not contain "Max".
 */
public final class NameMention {

    private NameMention() {}

    /** True when the text contains the name of anybody in {@code names} except {@code self}. */
    public static boolean mentionsOther(String text, String self, Collection<String> names) {
        if (text == null || text.isEmpty()) return false;
        for (String name : names) {
            if (name == null || name.isBlank() || name.equalsIgnoreCase(self)) continue;
            Pattern p =
                    Pattern.compile(
                            "(?iu)(?<![\\p{L}\\p{N}_])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}_])");
            if (p.matcher(text).find()) return true;
        }
        return false;
    }
}
