package brokoli5191.claudechat.mood;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinePoolTest {

    @Test
    void skipsCommentsAndSplitsOnPipe(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("r.txt");
        Files.writeString(f, "# header\n\nnein|lol\n");
        LinePool pool = LinePool.load(f, new Random(1));
        assertEquals("nein\nlol", pool.next("x"));
    }

    @Test
    void emptyPoolUsesFallback() {
        assertEquals("na", new LinePool(java.util.List.of(), new Random()).next("na"));
    }
}
