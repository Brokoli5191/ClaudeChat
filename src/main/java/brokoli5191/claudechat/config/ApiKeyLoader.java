package brokoli5191.claudechat.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;

/**
 * Resolves the Anthropic API key: environment variable first, then {@code api-key.txt} in the
 * plugin folder. The key is never part of toString, logs or exception messages.
 */
public final class ApiKeyLoader {

    public static final String ENV_VAR = "ANTHROPIC_API_KEY";
    public static final String FILE_NAME = "api-key.txt";

    /** First line of the file created on first start. Comment lines are never read as a key. */
    public static final String TEMPLATE_COMMENT =
            "# Hier den Anthropic-API-Key in eine eigene Zeile einfuegen, dann /claudechat reload ausfuehren.";

    private ApiKeyLoader() {}

    public enum Source {
        ENVIRONMENT,
        FILE
    }

    /** Result of a key lookup. Either a key with its source, or a human-readable reason. */
    public static final class Result {
        private final String key;
        private final Source source;
        private final String problem;

        private Result(String key, Source source, String problem) {
            this.key = key;
            this.source = source;
            this.problem = problem;
        }

        public boolean present() {
            return key != null;
        }

        /** The secret. Callers must never log it. */
        public Optional<String> key() {
            return Optional.ofNullable(key);
        }

        public Optional<Source> source() {
            return Optional.ofNullable(source);
        }

        /** Why no key is available, empty when a key was found. */
        public Optional<String> problem() {
            return Optional.ofNullable(problem);
        }

        @Override
        public String toString() {
            return present() ? "ApiKey[source=" + source + "]" : "ApiKey[missing]";
        }
    }

    /**
     * Creates {@code api-key.txt} with a single comment line when it does not exist yet. Never
     * touches an existing file. Returns true when the file was created.
     */
    public static boolean createTemplate(Path pluginFolder) throws IOException {
        Path file = pluginFolder.resolve(FILE_NAME);
        if (Files.exists(file)) return false;
        Files.createDirectories(pluginFolder);
        Files.writeString(file, TEMPLATE_COMMENT + System.lineSeparator(), StandardCharsets.UTF_8);
        return true;
    }

    /** The first line that is neither blank nor a {@code #} comment, trimmed, or null. */
    static String firstKeyLine(String content) {
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        for (String line : content.split("\\R")) {
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) continue;
            return t;
        }
        return null;
    }

    public static Result load(Function<String, String> env, Path pluginFolder) {
        String fromEnv = env.apply(ENV_VAR);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return new Result(fromEnv.trim(), Source.ENVIRONMENT, null);
        }
        Path file = pluginFolder.resolve(FILE_NAME);
        if (Files.isRegularFile(file)) {
            try {
                String content = firstKeyLine(Files.readString(file, StandardCharsets.UTF_8));
                if (content != null) {
                    return new Result(content, Source.FILE, null);
                }
                return new Result(
                        null, null, FILE_NAME + " contains no key and " + ENV_VAR + " is not set");
            } catch (IOException e) {
                return new Result(
                        null,
                        null,
                        "could not read " + FILE_NAME + " (" + e.getClass().getSimpleName() + ")");
            }
        }
        return new Result(
                null, null, "no API key: set " + ENV_VAR + " or create plugins/ClaudeChat/" + FILE_NAME);
    }
}
