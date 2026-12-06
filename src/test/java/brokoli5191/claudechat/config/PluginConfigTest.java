package brokoli5191.claudechat.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class PluginConfigTest {

    private static YamlConfiguration bundled() throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        try (var r =
                new InputStreamReader(
                        PluginConfigTest.class.getResourceAsStream("/config.yml"),
                        StandardCharsets.UTF_8)) {
            y.load(r);
        }
        return y;
    }

    @Test
    void bundledDefaultsMatchSpec() throws Exception {
        var y = bundled();
        PluginConfig c = PluginConfig.from(y, y);
        assertEquals("claude-sonnet-5-5", c.model());
        assertEquals(1024, c.maxTokens());
        assertEquals("https://api.anthropic.com", c.api().baseUrl());
        assertEquals("low", c.api().effort());
        assertEquals(java.util.List.of("msg", "tell", "w"), c.triggers().msgAliases());
        assertEquals(2, c.output().maxLines());
        assertEquals(0.10, c.mood().refuseChance());
        assertEquals(0.05, c.mood().derailChance());
        assertEquals(10, c.mood().refuseCooldownMinutes());
        assertEquals(0.10, c.redirect().chance());
        assertEquals(60, c.conversation().windowSeconds());
        assertEquals(8, c.conversation().maxTurns());
        assertEquals(0.04, c.humanize().typoChance());
        assertFalse(c.events().joinQuit());
        assertFalse(c.events().sleep());
        assertTrue(c.events().deaths());
        assertTrue(c.events().advancements());
        assertEquals("_Sanax", c.redirect().targets().get(0).player());
        assertEquals(0.8, c.redirect().targets().get(0).aliases().get("joe"));
        assertEquals(7, c.roleBreakPatterns().size());
        assertEquals("Europe/Vienna", c.limits().budgetTimezone());
        assertTrue(c.pricing().complete());
        assertEquals(5, c.messages().typing().size());
        assertEquals("Verwendung: /msg Claude <Nachricht>", c.messages().msgUsage());
        assertTrue(c.messages().budgetAdmin().contains("{spent}"));
        assertTrue(c.messages().budgetAdmin().contains("{limit}"));
        assertTrue(c.systemPrompt().contains("{server_version}"));
        assertTrue(c.systemPrompt().contains("Boundaries:"));
    }

    private static String golden() throws Exception {
        try (var in = PluginConfigTest.class.getResourceAsStream("/kernprompt.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void systemPromptEqualsTheGoldenText() throws Exception {
        var y = bundled();
        // As parsed from the YAML block scalar, a trailing newline difference does not matter.
        assertEquals(golden().stripTrailing(), PluginConfig.from(y, y).systemPrompt().stripTrailing());
        assertEquals(golden().stripTrailing(), y.getString("system-prompt").stripTrailing());
    }

    @Test
    void systemPromptUsesTheServerVersionPlaceholderOfTheBuilder() throws Exception {
        var y = bundled();
        String built =
                brokoli5191.claudechat.service.PromptBuilder.buildSystem(
                        PluginConfig.from(y, y).systemPrompt(), "26.3", "P", "K");
        assertFalse(built.contains("{server_version}"));
        assertTrue(built.contains("running version 26.3."));
    }

    @Test
    void specSection51ContainsTheGoldenTextVerbatim() throws Exception {
        String spec = java.nio.file.Files.readString(java.nio.file.Path.of("docs/SPEC.md"));
        assertTrue(spec.contains(golden().strip()));
    }

    @Test
    void removedKeysAreGoneFromTheBundledConfig() throws Exception {
        var y = bundled();
        assertFalse(y.contains("mood.sulk-timeout-minutes"));
        assertFalse(y.contains("mood.force-yield-after"));
        String raw;
        try (var in = PluginConfigTest.class.getResourceAsStream("/config.yml")) {
            raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String gone : new String[] {"sulk", "force-yield", "yield", "PLEAD", "FORCED_YIELD"}) {
            assertFalse(raw.contains(gone), gone);
        }
        assertTrue(y.contains("conversation.window-seconds"));
        assertTrue(y.contains("conversation.max-turns"));
    }

    @Test
    void missingKeysFallBackToDefaults() throws Exception {
        var user = new YamlConfiguration();
        user.set("model", "other-model");
        PluginConfig c = PluginConfig.from(user, bundled());
        assertEquals("other-model", c.model());
        assertEquals(1024, c.maxTokens());
    }

    @Test
    void nullPriceStaysNull() throws Exception {
        var user = bundled();
        user.set("pricing.output-per-mtok", null);
        var c = PluginConfig.from(user, bundled());
        // Spec 11: a null price in the user file is unknown, it does not fall back to the bundled one.
        assertNull(c.pricing().outputPerMtok());
        assertFalse(c.pricing().complete());
        user.set("pricing.output-per-mtok", "n/a");
        c = PluginConfig.from(user, bundled());
        assertNull(c.pricing().outputPerMtok());
        assertFalse(c.pricing().complete());
    }

    @Test
    void missingPriceKeyFailsClosed() throws Exception {
        var user = bundled();
        user.set("pricing.web-search-per-1000", null);
        user.set("pricing", null);
        var c = PluginConfig.from(user, bundled());
        assertNull(c.pricing().inputPerMtok());
        assertNull(c.pricing().webSearchPer1000());
        assertFalse(c.pricing().complete());
    }

    @Test
    void bundledFileAsUserFileIsComplete() throws Exception {
        assertTrue(PluginConfig.from(bundled(), bundled()).pricing().complete());
    }
}
