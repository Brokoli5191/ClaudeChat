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
        // redirects.txt changed after 0.3.0 (the hotline line was removed), so it differs now.
        assertFalse(java.util.Arrays.equals(bytes("redirects.txt"), bytes("migration/v1/redirects.txt")));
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
        assertEquals(4, y.getInt("config-version"));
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
    void aChangedPersonaIsReplacedByTheLastStepAndBackedUpWithoutAStaleWarning() throws Exception {
        Files.writeString(dir.resolve("persona.md"), "mein eigener text\n");
        ConfigMigration.Result r = migrate();
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));
        assertEquals("mein eigener text\n", Files.readString(dir.resolve("persona.md.bak-v3")));
        assertTrue(r.warnings().isEmpty(), r.warnings().toString());
        assertTrue(String.join("\n", r.infos()).contains("persona.md was customized, replaced, old version in persona.md.bak-v3"));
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
            assertArrayEquals(bytes("migration/v3/" + t), bytes("migration/v2/" + t), t);
        }
        assertFalse(java.util.Arrays.equals(bytes("migration/v3/persona.md"), bytes("migration/v2/persona.md")));
        assertEquals(2, YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
                res("migration/v2/config.yml"), StandardCharsets.UTF_8)).getInt("config-version"));
        assertEquals(3, YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
                res("migration/v3/config.yml"), StandardCharsets.UTF_8)).getInt("config-version"));
        assertEquals(4, YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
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
        assertEquals(4, y.getInt("config-version"));
        assertTrue(Files.exists(dir.resolve("config.yml.bak-v2")));
        assertTrue(Files.exists(dir.resolve("config.yml.bak-v3")));
        assertFalse(Files.exists(dir.resolve("config.yml.bak-v1")));
        assertTrue(Files.readString(dir.resolve("config.yml.bak-v2")).contains("&6<{name}>"));
        String summary = String.join("\n", r.infos());
        assertTrue(summary.contains("version 2 to 3"), summary);
        assertTrue(summary.contains("Set to the new defaults: system-prompt"), summary);
        assertTrue(summary.contains("Kept your own values: chat-format.public"), summary);
    }

    @Test
    void aCustomSystemPromptSurvivesTheV2StepButNotTheV4Step() throws Exception {
        installV2();
        Path f = dir.resolve("config.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f.toFile());
        y.set("system-prompt", "mein prompt");
        y.save(f.toFile());
        migrate();
        YamlConfiguration bundled = YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(res("config.yml"), StandardCharsets.UTF_8));
        assertEquals(bundled.getString("system-prompt"), config().getString("system-prompt"));
        assertTrue(Files.readString(dir.resolve("config.yml.bak-v2")).contains("mein prompt"));
        assertTrue(Files.readString(dir.resolve("config.yml.bak-v3")).contains("mein prompt"));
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
        // Kept by the 2 to 3 step (with a warning), replaced and backed up by the 3 to 4 step.
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(other.resolve("persona.md")));
        assertEquals("mein eigener text\n", Files.readString(other.resolve("persona.md.bak-v3")));
        assertTrue(r2.warnings().isEmpty(), r2.warnings().toString());
    }

    @Test
    void aV1ConfigGoesThroughAllStepsInOneLoad() throws Exception {
        customFormat();
        Files.writeString(dir.resolve("persona.md"), "mein eigener text\n");
        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        assertEquals(4, y.getInt("config-version"));
        assertEquals("&6<{name}> &f{message}", y.getString("chat-format.public"));
        assertTrue(y.getString("system-prompt").contains("Numbers as digits"));
        for (int v = 1; v <= 3; v++) assertTrue(Files.exists(dir.resolve("config.yml.bak-v" + v)), "bak-v" + v);
        String summary = String.join("\n", r.infos());
        assertTrue(
                summary.contains("version 1 to 2")
                        && summary.contains("version 2 to 3")
                        && summary.contains("version 3 to 4"),
                summary);
        assertEquals("mein eigener text\n", Files.readString(dir.resolve("persona.md.bak-v3")));
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));
        assertTrue(r.warnings().isEmpty(), "no stale warning, the persona was replaced in the end");
    }

    @Test
    void anUnchangedV1PersonaEndsUpAsTheV4Persona() throws Exception {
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

    // ---- step 3 to 4 ----------------------------------------------------------------------

    private static final String BLOCK = "## Neuere Versionen\n- 26.2: neues zeug\n- 26.3: noch mehr\n";

    /** The bundled resources, but with a fixed knowledge.md default so the append logic is testable. */
    private static InputStream resWithKnowledge(String name) {
        if (name.equals("knowledge.md")) return new java.io.ByteArrayInputStream(BLOCK.getBytes(StandardCharsets.UTF_8));
        return res(name);
    }

    private void installV3() throws Exception {
        Files.write(dir.resolve("config.yml"), bytes("migration/v3/config.yml"));
        for (String t : TEXT) Files.write(dir.resolve(t), bytes("migration/v3/" + t));
    }

    private void editConfig(String from, String to) throws Exception {
        Path f = dir.resolve("config.yml");
        String text = Files.readString(f);
        assertTrue(text.contains(from), from);
        Files.writeString(f, text.replace(from, to));
    }

    private static final String PUBLIC_OLD = "public: \"&7[&cAI&7] &f{name}&7: &f{message}\"";

    private List<String> snapshotNames() {
        return List.of(
                "config.yml", "config.yml.bak-v3", "persona.md", "persona.md.bak-v3", "knowledge.md",
                "refusals.txt", "redirects.txt");
    }

    private java.util.Map<String, byte[]> snapshot() throws Exception {
        java.util.Map<String, byte[]> m = new java.util.LinkedHashMap<>();
        for (String n : snapshotNames()) {
            if (Files.exists(dir.resolve(n))) m.put(n, Files.readAllBytes(dir.resolve(n)));
        }
        return m;
    }

    @Test
    void theShippedV3FilesAreTheRelease030Defaults() throws Exception {
        assertEquals(3, YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
                res("migration/v3/config.yml"), StandardCharsets.UTF_8)).getInt("config-version"));
        assertEquals(0, bytes("migration/v3/knowledge.md").length, "0.3.0 shipped an empty knowledge.md");
        assertArrayEquals(bytes("refusals.txt"), bytes("migration/v3/refusals.txt"));
        assertFalse(java.util.Arrays.equals(bytes("redirects.txt"), bytes("migration/v3/redirects.txt")));
        assertTrue(new String(bytes("migration/v3/redirects.txt"), StandardCharsets.UTF_8).contains("ich bin nd die hotline"));
        assertFalse(new String(bytes("redirects.txt"), StandardCharsets.UTF_8).contains("ich bin nd die hotline"));
        assertFalse(java.util.Arrays.equals(bytes("persona.md"), bytes("migration/v3/persona.md")));
        YamlConfiguration v3 = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(
                res("migration/v3/config.yml"), StandardCharsets.UTF_8));
        assertEquals("claude-haiku-5-5", v3.getString("model"));
        assertEquals(0.10, v3.getDouble("pricing.input-per-mtok"));
    }

    @Test
    void aReal030InstallWithChangesGetsEveryV4Rule() throws Exception {
        installV3();
        editConfig(PUBLIC_OLD, "public: \"&6<{name}> &f{message}\"");
        editConfig("Reply in the language of the message.", "Reply in the language of the message. MEIN EIGENER SATZ");
        Files.writeString(dir.resolve("persona.md"), "meine eigene persona\n");

        ConfigMigration.Result r = ConfigMigration.migrate(dir, ConfigMigrationTest::res);
        YamlConfiguration y = config();
        YamlConfiguration bundled = YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(res("config.yml"), StandardCharsets.UTF_8));

        assertEquals(4, y.getInt("config-version"));
        assertEquals("claude-sonnet-5-5", y.getString("model"));
        assertEquals(2.0, y.getDouble("pricing.input-per-mtok"));
        assertEquals(10.0, y.getDouble("pricing.output-per-mtok"));
        assertEquals(0.10, y.getDouble("pricing.cache-read-per-mtok"));
        assertEquals(2.50, y.getDouble("pricing.cache-write-per-mtok"));
        assertEquals(10.0, y.getDouble("pricing.web-search-per-1000"));
        // The system prompt is the v4 golden text, the custom sentence is gone.
        try (var in = ConfigMigrationTest.class.getResourceAsStream("/kernprompt.txt")) {
            String golden = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(golden.stripTrailing(), y.getString("system-prompt").stripTrailing());
        }
        assertFalse(y.getString("system-prompt").contains("MEIN EIGENER SATZ"));
        assertEquals("&6<{name}> &f{message}", y.getString("chat-format.public"), "other custom values stay");
        assertEquals(0.8, y.getDouble("humanize.strip-trailing-lol-chance"), "new key arrives through the default");

        // Backups: the config backup holds the old prompt, the persona has its own backup.
        assertTrue(Files.readString(dir.resolve("config.yml.bak-v3")).contains("MEIN EIGENER SATZ"));
        assertEquals("meine eigene persona\n", Files.readString(dir.resolve("persona.md.bak-v3")));
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));

        // The commented Haiku alternative came along with the new default.
        String text = Files.readString(dir.resolve("config.yml"));
        assertTrue(text.contains("# model: \"claude-haiku-5-5\""), text);
        assertTrue(text.contains("#   input-per-mtok: 0.10"), text);
        assertTrue(text.contains("#   cache-write-per-mtok: 0.125"), text);
        assertTrue(text.contains("# LPC syntax"), "other comments stay");
        assertEquals(bundled.getKeys(true), y.getKeys(true));

        // Knowledge was the empty 0.3.0 default: now the bundled default.
        assertArrayEquals(bytes("knowledge.md"), Files.readAllBytes(dir.resolve("knowledge.md")));

        String log = String.join("\n", r.infos());
        assertTrue(log.contains("version 3 to 4"), log);
        assertTrue(log.contains("system-prompt was customized, replaced, old version in config.yml.bak-v3"), log);
        assertTrue(log.contains("persona.md was customized, replaced, old version in persona.md.bak-v3"), log);
        assertTrue(log.contains("model and pricing were the Haiku defaults"), log);
        assertTrue(r.warnings().isEmpty(), r.warnings().toString());

        // Second start: nothing runs, nothing changes.
        java.util.Map<String, byte[]> before = snapshot();
        ConfigMigration.Result again = ConfigMigration.migrate(dir, ConfigMigrationTest::res);
        assertTrue(again.infos().isEmpty() && again.warnings().isEmpty());
        java.util.Map<String, byte[]> after = snapshot();
        assertEquals(before.keySet(), after.keySet());
        for (String n : before.keySet()) assertArrayEquals(before.get(n), after.get(n), n);
    }

    @Test
    void anUnchangedPromptAndPersonaAreReplacedWithoutAPersonaBackup() throws Exception {
        installV3();
        ConfigMigration.Result r = migrate();
        assertFalse(Files.exists(dir.resolve("persona.md.bak-v3")));
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(dir.resolve("persona.md")));
        String log = String.join("\n", r.infos());
        assertFalse(log.contains("was customized"), log);
        assertTrue(log.contains("persona.md: replaced with the new default."), log);
        assertTrue(Files.exists(dir.resolve("config.yml.bak-v3")), "the normal per-step backup");
    }

    @Test
    void aCustomModelKeepsModelAndPricingTogether() throws Exception {
        installV3();
        editConfig("model: \"claude-haiku-5-5\"", "model: \"claude-opus-5-5\"");
        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        assertEquals("claude-opus-5-5", y.getString("model"));
        assertEquals(0.10, y.getDouble("pricing.input-per-mtok"), "pricing stays with the model");
        assertEquals(0.50, y.getDouble("pricing.output-per-mtok"));
        assertEquals(0.125, y.getDouble("pricing.cache-write-per-mtok"));
        assertTrue(String.join("\n", r.infos()).contains("both kept as they are"));
    }

    @Test
    void customPricingKeepsPricingAndModelTogether() throws Exception {
        installV3();
        editConfig("output-per-mtok: 0.50", "output-per-mtok: 0.75");
        ConfigMigration.Result r = migrate();
        YamlConfiguration y = config();
        assertEquals("claude-haiku-5-5", y.getString("model"), "model stays with the prices");
        assertEquals(0.75, y.getDouble("pricing.output-per-mtok"));
        assertEquals(0.10, y.getDouble("pricing.input-per-mtok"));
        assertTrue(String.join("\n", r.infos()).contains("both kept as they are"));
    }

    @Test
    void pricesAreComparedNumericallyNotAsText() throws Exception {
        installV3();
        editConfig("input-per-mtok: 0.10", "input-per-mtok: 0.1");
        editConfig("web-search-per-1000: 10.0", "web-search-per-1000: 10");
        migrate();
        assertEquals("claude-sonnet-5-5", config().getString("model"));
        assertEquals(2.0, config().getDouble("pricing.input-per-mtok"));
    }

    @Test
    void aCustomizedKnowledgeFileGetsTheBlockAppendedOnce() throws Exception {
        installV3();
        Files.writeString(dir.resolve("knowledge.md"), "- spawn ist bei 0 0\n- joe wohnt im nether");
        ConfigMigration.Result r = ConfigMigration.migrate(dir, ConfigMigrationTest::resWithKnowledge);
        assertEquals(
                "- spawn ist bei 0 0\n- joe wohnt im nether\n\n" + BLOCK,
                Files.readString(dir.resolve("knowledge.md")));
        assertTrue(String.join("\n", r.infos()).contains("knowledge.md: your own text was kept"));
        // A second start does not append again (no migration runs) ...
        byte[] once = Files.readAllBytes(dir.resolve("knowledge.md"));
        ConfigMigration.migrate(dir, ConfigMigrationTest::resWithKnowledge);
        assertArrayEquals(once, Files.readAllBytes(dir.resolve("knowledge.md")));
        // ... and even a forced second pass would see the heading and leave it.
        Files.writeString(dir.resolve("config.yml"), Files.readString(dir.resolve("config.yml")).replace("config-version: 4", "config-version: 3"));
        ConfigMigration.migrate(dir, ConfigMigrationTest::resWithKnowledge);
        assertArrayEquals(once, Files.readAllBytes(dir.resolve("knowledge.md")));
    }

    @Test
    void knowledgeThatAlreadyHasTheHeadingIsUntouched() throws Exception {
        installV3();
        String mine = "- eigenes\n  ## Neuere Versionen  \n- schon da";
        Files.writeString(dir.resolve("knowledge.md"), mine);
        ConfigMigration.Result r = ConfigMigration.migrate(dir, ConfigMigrationTest::resWithKnowledge);
        assertEquals(mine, Files.readString(dir.resolve("knowledge.md")));
        assertTrue(String.join("\n", r.infos()).contains("already has"));
    }

    @Test
    void anEmptyKnowledgeFileIsReplacedByTheNewDefault() throws Exception {
        installV3();
        ConfigMigration.migrate(dir, ConfigMigrationTest::resWithKnowledge);
        assertEquals(BLOCK, Files.readString(dir.resolve("knowledge.md")));
    }

    @Test
    void aKnowledgeDefaultThatIsStillEmptyChangesNothing() throws Exception {
        installV3();
        Files.writeString(dir.resolve("knowledge.md"), "- eigenes\n");
        ConfigMigration.migrate(dir, name -> name.equals("knowledge.md") ? new java.io.ByteArrayInputStream(new byte[0]) : res(name));
        assertEquals("- eigenes\n", Files.readString(dir.resolve("knowledge.md")));
    }

    @Test
    void theOlderInstallsEndAtV4WithEveryBackup() throws Exception {
        // 0.1.3
        ConfigMigration.migrate(dir, ConfigMigrationTest::res);
        assertEquals(4, config().getInt("config-version"));
        for (int v = 1; v <= 3; v++) assertTrue(Files.exists(dir.resolve("config.yml.bak-v" + v)), "0.1.3 bak-v" + v);
        assertEquals("claude-sonnet-5-5", config().getString("model"));
        // 0.2.1
        Path two = Files.createTempDirectory(dir, "v2");
        Files.write(two.resolve("config.yml"), bytes("migration/v2/config.yml"));
        for (String t : TEXT) Files.write(two.resolve(t), bytes("migration/v2/" + t));
        ConfigMigration.migrate(two, ConfigMigrationTest::res);
        assertEquals(4, YamlConfiguration.loadConfiguration(two.resolve("config.yml").toFile()).getInt("config-version"));
        assertFalse(Files.exists(two.resolve("config.yml.bak-v1")));
        assertTrue(Files.exists(two.resolve("config.yml.bak-v2")));
        assertTrue(Files.exists(two.resolve("config.yml.bak-v3")));
        assertArrayEquals(bytes("persona.md"), Files.readAllBytes(two.resolve("persona.md")));
    }

    @Test
    void theHaikuBlockSurvivesWhenModelAndPricingAreCustom() throws Exception {
        installV3();
        editConfig("model: \"claude-haiku-5-5\"", "model: \"my-model\"");
        migrate();
        String text = Files.readString(dir.resolve("config.yml"));
        assertTrue(text.contains("# model: \"claude-haiku-5-5\""), text);
        assertEquals("my-model", config().getString("model"));
    }

    @Test
    void theRealBundledKnowledgeDefaultIsUsedForReplaceAndAppend() throws Exception {
        String bundled = new String(bytes("knowledge.md"), StandardCharsets.UTF_8);
        assertTrue(bundled.lines().anyMatch(l -> l.strip().equals("## Neuere Versionen")));
        installV3(); // empty knowledge.md
        migrate();
        assertEquals(bundled, Files.readString(dir.resolve("knowledge.md")));

        Path other = Files.createTempDirectory(dir, "k");
        Files.write(other.resolve("config.yml"), bytes("migration/v3/config.yml"));
        for (String t : TEXT) Files.write(other.resolve(t), bytes("migration/v3/" + t));
        Files.writeString(other.resolve("knowledge.md"), "- eigenes\n");
        ConfigMigration.migrate(other, ConfigMigrationTest::res);
        assertEquals("- eigenes\n\n" + bundled.strip() + "\n", Files.readString(other.resolve("knowledge.md")));
    }

    @Test
    void anUnchangedV3RedirectsFileIsReplacedAndACustomOneKeptWithAWarning() throws Exception {
        installV3();
        ConfigMigration.Result r = migrate();
        assertArrayEquals(bytes("redirects.txt"), Files.readAllBytes(dir.resolve("redirects.txt")));
        assertFalse(Files.readString(dir.resolve("redirects.txt")).contains("hotline"));
        assertTrue(r.infos().contains("redirects.txt: replaced with the new default."), r.infos().toString());

        Path other = Files.createTempDirectory(dir, "r");
        Files.write(other.resolve("config.yml"), bytes("migration/v3/config.yml"));
        for (String t : TEXT) Files.write(other.resolve(t), bytes("migration/v3/" + t));
        Files.writeString(other.resolve("redirects.txt"), "frag {alias}\n");
        ConfigMigration.Result r2 = ConfigMigration.migrate(other, ConfigMigrationTest::res);
        assertEquals("frag {alias}\n", Files.readString(other.resolve("redirects.txt")));
        assertTrue(r2.warnings().stream().anyMatch(w -> w.startsWith("redirects.txt: the default changed")), r2.warnings().toString());
    }

    @Test
    void aV1ChainEndsWithTheNewRedirectsFile() throws Exception {
        migrate();
        assertArrayEquals(bytes("redirects.txt"), Files.readAllBytes(dir.resolve("redirects.txt")));
    }

    @Test
    void redirectsStayUnchangedInTheEarlierSteps() throws Exception {
        // 1 to 2 and 2 to 3 do not mention redirects.txt as replaced, only the 3 to 4 step does.
        ConfigMigration.Result r = migrate();
        long replaced = r.infos().stream().filter(i -> i.equals("redirects.txt: replaced with the new default.")).count();
        assertEquals(1, replaced);
        assertTrue(r.infos().stream().anyMatch(i -> i.startsWith("Unchanged:") && i.contains("redirects.txt")));
    }
}
