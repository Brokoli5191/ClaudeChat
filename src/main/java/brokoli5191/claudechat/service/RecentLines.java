package brokoli5191.claudechat.service;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The last lines Claude sent, for the repetition guard (spec 6.4): per player the last
 * {@value #CAPACITY} lines sent to that player (public and private replies, model and pool lines),
 * and the last {@value #CAPACITY} lines sent in public chat to anyone. Lines are kept in their
 * normalised form (see {@link #normalize}). Only lines that were actually sent are recorded, and
 * only lines of {@value #MIN_WORDS} or more words can match. In memory only: nothing is persisted, a restart starts
 * empty. Thread-safe (every method is synchronized, the calls are short); in practice it is
 * touched on the main thread only.
 */
public final class RecentLines {

    /** Lines remembered per player and for the public chat. */
    public static final int CAPACITY = 8;

    /** Lines with fewer words than this never count as a repeat ("jo", "ja klar"). */
    public static final int MIN_WORDS = 3;

    private static final Pattern PUNCTUATION = Pattern.compile("\\p{P}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final Map<UUID, ArrayDeque<String>> perPlayer = new HashMap<>();
    private final ArrayDeque<String> publicChat = new ArrayDeque<>();

    /**
     * Lowercase, punctuation removed, whitespace collapsed and trimmed: "Höhe 15, im Nether!"
     * becomes "höhe 15 im nether".
     */
    public static String normalize(String line) {
        if (line == null) return "";
        String s = PUNCTUATION.matcher(line.toLowerCase(Locale.ROOT)).replaceAll("");
        return WHITESPACE.matcher(s).replaceAll(" ").strip();
    }

    /** Remembers lines that were sent to {@code player}; {@code publicChat} when everybody saw them. */
    public synchronized void record(UUID player, boolean isPublic, List<String> lines) {
        for (String line : lines) {
            String n = normalize(line);
            if (n.isEmpty()) continue;
            push(perPlayer.computeIfAbsent(player, id -> new ArrayDeque<>()), n);
            if (isPublic) push(publicChat, n);
        }
    }

    private static void push(ArrayDeque<String> q, String n) {
        q.addLast(n);
        while (q.size() > CAPACITY) q.removeFirst();
    }

    /**
     * True when any line of {@value #MIN_WORDS} or more words (after normalising) equals one of the
     * last lines sent to the player or one of the last public lines. Shorter lines never match.
     */
    public synchronized boolean repeats(UUID player, List<String> lines) {
        ArrayDeque<String> mine = perPlayer.get(player);
        for (String line : lines) {
            String n = normalize(line);
            if (wordCount(n) < MIN_WORDS) continue;
            if ((mine != null && mine.contains(n)) || publicChat.contains(n)) return true;
        }
        return false;
    }

    /** Words of an already normalised line. */
    static int wordCount(String normalized) {
        return normalized.isEmpty() ? 0 : normalized.split(" ").length;
    }

    /** Forgets what was sent to the player (quit, reset). The public record stays. */
    public synchronized void clear(UUID player) {
        perPlayer.remove(player);
    }
}
