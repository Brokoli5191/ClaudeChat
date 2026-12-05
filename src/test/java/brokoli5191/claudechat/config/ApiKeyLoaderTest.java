package brokoli5191.claudechat.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApiKeyLoaderTest {

    @TempDir Path dir;

    @Test
    void environmentWinsOverFile() throws Exception {
        Files.writeString(dir.resolve("api-key.txt"), "from-file");
        var r = ApiKeyLoader.load(Map.of("ANTHROPIC_API_KEY", " from-env ")::get, dir);
        assertEquals("from-env", r.key().orElseThrow());
        assertEquals(ApiKeyLoader.Source.ENVIRONMENT, r.source().orElseThrow());
    }

    @Test
    void fileIsTrimmedFallback() throws Exception {
        Files.writeString(dir.resolve("api-key.txt"), "  sk-test \n");
        var r = ApiKeyLoader.load(k -> null, dir);
        assertEquals("sk-test", r.key().orElseThrow());
        assertEquals(ApiKeyLoader.Source.FILE, r.source().orElseThrow());
    }

    @Test
    void blankEnvFallsThroughToFile() throws Exception {
        Files.writeString(dir.resolve("api-key.txt"), "sk-file");
        var r = ApiKeyLoader.load(k -> "   ", dir);
        assertEquals("sk-file", r.key().orElseThrow());
    }

    @Test
    void missingKeyReportsReason() {
        var r = ApiKeyLoader.load(k -> null, dir);
        assertFalse(r.present());
        assertTrue(r.problem().orElseThrow().contains("ANTHROPIC_API_KEY"));
    }

    @Test
    void emptyFileIsMissing() throws Exception {
        Files.writeString(dir.resolve("api-key.txt"), "\n");
        var r = ApiKeyLoader.load(k -> null, dir);
        assertFalse(r.present());
    }

    @Test
    void toStringNeverContainsKey() throws Exception {
        var r = ApiKeyLoader.load(Map.of("ANTHROPIC_API_KEY", "sk-secret")::get, dir);
        assertFalse(r.toString().contains("sk-secret"));
    }

    @Test
    void templateHasOnlyACommentAndIsNeverAKey() throws Exception {
        assertTrue(ApiKeyLoader.createTemplate(dir));
        String content = Files.readString(dir.resolve("api-key.txt"));
        assertTrue(content.startsWith("#"));
        assertEquals(1, content.strip().lines().count());
        var r = ApiKeyLoader.load(k -> null, dir);
        assertFalse(r.present());
        assertTrue(r.problem().orElseThrow().contains("contains no key"));
    }

    @Test
    void templateNeverOverwritesAnExistingFile() throws Exception {
        Files.writeString(dir.resolve("api-key.txt"), "sk-mine\n");
        assertFalse(ApiKeyLoader.createTemplate(dir));
        assertEquals("sk-mine\n", Files.readString(dir.resolve("api-key.txt")));
    }

    @Test
    void keyBelowTheCommentIsRead() throws Exception {
        ApiKeyLoader.createTemplate(dir);
        Files.writeString(
                dir.resolve("api-key.txt"),
                ApiKeyLoader.TEMPLATE_COMMENT + "\r\n\r\n  sk-new  \r\n# another comment\r\n");
        assertEquals("sk-new", ApiKeyLoader.load(k -> null, dir).key().orElseThrow());
    }

    @Test
    void byteOrderMarkBeforeACommentIsIgnored() throws Exception {
        Files.writeString(dir.resolve("api-key.txt"), "\uFEFF# comment\n");
        assertFalse(ApiKeyLoader.load(k -> null, dir).present());
        Files.writeString(dir.resolve("api-key.txt"), "\uFEFFsk-bom\n");
        assertEquals("sk-bom", ApiKeyLoader.load(k -> null, dir).key().orElseThrow());
    }
}
