package brokoli5191.claudechat;

import brokoli5191.claudechat.config.ApiKeyLoader;
import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.listener.ChatTriggerListener;
import brokoli5191.claudechat.listener.MsgInterceptListener;
import brokoli5191.claudechat.service.ChatService;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public final class ClaudeChatPlugin extends JavaPlugin {

    /** Bundled resources copied to the plugin folder on first start, never overwritten. */
    private static final List<String> RESOURCES =
            List.of("config.yml", "persona.md", "knowledge.md", "refusals.txt", "redirects.txt");

    private volatile PluginConfig pluginConfig;
    private volatile ApiKeyLoader.Result apiKey;

    @Override
    public void onEnable() {
        for (String name : RESOURCES) {
            if (!Files.exists(getDataFolder().toPath().resolve(name))) {
                saveResource(name, false);
            }
        }
        reloadAll();
        ChatService chat = new ChatService(this);
        getServer().getPluginManager().registerEvents(new ChatTriggerListener(this, chat), this);
        getServer().getPluginManager().registerEvents(new MsgInterceptListener(this, chat), this);
        getLogger().info("ClaudeChat " + getPluginMeta().getVersion() + " enabled.");
    }

    /** Re-reads config.yml and the API key. Later phases add the other files. */
    public void reloadAll() {
        reloadConfig();
        YamlConfiguration defaults = new YamlConfiguration();
        try (Reader r =
                new InputStreamReader(getResource("config.yml"), StandardCharsets.UTF_8)) {
            defaults.load(r);
        } catch (Exception e) {
            throw new IllegalStateException("bundled config.yml is unreadable", e);
        }
        pluginConfig = PluginConfig.from(getConfig(), defaults);

        apiKey = ApiKeyLoader.load(System::getenv, getDataFolder().toPath());
        if (apiKey.present()) {
            getLogger().info("API key loaded from " + apiKey.source().orElseThrow() + ".");
        } else {
            getLogger()
                    .severe(
                            "No Anthropic API key found. ClaudeChat stays active but will answer"
                                    + " with an offline notice. Set "
                                    + ApiKeyLoader.ENV_VAR
                                    + " or put the key into plugins/ClaudeChat/"
                                    + ApiKeyLoader.FILE_NAME
                                    + ".");
        }
    }

    public PluginConfig pluginConfig() {
        return pluginConfig;
    }

    public ApiKeyLoader.Result apiKey() {
        return apiKey;
    }
}
