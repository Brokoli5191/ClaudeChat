package brokoli5191.claudechat.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigMigrationTest {

    private static final List<String> TEXT =
            List.of("persona.md", "knowledge.md", "refusals.txt", "redirects.txt");

    @TempDir Path dir;

    private static InputStream res(String name) {
        return ConfigMigrationTest.class.getResourceAsStream("/" + name);
    }

    private static byte[] bytes(String name) throws Exception {
        try (InputStream in = res(name)) {
            return in.readAllBytes();
        }
    }

    /** A plugin folder as 0.1.3 left it, optionally with a customised chat format. */
    @BeforeEach
    void installV1() throws Exception {
        Files.write(dir.resolve("config.yml"), bytes("migration/v1/config.yml"));
        for (String t : TEXT) Files.write(dir.resolve(t), bytes("migration/v1/" + t));
    }

    private void customFormat() throws Exception {
        Path f = dir.resolve("config.yml");
        String text = Files.readString(f);
        String old = "public: \"&7[&cAI&7] &f{name}&7: &f{message}\"";
        assertTrue(text.contains(old));
        Files.writeString(f, text.replace(old, "public: \"&6<{name}> &f{message}\""));
    }

    private ConfigMigration.Result migrate() {
        return ConfigMigration.migrate(dir, ConfigMigrationTest::res);
    }

    private YamlConfiguration config() {
        return YamlConfiguration.loadConfiguration(dir.resolve("config.yml").toFile());
    }

    @Test
    void theShippedV1FilesAreTheReleaseDefaults() throws Exception {
        // The v1 text defaults of 0.1.3: refusals and redirects are unchanged since then.
        assertArrayEquals(bytes("refusals.txt"), bytes("migration/v1/refusals.txt"));
        assertArrayEquals(bytes("redirects.txt"), bytes("migration/v1/redirects.txt"));
        assertFalse(java.util.Arrays.equals(bytes("persona.md"), bytes("migration/v1/persona.md")));
        assertEquals(1, YamlConfiguration.loadConfiguration(
                dir.resolve("config.yml").toFile()).getInt("config-version", 1));
    }

    @Test
    void oldConfigGetsTheNewDefaultsAndKeepsCustomValues() throws Exception {
        customFormat();
        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        YamlConfiguration v2 = YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(res("config.yml"), StandardCharsets.UTF_8));

        assertEquals("&6<{name}> &f{message}", y.getString("chat-format.public"), "kept");
        for (String k :
                List.of(
                        "system-prompt", "output.max-lines", "humanize.typo-chance",
                        "mood.refuse-chance", "mood.derail-chance", "events.join-quit", "events.sleep")) {
            assertEquals(v2.get(k), y.get(k), k);
        }
        assertTrue(y.getString("system-prompt").contains("CONTINUE"));
        assertEquals(2, y.getInt("output.max-lines"));
        assertEquals(0.04, y.getDouble("humanize.typo-chance"));
        assertFalse(y.contains("mood.force-yield-after"));
        assertFalse(y.contains("mood.sulk-timeout-minutes"));
        assertEquals(60, y.getInt("conversation.window-seconds"));
        assertEquals(8, y.getInt("conversation.max-turns"));
        assertEquals(3, y.getInt("config-version"));
        assertEquals(v2.get("redirect.targets"), y.get("redirect.targets"));

        // Backup of the user's file, byte for byte.
        Path bak = dir.resolve("config.yml.bak-v1");
        assertTrue(Files.exists(bak));
        assertTrue(Files.readString(bak).contains("&6<{name}> &f{message}"));
        assertTrue(Files.readString(dir.resolve("config.yml")).contains("# LPC syntax"), "comments stay");

        String summary = String.join("\n", r.infos());
        assertTrue(summary.contains("version 1 to 2"), summary);
        assertTrue(summary.contains("Set to the new defaults: ") && summary.contains("system-prompt"), summary);
        assertTrue(summary.contains("Removed: ") && summary.contains("mood.force-yield-after")
                && summary.contains("mood.sulk-timeout-minutes"), summary);
        assertTrue(summary.contains("Added: ") && summary.contains("conversation.window-seconds"), summary);
        assertTrue(summary.contains("Kept your own values: chat-format.public"), summary);
        assertFalse(summary.contains("Kept your own values: none"));
    }

    @Test
    void anUnchangedOldFileKeepsNothingAndTheResultEqualsTheNewDefaults() throws Exception {
        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        YamlConfiguration v2 = YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(res("config.yml"), StandardCharsets.UTF_8));
        for (String k : v2.getKeys(true)) {
            if (!v2.isConfigurationSection(k)) assertEquals(v2.get(k), y.get(k), k);
        }
        assertEquals(v2.getKeys(true), y.getKeys(true));
        assertTrue(String.join("\n", r.infos()).contains("Kept your own values: none"));
    }

    @Test
    void unknownUserKeysAreKeptAndChangedListsToo() throws Exception {
        Path f = dir.resolve("config.yml");
        Files.writeString(
                f,
                Files.readString(f)
                        .replace("typing: [\"mom\"", "typing: [\"hm\", \"mom\"")
                        + "\nmy-extra:\n  note: hallo\n");
        migrate();
        YamlConfiguration y = config();
        assertEquals("hallo", y.getString("my-extra.note"));
        assertEquals("hm", y.getStringList("messages.typing").get(0));
    }

    @Test
    void anUnchangedOldPersonaIsReplacedAndTheOthersStayAsTheyAre() throws Exception {
        ConfigMigration.Result r = migrate();
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));
        for (String t : List.of("knowledge.md", "refusals.txt", "redirects.txt")) {
            assertArrayEquals(bytes(t), Files.readAllBytes(dir.resolve(t)), t);
        }
        String summary = String.join("\n", r.infos());
        assertTrue(summary.contains("persona.md: replaced"), summary);
        assertTrue(summary.contains("Unchanged: knowledge.md, refusals.txt, redirects.txt"), summary);
        assertTrue(r.warnings().isEmpty());
    }

    @Test
    void aChangedPersonaIsKeptWithAWarning() throws Exception {
        Files.writeString(dir.resolve("persona.md"), "mein eigener text\n");
        ConfigMigration.Result r = migrate();
        assertEquals("mein eigener text\n", Files.readString(dir.resolve("persona.md")));
        assertEquals(1, r.warnings().size(), r.warnings().toString());
        assertTrue(r.warnings().get(0).startsWith("persona.md: the default changed"));
    }

    @Test
    void aChangedFileWhoseDefaultDidNotChangeIsLeftAloneWithoutAWarning() throws Exception {
        Files.writeString(dir.resolve("refusals.txt"), "na\n");
        ConfigMigration.Result r = migrate();
        assertEquals("na\n", Files.readString(dir.resolve("refusals.txt")));
        assertTrue(r.warnings().isEmpty());
    }

    @Test
    void aSecondRunChangesNothingAndSaysNothing() throws Exception {
        customFormat();
        Files.writeString(dir.resolve("persona.md"), "mein eigener text\n");
        migrate();
        byte[][] before = new byte[TEXT.size() + 2][];
        List<String> names = new java.util.ArrayList<>(TEXT);
        names.add("config.yml");
        names.add("config.yml.bak-v1");
        for (int i = 0; i < names.size(); i++) before[i] = Files.readAllBytes(dir.resolve(names.get(i)));

        ConfigMigration.Result again = migrate();
        assertTrue(again.infos().isEmpty());
        assertTrue(again.warnings().isEmpty());
        for (int i = 0; i < names.size(); i++) {
            assertArrayEquals(before[i], Files.readAllBytes(dir.resolve(names.get(i))), names.get(i));
        }
    }

    @Test
    void anExistingBackupIsNeverOverwritten() throws Exception {
        Files.writeString(dir.resolve("config.yml.bak-v1"), "alt");
        migrate();
        assertEquals("alt", Files.readString(dir.resolve("config.yml.bak-v1")));
    }

    @Test
    void aCurrentOrMissingOrBrokenConfigIsNotTouched() throws Exception {
        Path f = dir.resolve("config.yml");
        Files.delete(f);
        assertTrue(migrate().infos().isEmpty());
        Files.writeString(f, "model: [unclosed\n  - : :\n");
        assertTrue(migrate().infos().isEmpty());
        assertEquals("model: [unclosed\n  - : :\n", Files.readString(f));
        assertFalse(Files.exists(dir.resolve("config.yml.bak-v1")));
        Files.write(f, bytes("config.yml"));
        assertTrue(migrate().infos().isEmpty());
        Files.writeString(f, "config-version: 99\n");
        assertTrue(migrate().infos().isEmpty());
    }

    @Test
    void loadingThroughPluginStateMigratesOnceAndLogsTheSummaryOnce() throws Exception {
        customFormat();
        var first = PluginState.load(dir, ConfigMigrationTest::res, k -> null, "26.3", true);
        assertFalse(first.infos().isEmpty());
        assertEquals("&6<{name}> &f{message}", first.state().config().chatFormat().publicFormat());
        assertEquals(2, first.state().config().output().maxLines());
        assertTrue(first.state().systemPrompt().contains("CONTINUE"));
        assertTrue(first.state().systemPrompt().contains("# Persona"));
        byte[] cfg = Files.readAllBytes(dir.resolve("config.yml"));
        var second = PluginState.load(dir, ConfigMigrationTest::res, k -> null, "26.3", true);
        assertTrue(second.infos().isEmpty());
        assertArrayEquals(cfg, Files.readAllBytes(dir.resolve("config.yml")));
        // The migrated file loads to the same config as the bundled default plus the custom format.
        assertEquals(0.04, second.state().config().humanize().typoChance());
    }

    // ---- step 2 to 3 ----------------------------------------------------------------------

    private void installV2() throws Exception {
        Files.write(dir.resolve("config.yml"), bytes("migration/v2/config.yml"));
        for (String t : TEXT) Files.write(dir.resolve(t), bytes("migration/v2/" + t));
    }

    @Test
    void theShippedV2FilesAreTheRelease021Defaults() throws Exception {
        for (String t : List.of("knowledge.md", "refusals.txt", "redirects.txt")) {
            assertArrayEquals(bytes(t), bytes("migration/v2/" + t), t);
        }
        assertFalse(java.util.Arrays.equals(bytes("persona.md"), bytes("migration/v2/persona.md")));
        assertEquals(2, YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
                res("migration/v2/config.yml"), StandardCharsets.UTF_8)).getInt("config-version"));
        assertEquals(3, YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
                res("config.yml"), StandardCharsets.UTF_8)).getInt("config-version"));
    }

    @Test
    void aV2ConfigKeepsCustomValuesAndGetsTheNewSystemPrompt() throws Exception {
        installV2();
        Path f = dir.resolve("config.yml");
        String old = "public: \"&7[&cAI&7] &f{name}&7: &f{message}\"";
        assertTrue(Files.readString(f).contains(old));
        Files.writeString(f, Files.readString(f).replace(old, "public: \"&6<{name}> &f{message}\""));

        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        YamlConfiguration v3 = YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(res("config.yml"), StandardCharsets.UTF_8));
        assertEquals("&6<{name}> &f{message}", y.getString("chat-format.public"));
        assertEquals(v3.getString("system-prompt"), y.getString("system-prompt"));
        assertTrue(y.getString("system-prompt").contains("Numbers as digits"));
        assertEquals(3, y.getInt("config-version"));
        assertTrue(Files.exists(dir.resolve("config.yml.bak-v2")));
        assertFalse(Files.exists(dir.resolve("config.yml.bak-v1")));
        assertTrue(Files.readString(dir.resolve("config.yml.bak-v2")).contains("&6<{name}>"));
        String summary = String.join("\n", r.infos());
        assertTrue(summary.contains("version 2 to 3"), summary);
        assertTrue(summary.contains("Set to the new defaults: system-prompt"), summary);
        assertTrue(summary.contains("Kept your own values: chat-format.public"), summary);
    }

    @Test
    void aCustomSystemPromptSurvivesTheV2Step() throws Exception {
        installV2();
        Path f = dir.resolve("config.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f.toFile());
        y.set("system-prompt", "mein prompt");
        y.save(f.toFile());
        migrate();
        assertEquals("mein prompt", config().getString("system-prompt"));
    }

    @Test
    void anUnchangedV2PersonaIsReplacedAndAChangedOneIsKeptWithAWarning() throws Exception {
        installV2();
        ConfigMigration.Result r = migrate();
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));
        assertTrue(String.join("\n", r.infos()).contains("persona.md: replaced"));
        assertTrue(r.warnings().isEmpty());

        Path other = Files.createTempDirectory(dir, "o");
        Files.write(other.resolve("config.yml"), bytes("migration/v2/config.yml"));
        for (String t : TEXT) Files.write(other.resolve(t), bytes("migration/v2/" + t));
        Files.writeString(other.resolve("persona.md"), "mein eigener text\n");
        ConfigMigration.Result r2 = ConfigMigration.migrate(other, ConfigMigrationTest::res);
        assertEquals("mein eigener text\n", Files.readString(other.resolve("persona.md")));
        assertEquals(1, r2.warnings().size(), r2.warnings().toString());
        assertTrue(r2.warnings().get(0).startsWith("persona.md: the default changed"));
    }

    @Test
    void aV1ConfigGoesThroughBothStepsInOneLoad() throws Exception {
        customFormat();
        Files.writeString(dir.resolve("persona.md"), "mein eigener text\n");
        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        assertEquals(3, y.getInt("config-version"));
        assertEquals("&6<{name}> &f{message}", y.getString("chat-format.public"));
        assertTrue(y.getString("system-prompt").contains("Numbers as digits"));
        assertTrue(Files.exists(dir.resolve("config.yml.bak-v1")));
        assertTrue(Files.exists(dir.resolve("config.yml.bak-v2")));
        String summary = String.join("\n", r.infos());
        assertTrue(summary.contains("version 1 to 2") && summary.contains("version 2 to 3"), summary);
        assertEquals("mein eigener text\n", Files.readString(dir.resolve("persona.md")));
        assertEquals(1, r.warnings().size(), "one warning although two steps met the file");
    }

    @Test
    void anUnchangedV1PersonaEndsUpAsTheV3Persona() throws Exception {
        migrate();
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));
    }

    @Test
    void aSecondLoadOfAV2ConfigChangesNothing() throws Exception {
        installV2();
        migrate();
        List<String> names = new java.util.ArrayList<>(TEXT);
        names.add("config.yml");
        names.add("config.yml.bak-v2");
        List<byte[]> before = new java.util.ArrayList<>();
        for (String n : names) before.add(Files.readAllBytes(dir.resolve(n)));
        ConfigMigration.Result again = migrate();
        assertTrue(again.infos().isEmpty());
        assertTrue(again.warnings().isEmpty());
        for (int i = 0; i < names.size(); i++) {
            assertArrayEquals(before.get(i), Files.readAllBytes(dir.resolve(names.get(i))), names.get(i));
        }
    }
}
