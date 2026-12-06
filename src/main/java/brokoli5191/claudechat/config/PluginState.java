package brokoli5191.claudechat.config;

import brokoli5191.claudechat.mood.LinePool;
import brokoli5191.claudechat.service.PromptBuilder;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Everything {@code /claudechat reload} re-reads, as one immutable snapshot (spec 8 and 10):
 * config, system prompt, both line pools and the API key. {@link #load} only does file I/O and
 * touches no shared state, so it may run on any thread. The plugin swaps the finished snapshot in
 * on the main thread.
 */
public record PluginState(
        PluginConfig config,
        String systemPrompt,
        LinePool refusals,
        LinePool redirects,
        ApiKeyLoader.Result apiKey) {

    /**
     * A snapshot plus the warnings and info lines (the upgrade summary) collected while reading,
     * to be logged by the caller.
     */
    public record Loaded(PluginState state, List<String> warnings, List<String> infos) {}

    /**
     * Reads all files from {@code dir}.
     *
     * @param strict when true an unreadable or malformed config.yml throws instead of falling back
     *     to the bundled defaults (reload keeps the old state on failure)
     * @throws IllegalStateException when strict and the config cannot be read or built
     */
    public static Loaded load(
            Path dir,
            Function<String, InputStream> resources,
            Function<String, String> env,
            String minecraftVersion,
            boolean strict) {
        List<String> warnings = new ArrayList<>();
        List<String> infos = new ArrayList<>();

        // Upgrade files of an older version first, so everything below reads the new state.
        try {
            ConfigMigration.Result migrated = ConfigMigration.migrate(dir, resources);
            infos.addAll(migrated.infos());
            warnings.addAll(migrated.warnings());
        } catch (IllegalStateException e) {
            if (strict) throw e;
            warnings.add(e.getMessage() + ". Using the files as they are.");
        }

        YamlConfiguration defaults = new YamlConfiguration();
        try (InputStream in = resources.apply("config.yml");
                Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            defaults.load(r);
        } catch (IOException | InvalidConfigurationException | RuntimeException e) {
            throw new IllegalStateException("bundled config.yml is unreadable", e);
        }

        YamlConfiguration user = new YamlConfiguration();
        Path configFile = dir.resolve("config.yml");
        if (Files.isRegularFile(configFile)) {
            try {
                user.loadFromString(Files.readString(configFile, StandardCharsets.UTF_8));
            } catch (IOException | InvalidConfigurationException e) {
                if (strict) {
                    throw new IllegalStateException("config.yml is invalid: " + e.getMessage(), e);
                }
                warnings.add("config.yml is invalid (" + e.getMessage() + "). Using the defaults.");
                user = new YamlConfiguration();
            }
        } else {
            warnings.add("config.yml is missing. Using the defaults.");
        }
        PluginConfig config = PluginConfig.from(user, defaults);

        String persona = readText(dir.resolve("persona.md"), warnings);
        String knowledge = readText(dir.resolve("knowledge.md"), warnings);
        int bytes =
                persona.getBytes(StandardCharsets.UTF_8).length
                        + knowledge.getBytes(StandardCharsets.UTF_8).length;
        if (bytes >= PromptBuilder.SIZE_WARNING_BYTES) {
            warnings.add(
                    "persona.md and knowledge.md together are "
                            + bytes / 1024
                            + " KB. Large prompts cost more per request.");
        }
        String system =
                PromptBuilder.buildSystem(config.systemPrompt(), minecraftVersion, persona, knowledge);

        LinePool refusals = pool(dir.resolve("refusals.txt"), warnings);
        LinePool redirects = pool(dir.resolve("redirects.txt"), warnings);
        ApiKeyLoader.Result key = ApiKeyLoader.load(env, dir);
        return new Loaded(
                new PluginState(config, system, refusals, redirects, key), warnings, infos);
    }

    private static LinePool pool(Path file, List<String> warnings) {
        try {
            return LinePool.load(file, new Random());
        } catch (IOException e) {
            warnings.add("Could not read " + file.getFileName() + ": " + e.getMessage());
            return new LinePool(List.of(), new Random());
        }
    }

    private static String readText(Path file, List<String> warnings) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            warnings.add("Could not read " + file.getFileName() + ": " + e.getMessage());
            return "";
        }
    }
}
