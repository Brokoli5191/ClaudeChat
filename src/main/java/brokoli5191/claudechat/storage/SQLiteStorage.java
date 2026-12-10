package brokoli5191.claudechat.storage;

import brokoli5191.claudechat.model.ChatTurn;
import brokoli5191.claudechat.model.UsageRecord;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Private chat history in one SQLite file (spec 6.1). Keyed by UUID only, the name is just the
 * last seen display name. Not thread-safe: callers serialize access on a single thread.
 */
public final class SQLiteStorage implements AutoCloseable {

    /** Summed request-log numbers for one player and period. */
    public record Totals(
            long requests,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            long webSearches,
            double costUsd) {}

    /** Per-player request-log summary for {@code /claudechat usage all}. */
    public record PlayerTotals(
            UUID uuid, String name, long requestsToday, double costToday, long requests30, double cost30) {}

    private final Connection connection;
    private final Path file;
    private long lastPurge;

    public SQLiteStorage(Path file) throws SQLException, IOException {
        this.file = file.toAbsolutePath();
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        this.connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA busy_timeout = 3000");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS players ("
                            + "uuid TEXT PRIMARY KEY, name TEXT NOT NULL, last_seen INTEGER NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS turns ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL,"
                            + " user_text TEXT NOT NULL, assistant_text TEXT NOT NULL,"
                            + " created_at INTEGER NOT NULL)");
            st.execute("CREATE INDEX IF NOT EXISTS turns_by_player ON turns (uuid, id)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS daily_usage ("
                            + "day TEXT PRIMARY KEY, cost_usd REAL NOT NULL DEFAULT 0,"
                            + " requests INTEGER NOT NULL DEFAULT 0,"
                            + " input_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " output_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " cache_read_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " cache_write_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " web_searches INTEGER NOT NULL DEFAULT 0)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS blocked ("
                            + "uuid TEXT PRIMARY KEY, name TEXT NOT NULL, blocked_at INTEGER NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS settings ("
                            + "key TEXT PRIMARY KEY, value TEXT NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS request_log ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL,"
                            + " uuid TEXT NOT NULL, name TEXT NOT NULL, channel TEXT NOT NULL,"
                            + " mode TEXT NOT NULL, request TEXT NOT NULL,"
                            + " input_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " output_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " cache_read_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " cache_write_tokens INTEGER NOT NULL DEFAULT 0,"
                            + " web_searches INTEGER NOT NULL DEFAULT 0,"
                            + " cost_usd REAL NOT NULL DEFAULT 0,"
                            + " outcome TEXT NOT NULL DEFAULT 'ok')");
            migrateRequestLog(st);
            st.execute("CREATE INDEX IF NOT EXISTS request_log_by_player ON request_log (uuid, ts)");
            st.execute("CREATE INDEX IF NOT EXISTS request_log_by_time ON request_log (ts)");
        }
    }

    /** Adds the {@code outcome} column to a request_log table that was created without it. */
    private void migrateRequestLog(Statement st) throws SQLException {
        boolean hasOutcome = false;
        try (ResultSet rs = st.executeQuery("PRAGMA table_info(request_log)")) {
            while (rs.next()) {
                if ("outcome".equalsIgnoreCase(rs.getString("name"))) hasOutcome = true;
            }
        }
        if (!hasOutcome) {
            st.execute("ALTER TABLE request_log ADD COLUMN outcome TEXT NOT NULL DEFAULT 'ok'");
        }
    }

    /**
     * Deletes pairs whose user or assistant part is empty or whitespace-only, once per database:
     * {@code PRAGMA user_version} goes from 0 to 1 afterwards. Returns the number removed.
     */
    public int removeEmptyTurnsOnce() throws SQLException {
        try (Statement st = connection.createStatement()) {
            int version;
            try (ResultSet rs = st.executeQuery("PRAGMA user_version")) {
                version = rs.next() ? rs.getInt(1) : 0;
            }
            if (version >= 1) return 0;
            int removed =
                    st.executeUpdate(
                            "DELETE FROM turns WHERE trim(user_text, ' ' || char(9, 10, 11, 12, 13)) = ''"
                                    + " OR trim(assistant_text, ' ' || char(9, 10, 11, 12, 13)) = ''");
            st.execute("PRAGMA user_version = 1");
            return removed;
        }
    }

    /** The newest {@code limit} pairs of a player, oldest first. */
    public List<ChatTurn> load(UUID player, int limit) throws SQLException {
        List<ChatTurn> turns = new ArrayList<>();
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "SELECT user_text, assistant_text FROM turns WHERE uuid = ?"
                                + " ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, player.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) turns.add(new ChatTurn(rs.getString(1), rs.getString(2)));
            }
        }
        Collections.reverse(turns);
        return turns;
    }

    /**
     * Writes one pair, updates the display name and trims to {@code keepPairs} (and, when
     * {@code retentionDays > 0}, drops pairs older than that), all in one transaction.
     */
    public void append(
            UUID player,
            String name,
            ChatTurn turn,
            int keepPairs,
            int retentionDays,
            long nowMillis)
            throws SQLException {
        String id = player.toString();
        boolean previous = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            "INSERT INTO players (uuid, name, last_seen) VALUES (?, ?, ?)"
                                    + " ON CONFLICT(uuid) DO UPDATE SET name = excluded.name,"
                                    + " last_seen = excluded.last_seen")) {
                ps.setString(1, id);
                ps.setString(2, name);
                ps.setLong(3, nowMillis);
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            "INSERT INTO turns (uuid, user_text, assistant_text, created_at)"
                                    + " VALUES (?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, turn.user());
                ps.setString(3, turn.assistant());
                ps.setLong(4, nowMillis);
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            "DELETE FROM turns WHERE uuid = ? AND id NOT IN ("
                                    + "SELECT id FROM turns WHERE uuid = ? ORDER BY id DESC LIMIT ?)")) {
                ps.setString(1, id);
                ps.setString(2, id);
                ps.setInt(3, Math.max(keepPairs, 0));
                ps.executeUpdate();
            }
            if (retentionDays > 0) {
                try (PreparedStatement ps =
                        connection.prepareStatement(
                                "DELETE FROM turns WHERE uuid = ? AND created_at < ?")) {
                    ps.setString(1, id);
                    ps.setLong(2, nowMillis - retentionDays * 86_400_000L);
                    ps.executeUpdate();
                }
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                connection.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            connection.setAutoCommit(previous);
        }
    }

    /** Money spent on the given day (ISO date in the budget time zone), 0 when unknown. */
    public double dailyCost(String day) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT cost_usd FROM daily_usage WHERE day = ?")) {
            ps.setString(1, day);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDouble(1) : 0.0;
            }
        }
    }

    /** Adds one request's usage and cost to the day's totals. */
    public void addDailyUsage(String day, UsageRecord usage, double costUsd) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "INSERT INTO daily_usage (day, cost_usd, requests, input_tokens, output_tokens,"
                                + " cache_read_tokens, cache_write_tokens, web_searches)"
                                + " VALUES (?, ?, 1, ?, ?, ?, ?, ?)"
                                + " ON CONFLICT(day) DO UPDATE SET"
                                + " cost_usd = cost_usd + excluded.cost_usd,"
                                + " requests = requests + 1,"
                                + " input_tokens = input_tokens + excluded.input_tokens,"
                                + " output_tokens = output_tokens + excluded.output_tokens,"
                                + " cache_read_tokens = cache_read_tokens + excluded.cache_read_tokens,"
                                + " cache_write_tokens = cache_write_tokens + excluded.cache_write_tokens,"
                                + " web_searches = web_searches + excluded.web_searches")) {
            ps.setString(1, day);
            ps.setDouble(2, costUsd);
            ps.setLong(3, usage.inputTokens());
            ps.setLong(4, usage.outputTokens());
            ps.setLong(5, usage.cacheReadTokens());
            ps.setLong(6, usage.cacheWriteTokens());
            ps.setLong(7, usage.webSearchRequests());
            ps.executeUpdate();
        }
    }

    /** Last seen display name, or null when the player is unknown. */
    public String lastName(UUID player) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT name FROM players WHERE uuid = ?")) {
            ps.setString(1, player.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Deletes the whole private history of a player. Returns the number of removed pairs. */
    public int deleteHistory(UUID player) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM turns WHERE uuid = ?")) {
            ps.setString(1, player.toString());
            return ps.executeUpdate();
        }
    }

    /** A stored setting, or null when it was never set. */
    public String loadSetting(String key) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT value FROM settings WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public void saveSetting(String key, String value) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "INSERT INTO settings (key, value) VALUES (?, ?)"
                                + " ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    /** All blocked players, uuid to last known name. */
    public Map<UUID, String> loadBlocked() throws SQLException {
        Map<UUID, String> out = new LinkedHashMap<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT uuid, name FROM blocked ORDER BY name")) {
            while (rs.next()) out.put(UUID.fromString(rs.getString(1)), rs.getString(2));
        }
        return out;
    }

    public void block(UUID player, String name, long nowMillis) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "INSERT INTO blocked (uuid, name, blocked_at) VALUES (?, ?, ?)"
                                + " ON CONFLICT(uuid) DO UPDATE SET name = excluded.name")) {
            ps.setString(1, player.toString());
            ps.setString(2, name);
            ps.setLong(3, nowMillis);
            ps.executeUpdate();
        }
    }

    /** True when the player was blocked before. */
    public boolean unblock(UUID player) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM blocked WHERE uuid = ?")) {
            ps.setString(1, player.toString());
            return ps.executeUpdate() > 0;
        }
    }

    /** A UUID for a name seen before (history, block list or request log), case-insensitive. */
    public UUID findUuidByName(String name) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "SELECT uuid FROM (SELECT uuid, name FROM blocked UNION ALL"
                                + " SELECT uuid, name FROM players UNION ALL"
                                + " SELECT uuid, name FROM request_log)"
                                + " WHERE name = ? COLLATE NOCASE LIMIT 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? UUID.fromString(rs.getString(1)) : null;
            }
        }
    }

    /**
     * Appends one request-log row (spec 9) and, at most once per hour, drops rows older than
     * {@code retentionDays} (0 or less keeps everything).
     */
    public void logRequest(
            long nowMillis,
            UUID player,
            String name,
            String channel,
            String mode,
            String request,
            String outcome,
            UsageRecord usage,
            double costUsd,
            int retentionDays)
            throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "INSERT INTO request_log (ts, uuid, name, channel, mode, request, input_tokens,"
                                + " output_tokens, cache_read_tokens, cache_write_tokens, web_searches,"
                                + " cost_usd, outcome) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, nowMillis);
            ps.setString(2, player.toString());
            ps.setString(3, name);
            ps.setString(4, channel);
            ps.setString(5, mode);
            ps.setString(6, request);
            ps.setLong(7, usage.inputTokens());
            ps.setLong(8, usage.outputTokens());
            ps.setLong(9, usage.cacheReadTokens());
            ps.setLong(10, usage.cacheWriteTokens());
            ps.setLong(11, usage.webSearchRequests());
            ps.setDouble(12, costUsd);
            ps.setString(13, outcome);
            ps.executeUpdate();
        }
        if (retentionDays > 0 && nowMillis - lastPurge >= 3_600_000L) {
            lastPurge = nowMillis;
            purgeRequestLog(nowMillis - retentionDays * 86_400_000L);
        }
    }

    /** Deletes request-log rows older than the cutoff. Returns the number of removed rows. */
    public int purgeRequestLog(long cutoffMillis) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement("DELETE FROM request_log WHERE ts < ?")) {
            ps.setLong(1, cutoffMillis);
            return ps.executeUpdate();
        }
    }

    /** Request-log sums of one player since the given moment. */
    public Totals totalsSince(UUID player, long sinceMillis) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "SELECT COUNT(*), COALESCE(SUM(input_tokens),0), COALESCE(SUM(output_tokens),0),"
                                + " COALESCE(SUM(cache_read_tokens),0), COALESCE(SUM(cache_write_tokens),0),"
                                + " COALESCE(SUM(web_searches),0), COALESCE(SUM(cost_usd),0)"
                                + " FROM request_log WHERE uuid = ? AND ts >= ?")) {
            ps.setString(1, player.toString());
            ps.setLong(2, sinceMillis);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Totals(
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getLong(4),
                        rs.getLong(5),
                        rs.getLong(6),
                        rs.getDouble(7));
            }
        }
    }

    /** Per-player cost and request counts, most expensive over the long period first. */
    public List<PlayerTotals> totalsByPlayer(long todayStartMillis, long sinceMillis)
            throws SQLException {
        List<PlayerTotals> out = new ArrayList<>();
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "SELECT uuid, (SELECT name FROM request_log r2 WHERE r2.uuid = r.uuid"
                                + " ORDER BY id DESC LIMIT 1),"
                                + " COALESCE(SUM(CASE WHEN ts >= ? THEN 1 ELSE 0 END),0),"
                                + " COALESCE(SUM(CASE WHEN ts >= ? THEN cost_usd ELSE 0 END),0),"
                                + " COUNT(*), COALESCE(SUM(cost_usd),0)"
                                + " FROM request_log r WHERE ts >= ? GROUP BY uuid"
                                + " ORDER BY SUM(cost_usd) DESC, COUNT(*) DESC")) {
            ps.setLong(1, todayStartMillis);
            ps.setLong(2, todayStartMillis);
            ps.setLong(3, sinceMillis);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(
                            new PlayerTotals(
                                    UUID.fromString(rs.getString(1)),
                                    rs.getString(2),
                                    rs.getLong(3),
                                    rs.getDouble(4),
                                    rs.getLong(5),
                                    rs.getDouble(6)));
                }
            }
        }
        return out;
    }

    /** Size of the database file plus its WAL and SHM side files, in bytes. */
    public long sizeBytes() {
        long total = 0;
        for (String suffix : new String[] {"", "-wal", "-shm"}) {
            Path f = file.resolveSibling(file.getFileName() + suffix);
            try {
                if (Files.exists(f)) total += Files.size(f);
            } catch (IOException ignored) {
                // size is informational only
            }
        }
        return total;
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
