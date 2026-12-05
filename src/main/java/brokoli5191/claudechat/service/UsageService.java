package brokoli5191.claudechat.service;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.UsageRecord;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Token usage, cost calculation and the daily budget (spec 7, 8 and 11). The day rolls over at
 * midnight in the configured time zone. With incomplete pricing the cost is unknown, so the budget
 * fails closed and every request is blocked.
 */
public final class UsageService {

    /** Persists daily totals. Calls must not block the caller. */
    public interface Store {
        void add(String day, UsageRecord usage, double costUsd);
    }

    private static final String FALLBACK_ZONE = "Europe/Vienna";

    private final Supplier<PluginConfig.Limits> limits;
    private final Supplier<PluginConfig.Pricing> pricing;
    private final Clock clock;
    private final Consumer<String> warn;
    private final Store store;

    private LocalDate day;
    private double spent;
    private boolean adminNotified;
    private boolean pricingWarned;
    private boolean zoneWarned;

    public UsageService(
            Supplier<PluginConfig.Limits> limits,
            Supplier<PluginConfig.Pricing> pricing,
            Clock clock,
            Consumer<String> warn,
            Store store) {
        this.limits = limits;
        this.pricing = pricing;
        this.clock = clock;
        this.warn = warn;
        this.store = store;
    }

    /** USD for one request, or null when a price is missing. Token counts are never cache-inclusive. */
    public static Double cost(UsageRecord u, PluginConfig.Pricing p) {
        if (!p.complete()) return null;
        return u.inputTokens() * p.inputPerMtok() / 1_000_000.0
                + u.outputTokens() * p.outputPerMtok() / 1_000_000.0
                + u.cacheReadTokens() * p.cacheReadPerMtok() / 1_000_000.0
                + u.cacheWriteTokens() * p.cacheWritePerMtok() / 1_000_000.0
                + u.webSearchRequests() * p.webSearchPer1000() / 1000.0;
    }

    /** The budget day for the current moment, e.g. "2026-12-05". */
    public synchronized String today() {
        return rollover().toString();
    }

    /** Adds the amount that was persisted earlier on the given day (used once after startup). */
    public synchronized void seed(String persistedDay, double amount) {
        if (rollover().toString().equals(persistedDay)) spent += amount;
    }

    /** Start of the current budget day in epoch millis. */
    public synchronized long dayStartMillis() {
        return rollover().atStartOfDay(zone()).toInstant().toEpochMilli();
    }

    /** Books one finished request and returns its cost in USD (0 when a price is missing). */
    public synchronized double record(UsageRecord usage) {
        LocalDate d = rollover();
        Double c = cost(usage, pricing.get());
        if (c == null) {
            warnPricing();
            c = 0.0;
        }
        spent += c;
        store.add(d.toString(), usage, c);
        return c;
    }

    public synchronized double spentToday() {
        rollover();
        return spent;
    }

    /** True when requests must be blocked: budget reached, or pricing incomplete (fail closed). */
    public synchronized boolean blocked() {
        rollover();
        if (!pricing.get().complete()) {
            warnPricing();
            return true;
        }
        return spent >= limits.get().dailyBudgetUsd();
    }

    /** True exactly once per budget day, for the one-time admin notice. */
    public synchronized boolean claimAdminNotice() {
        rollover();
        if (adminNotified) return false;
        adminNotified = true;
        return true;
    }

    private LocalDate rollover() {
        LocalDate now = LocalDate.ofInstant(clock.instant(), zone());
        if (!now.equals(day)) {
            day = now;
            spent = 0;
            adminNotified = false;
        }
        return day;
    }

    /** The budget time zone (falls back to Europe/Vienna when invalid). */
    public ZoneId zone() {
        String id = limits.get().budgetTimezone();
        try {
            return ZoneId.of(id);
        } catch (DateTimeException | NullPointerException e) {
            if (!zoneWarned) {
                zoneWarned = true;
                warn.accept(
                        "Invalid limits.budget-timezone '" + id + "'. Using " + FALLBACK_ZONE + ".");
            }
            return ZoneId.of(FALLBACK_ZONE);
        }
    }

    private void warnPricing() {
        if (pricingWarned) return;
        pricingWarned = true;
        warn.accept(
                "Pricing is incomplete. Only token counts are tracked, and all requests are blocked"
                        + " until every price in config.yml is set.");
    }
}
