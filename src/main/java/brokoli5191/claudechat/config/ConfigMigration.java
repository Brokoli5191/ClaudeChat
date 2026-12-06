package brokoli5191.claudechat.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Upgrades the files of an older plugin folder (spec 11, "Upgrade"). {@code saveResource} never
 * overwrites, so without this a server updating from 0.1.x would keep the old defaults. The
 * config.yml carries {@code config-version}; a file without the key is version 1. Every step
 * (1 to 2, later 2 to 3, ...) is its own small unit and the loop runs until the current version,
 * so the migration is idempotent: a second run finds the current version and does nothing. Only
 * file I/O, safe on any thread.
 */
public final class ConfigMigration {

    /** The config-version of the bundled config.yml. */
    public static final int CURRENT = 4;

    /** What a run did: info lines (the summary) and warnings. Both empty when nothing ran. */
    public record Result(List<String> infos, List<String> warnings) {
        public static Result none() {
            return new Result(List.of(), List.of());
        }
    }

    /** One migration step from version {@code n} to {@code n + 1}. */
    @FunctionalInterface
    interface Step {
        Result run(Path dir, Function<String, InputStream> resources) throws IOException;
    }

    /** Index {@code i} migrates from version {@code i + 1}. */
    private static final List<Step> STEPS =
            List.of(ConfigMigration::v1ToV2, ConfigMigration::v2ToV3, ConfigMigration::v3ToV4);

    private static final List<String> TEXT_FILES =
            List.of("persona.md", "knowledge.md", "refusals.txt", "redirects.txt");

    private ConfigMigration() {}

    /**
     * Migrates config.yml and the bundled text files in {@code dir} up to {@link #CURRENT}.
     * Missing or unreadable config.yml (or one from a newer version) is left alone.
     *
     * @param resources bundled resources by name, for example {@code plugin::getResource}
     * @throws IllegalStateException when a step fails, nothing is then marked as migrated
     */
    public static Result migrate(Path dir, Function<String, InputStream> resources) {
        Path file = dir.resolve("config.yml");
        if (!Files.isRegularFile(file)) return Result.none();
        List<String> infos = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        try {
            int version = versionOf(file);
            while (version >= 1 && version < CURRENT) {
                Result r = STEPS.get(version - 1).run(dir, resources);
                infos.addAll(r.infos());
                warnings.addAll(r.warnings());
                version++;
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("config migration failed: " + e, e);
        }
        // A customised text file is met by every step that changed its default: warn once. The
        // step to version 4 replaces persona.md in any case (old version backed up), so an
        // earlier "your own version was kept" warning about it would be wrong by then.
        boolean replacedPersona = infos.stream().anyMatch(i -> i.startsWith("persona.md was customized"));
        return new Result(
                infos,
                warnings.stream()
                        .distinct()
                        .filter(w -> !(replacedPersona && w.startsWith("persona.md: ")))
                        .toList());
    }

    /** The file's config-version, 1 when absent, or 0 when the file cannot be parsed. */
    private static int versionOf(Path file) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        try {
            y.load(file.toFile());
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            return 0; // the normal load reports it
        }
        return y.getInt("config-version", 1);
    }

    // ---- step 1 to 2 ----------------------------------------------------------------------

    private static Result v1ToV2(Path dir, Function<String, InputStream> resources)
            throws IOException {
        return upgrade(dir, resources, 1, "migration/v1/", "migration/v2/", Rules.STANDARD);
    }

    // ---- step 2 to 3 ----------------------------------------------------------------------

    /** The target is the 0.3.0 default (migration/v3), so an older install passes every step. */
    private static Result v2ToV3(Path dir, Function<String, InputStream> resources)
            throws IOException {
        return upgrade(dir, resources, 2, "migration/v2/", "migration/v3/", Rules.STANDARD);
    }

    // ---- step 3 to 4 ----------------------------------------------------------------------

    /** The target is the bundled default (empty prefix), with the 0.4.0 rules (see {@link #V4}). */
    private static Result v3ToV4(Path dir, Function<String, InputStream> resources)
            throws IOException {
        return upgrade(dir, resources, 3, "migration/v3/", "", V4);
    }

    /** Heading of the knowledge.md block that 0.4.0 adds. */
    static final String KNOWLEDGE_MARKER = "## Neuere Versionen";

    /** Model and prices change together, and only while all of them are still the old defaults. */
    private static final List<String> MODEL_AND_PRICING =
            List.of(
                    "model",
                    "pricing.input-per-mtok",
                    "pricing.output-per-mtok",
                    "pricing.cache-read-per-mtok",
                    "pricing.cache-write-per-mtok",
                    "pricing.web-search-per-1000");

    /**
     * Hooks for the rules of one step, on top of the generic overlay. {@code config} runs after
     * the overlay and may correct {@code out} and the report lists; {@code text} may handle a text
     * file itself (true) instead of the generic "replace if unchanged, else warn".
     */
    private record Rules(ConfigHook config, TextHook text) {
        static final Rules STANDARD = new Rules(null, null);
    }

    @FunctionalInterface
    private interface ConfigHook {
        void apply(Ctx ctx);
    }

    @FunctionalInterface
    private interface TextHook {
        boolean apply(
                Path dir, String name, byte[] mine, byte[] old, byte[] now, List<String> infos)
                throws IOException;
    }

    /** What a config hook sees. {@code reset} and {@code kept} are the report lists. */
    private record Ctx(
            YamlConfiguration user,
            YamlConfiguration oldDef,
            YamlConfiguration newDef,
            YamlConfiguration out,
            List<String> reset,
            List<String> kept,
            List<String> notes,
            String backupName) {}

    private static final Rules V4 = new Rules(ConfigMigration::v4Config, ConfigMigration::v4Text);

    /**
     * 0.4.0: model and pricing are replaced as a unit, only if model and all five prices still equal
     * the old (Haiku) defaults, compared numerically. The system prompt is always replaced; a
     * customised one stays readable in the config backup.
     */
    private static void v4Config(Ctx c) {
        boolean unit = true;
        boolean any = false;
        for (String key : MODEL_AND_PRICING) {
            if (!c.user().contains(key)) continue;
            any = true;
            if (!sameValue(c.user().get(key), c.oldDef().get(key))) unit = false;
        }
        if (any && unit) {
            c.notes().add("model and pricing were the Haiku defaults, set to the Sonnet 5.5 defaults.");
        } else if (any) {
            c.notes()
                    .add(
                            "model or pricing differ from the Haiku defaults, both kept as they are"
                                    + " (the new default is "
                                    + c.newDef().getString("model")
                                    + ").");
            for (String key : MODEL_AND_PRICING) {
                if (!c.user().contains(key)) continue;
                c.out().set(key, c.user().get(key));
                c.reset().remove(key);
                if (!Objects.equals(c.user().get(key), c.newDef().get(key)) && !c.kept().contains(key)) {
                    c.kept().add(key);
                }
            }
        }
        String prompt = c.user().getString("system-prompt");
        if (prompt != null) {
            c.out().set("system-prompt", c.newDef().get("system-prompt"));
            c.kept().remove("system-prompt");
            if (!Objects.equals(prompt, c.oldDef().getString("system-prompt"))) {
                if (!prompt.equals(c.newDef().getString("system-prompt"))) c.reset().add("system-prompt");
                c.notes()
                        .add(
                                "system-prompt was customized, replaced, old version in "
                                        + c.backupName());
            }
        }
    }

    /** Numbers compare by value (0.10 equals 0.1), everything else with equals. */
    private static boolean sameValue(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return Double.compare(x.doubleValue(), y.doubleValue()) == 0;
        }
        return Objects.equals(a, b);
    }

    /** persona.md is always replaced (backup first), knowledge.md gets the new block appended. */
    private static boolean v4Text(
            Path dir, String name, byte[] mine, byte[] old, byte[] now, List<String> infos)
            throws IOException {
        Path target = dir.resolve(name);
        if (name.equals("persona.md")) {
            if (Arrays.equals(mine, now)) return false;
            if (Arrays.equals(mine, old)) {
                Files.write(target, now);
                infos.add(name + ": replaced with the new default.");
                return true;
            }
            Path bak = dir.resolve("persona.md.bak-v3");
            for (int i = 2; Files.exists(bak); i++) bak = dir.resolve("persona.md.bak-v3." + i);
            Files.write(bak, mine);
            Files.write(target, now);
            infos.add(
                    "persona.md was customized, replaced, old version in " + bak.getFileName());
            return true;
        }
        if (name.equals("knowledge.md")) {
            String block = new String(now, StandardCharsets.UTF_8);
            if (block.isBlank() || Arrays.equals(mine, now)) return false;
            if (Arrays.equals(mine, old)) {
                Files.write(target, now);
                infos.add(name + ": replaced with the new default.");
                return true;
            }
            String text = new String(mine, StandardCharsets.UTF_8);
            boolean has =
                    text.lines().anyMatch(l -> l.strip().equals(KNOWLEDGE_MARKER));
            if (has) {
                infos.add(name + ": already has \"" + KNOWLEDGE_MARKER + "\", left as it is.");
                return true;
            }
            String head = text.stripTrailing();
            String merged =
                    (head.isEmpty() ? "" : head + "\n\n") + block.strip() + "\n";
            Files.writeString(target, merged, StandardCharsets.UTF_8);
            infos.add(name + ": your own text was kept, the new default block was appended at the end.");
            return true;
        }
        return false;
    }

    /**
     * One step from version {@code from} to {@code from + 1}. {@code oldPrefix} and
     * {@code newPrefix} are the resource folders that hold the defaults of the two versions (an
     * empty {@code newPrefix} is the bundled default).
     */
    private static Result upgrade(
            Path dir,
            Function<String, InputStream> resources,
            int from,
            String oldPrefix,
            String newPrefix,
            Rules rules)
            throws IOException {
        int to = from + 1;
        Path file = dir.resolve("config.yml");
        Path backup = dir.resolve("config.yml.bak-v" + from);
        if (!Files.exists(backup)) Files.copy(file, backup);

        YamlConfiguration user = YamlConfiguration.loadConfiguration(file.toFile());
        YamlConfiguration oldDef = yaml(resources, oldPrefix + "config.yml");
        YamlConfiguration newDef = yaml(resources, newPrefix + "config.yml");
        // Start from the new default so its comments and layout stay, then overlay.
        YamlConfiguration out = yaml(resources, newPrefix + "config.yml");

        List<String> reset = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        for (String key : user.getKeys(true)) {
            if (user.isConfigurationSection(key) || key.equals("config-version")) continue;
            Object value = user.get(key);
            boolean inOld = oldDef.contains(key) && !oldDef.isConfigurationSection(key);
            boolean inNew = newDef.contains(key) && !newDef.isConfigurationSection(key);
            if (inOld && !inNew) {
                removed.add(key);
            } else if (inOld && Objects.equals(value, oldDef.get(key))) {
                // The user never changed it: the new default applies.
                if (!Objects.equals(value, newDef.get(key))) reset.add(key);
            } else {
                // Changed by the user, or a key we do not know: keep it.
                out.set(key, value);
                if (!inNew || !Objects.equals(value, newDef.get(key))) kept.add(key);
            }
        }
        for (String key : newDef.getKeys(true)) {
            if (newDef.isConfigurationSection(key) || key.equals("config-version")) continue;
            if (!user.contains(key) && !oldDef.contains(key)) added.add(key);
        }
        List<String> notes = new ArrayList<>();
        if (rules.config() != null) {
            rules.config()
                    .apply(
                            new Ctx(
                                    user,
                                    oldDef,
                                    newDef,
                                    out,
                                    reset,
                                    kept,
                                    notes,
                                    backup.getFileName().toString()));
        }
        out.set("config-version", to);
        Path tmp = dir.resolve("config.yml.tmp");
        Files.writeString(tmp, out.saveToString(), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);

        List<String> infos = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        infos.add(
                "Upgraded config.yml from version "
                        + from
                        + " to "
                        + to
                        + " (backup: "
                        + backup.getFileName()
                        + ").");
        infos.add("Set to the new defaults: " + list(reset));
        infos.add("Removed: " + list(removed));
        infos.add("Added: " + list(added));
        infos.add("Kept your own values: " + list(kept));
        infos.addAll(notes);

        List<String> unchanged = new ArrayList<>();
        for (String name : TEXT_FILES) {
            Path target = dir.resolve(name);
            if (!Files.isRegularFile(target)) continue; // the normal copy logic creates it
            byte[] mine = Files.readAllBytes(target);
            byte[] old = bytes(resources, oldPrefix + name);
            byte[] now = bytes(resources, newPrefix + name);
            if (rules.text() != null && rules.text().apply(dir, name, mine, old, now, infos)) continue;
            if (Arrays.equals(now, old) || Arrays.equals(mine, now)) {
                unchanged.add(name);
            } else if (Arrays.equals(mine, old)) {
                Files.write(target, now);
                infos.add(name + ": replaced with the new default.");
            } else {
                warnings.add(
                        name
                                + ": the default changed in this version, but your own version was kept."
                                + " Compare it with the bundled "
                                + name
                                + " if you want the new text.");
            }
        }
        if (!unchanged.isEmpty()) infos.add("Unchanged: " + String.join(", ", unchanged));
        return new Result(infos, warnings);
    }

    private static String list(List<String> keys) {
        return keys.isEmpty() ? "none" : String.join(", ", keys);
    }

    private static byte[] bytes(Function<String, InputStream> resources, String name)
            throws IOException {
        try (InputStream in = resources.apply(name)) {
            if (in == null) throw new IOException("missing bundled resource " + name);
            return in.readAllBytes();
        }
    }

    private static YamlConfiguration yaml(Function<String, InputStream> resources, String name)
            throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        try (InputStream in = resources.apply(name)) {
            if (in == null) throw new IOException("missing bundled resource " + name);
            y.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            throw new IOException("bundled " + name + " is invalid: " + e.getMessage(), e);
        }
        return y;
    }
}
