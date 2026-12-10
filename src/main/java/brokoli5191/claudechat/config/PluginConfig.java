package brokoli5191.claudechat.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/** Immutable snapshot of config.yml, rebuilt on load and reload. */
public record PluginConfig(
        String botName,
        String model,
        int maxTokens,
        int httpTimeoutSeconds,
        Api api,
        Triggers triggers,
        ChatFormat chatFormat,
        Output output,
        Mood mood,
        Conversation conversation,
        Redirect redirect,
        Events events,
        List<String> roleBreakPatterns,
        Humanize humanize,
        WebSearch webSearch,
        Memory memory,
        PublicContext publicContext,
        Limits limits,
        Pricing pricing,
        Lock lock,
        int requestLogDays,
        String systemPrompt,
        Messages messages) {

    public record Api(String baseUrl, String effort) {}

    public record Triggers(
            boolean chatWord,
            boolean msgCommand,
            List<String> msgAliases,
            List<String> replyAliases,
            int replyWindowMinutes) {}

    public record ChatFormat(String publicFormat, String whisperIncoming, String whisperOutgoing) {}

    public record Output(
            int maxLines,
            int maxLineChars,
            int lineDelayMsBase,
            int lineDelayMsPerChar,
            int lineDelayMsMax) {}

    public record Mood(
            boolean enabled,
            double refuseChance,
            double derailChance,
            int refuseCooldownMinutes) {}

    public record Conversation(int windowSeconds, int maxTurns) {}

    public record RedirectTarget(String player, Map<String, Double> aliases) {}

    public record Redirect(double chance, List<RedirectTarget> targets) {}

    public record Events(
            int lines,
            int maxAgeMinutes,
            boolean deaths,
            boolean advancements,
            boolean joinQuit,
            boolean sleep) {}

    public record Humanize(
            boolean enabled,
            double lowercaseChance,
            double stripFinalPeriodChance,
            double typoChance,
            double stripTrailingLolChance) {}

    public record WebSearch(boolean enabled, int maxUses) {}

    public record Memory(int privatePairs, int retentionDays) {}

    public record PublicContext(int lines, int maxAgeMinutes) {}

    public record Limits(
            int cooldownSeconds, int maxConcurrent, double dailyBudgetUsd, String budgetTimezone) {}

    /** Prices in USD. A null price means "unknown": budget checks then fail closed. */
    public record Pricing(
            Double inputPerMtok,
            Double outputPerMtok,
            Double cacheReadPerMtok,
            Double cacheWritePerMtok,
            Double webSearchPer1000) {

        public boolean complete() {
            return inputPerMtok != null
                    && outputPerMtok != null
                    && cacheReadPerMtok != null
                    && cacheWritePerMtok != null
                    && webSearchPer1000 != null;
        }
    }

    public record Lock(List<String> exemptGroups) {}

    public record Messages(
            List<String> typing,
            String offline,
            String busy,
            String cooldown,
            String budget,
            String error,
            String blocked,
            String locked,
            String msgUsage,
            String budgetAdmin) {}

    /**
     * Builds a config from a loaded section. Missing keys fall back to {@code defaults} (the
     * bundled config.yml), so a user file that predates a new option still works.
     */
    public static PluginConfig from(ConfigurationSection cfg, ConfigurationSection defaults) {
        return new Reader(cfg, defaults).build();
    }

    /** Reads values with default fallback. */
    private static final class Reader {
        private final ConfigurationSection cfg;
        private final ConfigurationSection def;

        Reader(ConfigurationSection cfg, ConfigurationSection def) {
            this.cfg = cfg;
            this.def = def;
        }

        String str(String path) {
            return cfg.getString(path, def.getString(path, ""));
        }

        int integer(String path) {
            return cfg.getInt(path, def.getInt(path));
        }

        double dbl(String path) {
            return cfg.getDouble(path, def.getDouble(path));
        }

        boolean bool(String path) {
            return cfg.getBoolean(path, def.getBoolean(path));
        }

        List<String> strings(String path) {
            List<String> l = cfg.isList(path) ? cfg.getStringList(path) : def.getStringList(path);
            return List.copyOf(l);
        }

        Double price(String path) {
            // No fallback to the bundled default: a price that is missing or null in the user's
            // file is unknown and the plugin fails closed (spec 11).
            return cfg.get(path) instanceof Number n ? n.doubleValue() : null;
        }

        List<RedirectTarget> targets() {
            List<Map<?, ?>> raw =
                    cfg.isList("redirect.targets")
                            ? cfg.getMapList("redirect.targets")
                            : def.getMapList("redirect.targets");
            List<RedirectTarget> out = new ArrayList<>();
            for (Map<?, ?> m : raw) {
                Object player = m.get("player");
                if (player == null) continue;
                Map<String, Double> aliases = new LinkedHashMap<>();
                if (m.get("aliases") instanceof Map<?, ?> am) {
                    am.forEach(
                            (k, v) -> {
                                if (v instanceof Number n) aliases.put(String.valueOf(k), n.doubleValue());
                            });
                }
                out.add(new RedirectTarget(String.valueOf(player), Map.copyOf(aliases)));
            }
            return List.copyOf(out);
        }

        PluginConfig build() {
            return new PluginConfig(
                    str("bot-name"),
                    str("model"),
                    integer("max-tokens"),
                    integer("http-timeout-seconds"),
                    new Api(str("api.base-url"), str("api.effort")),
                    new Triggers(
                            bool("triggers.chat-word"),
                            bool("triggers.msg-command"),
                            strings("triggers.msg-aliases"),
                            strings("triggers.reply-aliases"),
                            integer("triggers.reply-window-minutes")),
                    new ChatFormat(
                            str("chat-format.public"),
                            str("chat-format.whisper-incoming"),
                            str("chat-format.whisper-outgoing")),
                    new Output(
                            integer("output.max-lines"),
                            integer("output.max-line-chars"),
                            integer("output.line-delay-ms-base"),
                            integer("output.line-delay-ms-per-char"),
                            integer("output.line-delay-ms-max")),
                    new Mood(
                            bool("mood.enabled"),
                            dbl("mood.refuse-chance"),
                            dbl("mood.derail-chance"),
                            integer("mood.refuse-cooldown-minutes")),
                    new Conversation(
                            integer("conversation.window-seconds"), integer("conversation.max-turns")),
                    new Redirect(dbl("redirect.chance"), targets()),
                    new Events(
                            integer("events.lines"),
                            integer("events.max-age-minutes"),
                            bool("events.deaths"),
                            bool("events.advancements"),
                            bool("events.join-quit"),
                            bool("events.sleep")),
                    strings("role-break.patterns"),
                    new Humanize(
                            bool("humanize.enabled"),
                            dbl("humanize.lowercase-chance"),
                            dbl("humanize.strip-final-period-chance"),
                            dbl("humanize.typo-chance"),
                            dbl("humanize.strip-trailing-lol-chance")),
                    new WebSearch(bool("web-search.enabled"), integer("web-search.max-uses")),
                    new Memory(integer("memory.private-pairs"), integer("memory.retention-days")),
                    new PublicContext(
                            integer("public-context.lines"), integer("public-context.max-age-minutes")),
                    new Limits(
                            integer("limits.cooldown-seconds"),
                            integer("limits.max-concurrent"),
                            dbl("limits.daily-budget-usd"),
                            str("limits.budget-timezone")),
                    new Pricing(
                            price("pricing.input-per-mtok"),
                            price("pricing.output-per-mtok"),
                            price("pricing.cache-read-per-mtok"),
                            price("pricing.cache-write-per-mtok"),
                            price("pricing.web-search-per-1000")),
                    new Lock(strings("lock.exempt-groups")),
                    integer("request-log-days"),
                    str("system-prompt"),
                    new Messages(
                            strings("messages.typing"),
                            str("messages.offline"),
                            str("messages.busy"),
                            str("messages.cooldown"),
                            str("messages.budget"),
                            str("messages.error"),
                            str("messages.blocked"),
                            str("messages.locked"),
                            str("messages.msg-usage"),
                            str("messages.budget-admin")));
        }
    }
}
