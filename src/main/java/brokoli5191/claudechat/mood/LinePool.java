package brokoli5191.claudechat.mood;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * File-backed pool of canned lines (refusals.txt, redirects.txt). A '|' inside a line separates
 * chat messages and is returned as a newline. Lines starting with '#' are comments.
 */
public final class LinePool {

    private final List<String> lines;
    private final Random random;

    public LinePool(List<String> lines, Random random) {
        this.lines = List.copyOf(lines);
        this.random = random;
    }

    public static LinePool load(Path file, Random random) throws IOException {
        List<String> out = new ArrayList<>();
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            out.add(line.replace('|', '\n'));
        }
        return new LinePool(out, random);
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    /** A random line, or the given fallback when the pool is empty. */
    public String next(String fallback) {
        return lines.isEmpty() ? fallback : lines.get(random.nextInt(lines.size()));
    }
}
