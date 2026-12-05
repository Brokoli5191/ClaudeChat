package brokoli5191.claudechat.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class RoleBreakDetectorTest {

    private static List<String> patterns() throws Exception {
        try (InputStream in = RoleBreakDetectorTest.class.getResourceAsStream("/config.yml")) {
            YamlConfiguration y = new YamlConfiguration();
            y.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            return y.getStringList("role-break.patterns");
        }
    }

    @Test
    void everyDefaultPatternMatches() throws Exception {
        List<String> patterns = patterns();
        assertEquals(7, patterns.size());
        Map<Integer, String> samples =
                Map.of(
                        0, "Als KI kann ich das nicht",
                        1, "Ich kann dir dabei nicht helfen",
                        2, "I can't help with that",
                        3, "i'm not comfortable with this",
                        4, "Tut mir leid, aber nein",
                        5, "bleiben wir bitte respektvoll",
                        6, "lass uns lieber nett sein");
        for (int i = 0; i < patterns.size(); i++) {
            // each pattern on its own must hit its sample
            RoleBreakDetector single = new RoleBreakDetector(List.of(patterns.get(i)), s -> {});
            assertTrue(single.matches(samples.get(i)), patterns.get(i));
        }
        RoleBreakDetector all = new RoleBreakDetector(patterns, s -> {});
        samples.values().forEach(s -> assertTrue(all.matches(s), s));
    }

    @Test
    void normalGrumpyLinesDoNotMatch() throws Exception {
        RoleBreakDetector d = new RoleBreakDetector(patterns(), s -> {});
        for (String s : List.of("na", "frag joe", "mom", "auf hoehe 15 im nether", "bitte sehr")) {
            assertFalse(d.matches(s), s);
        }
    }

    @Test
    void invalidPatternIsReportedAndSkipped() {
        List<String> warnings = new ArrayList<>();
        RoleBreakDetector d = new RoleBreakDetector(List.of("(", "foo"), warnings::add);
        assertEquals(1, warnings.size());
        assertTrue(d.matches("FOO"));
    }
}
