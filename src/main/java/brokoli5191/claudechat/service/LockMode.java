package brokoli5191.claudechat.service;

import java.util.List;
import java.util.Locale;

/** The global lock (spec 9): who may not talk to Claude right now. */
public enum LockMode {
    /** Nobody is locked out. */
    OFF,
    /** Everybody is locked out, admins included. */
    ALL,
    /** Everybody except members of the configured exempt groups is locked out. */
    PLAYERS;

    /** The mode stored under this name, OFF for anything unknown. */
    public static LockMode parse(String s) {
        if (s == null) return OFF;
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return OFF;
        }
    }

    /** The state in German for the admin output (status, lock confirmations). */
    public String describe(List<String> exemptGroups) {
        return switch (this) {
            case OFF -> "aus";
            case ALL -> "alle gesperrt (auch Admins)";
            case PLAYERS ->
                    "alle gesperrt außer Gruppen: "
                            + (exemptGroups.isEmpty() ? "keine" : String.join(", ", exemptGroups));
        };
    }
}
