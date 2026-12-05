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

    public static Result load(Function<String, String> env, Path pluginFolder) {
        String fromEnv = env.apply(ENV_VAR);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return new Result(fromEnv.trim(), Source.ENVIRONMENT, null);
        }
        Path file = pluginFolder.resolve(FILE_NAME);
        if (Files.isRegularFile(file)) {
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8).trim();
                if (!content.isEmpty()) {
                    return new Result(content, Source.FILE, null);
                }
                return new Result(null, null, FILE_NAME + " is empty and " + ENV_VAR + " is not set");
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
