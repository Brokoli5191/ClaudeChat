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
import java.util.List;
import java.util.UUID;

/**
 * Private chat history in one SQLite file (spec 6.1). Keyed by UUID only, the name is just the
 * last seen display name. Not thread-safe: callers serialize access on a single thread.
 */
public final class SQLiteStorage implements AutoCloseable {

    private final Connection connection;

    public SQLiteStorage(Path file) throws SQLException, IOException {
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

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
