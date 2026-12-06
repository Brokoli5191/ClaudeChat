package brokoli5191.claudechat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginStateTest {

    @TempDir Path dir;

    private static InputStream resource(String name) {
        return PluginStateTest.class.getResourceAsStream("/" + name);
    }

    @BeforeEach
    void copyBundledFiles() throws Exception {
        for (String name :
                List.of("config.yml", "persona.md", "knowledge.md", "refusals.txt", "redirects.txt")) {
            try (InputStream in = resource(name)) {
                Files.write(dir.resolve(name), in.readAllBytes());
            }
        }
        ApiKeyLoader.createTemplate(dir);
    }

    private PluginState.Loaded load(boolean strict) {
        return PluginState.load(dir, PluginStateTest::resource, k -> null, "26.3", strict);
    }

    @Test
    void loadsEverythingAndFillsInTheServerVersion() {
        var loaded = load(true);
        var s = loaded.state();
        assertEquals("claude-sonnet-5-5", s.config().model());
        assertTrue(s.systemPrompt().contains("version 26.3"));
        assertTrue(s.systemPrompt().contains("# Persona"));
        assertFalse(s.refusals().isEmpty());
        assertFalse(s.redirects().isEmpty());
        assertFalse(s.apiKey().present(), "the template comment is not a key");
        assertTrue(loaded.warnings().isEmpty(), loaded.warnings().toString());
    }

    @Test
    void aNewKeyIsPickedUpByTheNextLoad() throws Exception {
        assertFalse(load(true).state().apiKey().present());
        Files.writeString(dir.resolve("api-key.txt"), ApiKeyLoader.TEMPLATE_COMMENT + "\nsk-new\n");
        assertEquals("sk-new", load(true).state().apiKey().key().orElseThrow());
    }

    @Test
    void editedConfigAndPersonaAreRead() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "config-version: 4\nmodel: other\nlimits:\n  cooldown-seconds: 9\n");
        Files.writeString(dir.resolve("persona.md"), "grumpy test persona");
        var s = load(true).state();
        assertEquals("other", s.config().model());
        assertEquals(9, s.config().limits().cooldownSeconds());
        assertEquals(1024, s.config().maxTokens(), "missing keys fall back to the bundled defaults");
        assertTrue(s.systemPrompt().contains("grumpy test persona"));
    }

    @Test
    void brokenConfigFailsStrictAndFallsBackOtherwise() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "model: [unclosed\n  - : :\n");
        assertThrows(IllegalStateException.class, () -> load(true));
        var loaded = load(false);
        assertEquals("claude-sonnet-5-5", loaded.state().config().model());
        assertEquals(1, loaded.warnings().size());
    }

    @Test
    void environmentKeyWins() throws Exception {
        var loaded =
                PluginState.load(
                        dir, PluginStateTest::resource, Map.of("ANTHROPIC_API_KEY", "sk-env")::get, "26.3", true);
        assertEquals(ApiKeyLoader.Source.ENVIRONMENT, loaded.state().apiKey().source().orElseThrow());
    }

    @Test
    void missingPoolFileWarnsAndGivesAnEmptyPool() throws Exception {
        Files.delete(dir.resolve("refusals.txt"));
        var loaded = load(true);
        assertTrue(loaded.state().refusals().isEmpty());
        assertEquals(1, loaded.warnings().size());
    }
}
