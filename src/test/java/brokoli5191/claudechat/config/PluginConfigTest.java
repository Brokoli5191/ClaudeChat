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
        assertEquals("claude-haiku-5-5", c.model());
        assertEquals(1024, c.maxTokens());
        assertEquals("https://api.anthropic.com", c.api().baseUrl());
        assertEquals("low", c.api().effort());
        assertEquals(java.util.List.of("msg", "tell", "w"), c.triggers().msgAliases());
        assertEquals(3, c.output().maxLines());
        assertEquals(0.15, c.mood().refuseChance());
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
