package ru.pyshkov.huginn.agent.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.MessageStatus;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.SessionSummary;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.Usage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class SqliteConversationStore implements ConversationStore {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final TypeReference<Map<String, String>> FACTS =
            new TypeReference<>() {
            };

    private final String url;

    public SqliteConversationStore(String dbPath) {
        this.url = toUrl(dbPath);
        initSchema();
    }

    @Override
    public synchronized AgentSession create(AgentSession session) {
        save(session);
        return session;
    }

    @Override
    public synchronized Optional<AgentSession> find(String sessionId) {
        try (Connection c = open()) {
            AgentSession session = readSession(c, sessionId);
            if (session == null) {
                return Optional.empty();
            }
            return Optional.of(new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), readMessages(c, sessionId), session.facts(),
                    session.summary(), session.summaryThrough(), session.limits(),
                    session.createdAt(), session.updatedAt()));
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать сессию " + sessionId, e);
        }
    }

    @Override
    public synchronized List<SessionSummary> list() {
        List<SessionSummary> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT id, title, mode, model_id, updated_at
                     FROM sessions
                     ORDER BY updated_at DESC
                     """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new SessionSummary(
                        rs.getString("id"),
                        rs.getString("title"),
                        Mode.valueOf(rs.getString("mode")),
                        rs.getString("model_id"),
                        Instant.parse(rs.getString("updated_at"))
                ));
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать список сессий", e);
        }
    }

    @Override
    public synchronized void save(AgentSession session) {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            try {
                upsertSession(c, session);
                try (PreparedStatement delete = c.prepareStatement(
                        "DELETE FROM messages WHERE session_id = ?")) {
                    delete.setString(1, session.id());
                    delete.executeUpdate();
                }
                insertMessages(c, session);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить сессию " + session.id(), e);
        }
    }

    @Override
    public synchronized void delete(String sessionId) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("DELETE FROM sessions WHERE id = ?")) {
            ps.setString(1, sessionId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось удалить сессию " + sessionId, e);
        }
    }

    private void upsertSession(Connection c, AgentSession session) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO sessions
                    (id, title, mode, model_id, strategy, limits_json, facts_json, summary,
                     summary_through, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    title = excluded.title,
                    mode = excluded.mode,
                    model_id = excluded.model_id,
                    strategy = excluded.strategy,
                    limits_json = excluded.limits_json,
                    facts_json = excluded.facts_json,
                    summary = excluded.summary,
                    summary_through = excluded.summary_through,
                    updated_at = excluded.updated_at
                """)) {
            ps.setString(1, session.id());
            ps.setString(2, session.title());
            ps.setString(3, session.mode().name());
            ps.setString(4, session.modelId());
            ps.setString(5, session.strategy());
            ps.setString(6, JSON.writeValueAsString(session.limits()));
            ps.setString(7, JSON.writeValueAsString(session.facts()));
            ps.setString(8, session.summary());
            ps.setInt(9, session.summaryThrough());
            ps.setString(10, session.createdAt().toString());
            ps.setString(11, session.updatedAt().toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new SQLException("Не удалось сохранить сессию", e);
        }
    }

    private void insertMessages(Connection c, AgentSession session) throws SQLException {
        try (PreparedStatement message = c.prepareStatement("""
                INSERT INTO messages
                    (id, session_id, seq, role, content, tool_call_id, tool_name, usage_json,
                     created_at, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """);
             PreparedStatement call = c.prepareStatement("""
                INSERT INTO tool_calls (message_id, seq, id, name, arguments_json)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            List<AgentMessage> messages = session.messages();
            for (int i = 0; i < messages.size(); i++) {
                AgentMessage m = messages.get(i);
                message.setString(1, m.id());
                message.setString(2, session.id());
                message.setInt(3, i);
                message.setString(4, m.role().name());
                message.setString(5, m.content());
                message.setString(6, m.toolCallId());
                message.setString(7, m.toolName());
                message.setString(8, usageJson(m.usage()));
                message.setString(9, m.createdAt().toString());
                message.setString(10, m.status() == null ? null : m.status().name());
                message.executeUpdate();

                int j = 0;
                for (ToolCall tc : m.toolCalls()) {
                    call.setString(1, m.id());
                    call.setInt(2, j++);
                    call.setString(3, tc.id());
                    call.setString(4, tc.name());
                    try {
                        call.setString(5, JSON.writeValueAsString(
                                tc.arguments() == null ? JSON.createObjectNode() : tc.arguments()));
                    } catch (Exception e) {
                        throw new SQLException("Не удалось сериализовать аргументы инструмента", e);
                    }
                    call.executeUpdate();
                }
            }
        }
    }

    private AgentSession readSession(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, title, mode, model_id, strategy, limits_json, facts_json, summary,
                       summary_through, created_at, updated_at
                FROM sessions WHERE id = ?
                """)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new AgentSession(
                        rs.getString("id"),
                        rs.getString("title"),
                        Mode.valueOf(rs.getString("mode")),
                        rs.getString("model_id"),
                        rs.getString("strategy"),
                        List.of(),
                        readFacts(rs.getString("facts_json")),
                        rs.getString("summary"),
                        rs.getInt("summary_through"),
                        readLimits(rs.getString("limits_json")),
                        Instant.parse(rs.getString("created_at")),
                        Instant.parse(rs.getString("updated_at"))
                );
            }
        }
    }

    private List<AgentMessage> readMessages(Connection c, String sessionId) throws SQLException {
        List<AgentMessage> messages = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, role, content, tool_call_id, tool_name, usage_json, created_at,
                       status
                FROM messages WHERE session_id = ? ORDER BY seq
                """)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String messageId = rs.getString("id");
                    messages.add(new AgentMessage(
                            messageId,
                            Role.valueOf(rs.getString("role")),
                            rs.getString("content"),
                            readToolCalls(c, messageId),
                            rs.getString("tool_call_id"),
                            rs.getString("tool_name"),
                            readUsage(rs.getString("usage_json")),
                            Instant.parse(rs.getString("created_at")),
                            readStatus(rs.getString("status"))
                    ));
                }
            }
        }
        return messages;
    }

    private List<ToolCall> readToolCalls(Connection c, String messageId) throws SQLException {
        List<ToolCall> calls = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, name, arguments_json
                FROM tool_calls WHERE message_id = ? ORDER BY seq
                """)) {
            ps.setString(1, messageId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        JsonNode args = JSON.readTree(rs.getString("arguments_json"));
                        calls.add(new ToolCall(rs.getString("id"), rs.getString("name"), args));
                    } catch (Exception e) {
                        throw new SQLException("Не удалось прочитать аргументы инструмента", e);
                    }
                }
            }
        }
        return calls;
    }

    private AgentLimits readLimits(String json) {
        try {
            return JSON.readValue(json, AgentLimits.class);
        } catch (Exception e) {
            throw new IllegalStateException("Некорректные лимиты сессии", e);
        }
    }

    private Map<String, String> readFacts(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return new LinkedHashMap<>(JSON.readValue(json, FACTS));
        } catch (Exception e) {
            throw new IllegalStateException("Некорректные facts сессии", e);
        }
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS sessions (
                        id TEXT PRIMARY KEY,
                        title TEXT NOT NULL,
                        mode TEXT NOT NULL,
                        model_id TEXT NOT NULL,
                        strategy TEXT NOT NULL,
                        limits_json TEXT NOT NULL,
                        facts_json TEXT NOT NULL,
                        summary TEXT,
                        summary_through INTEGER NOT NULL DEFAULT 0,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS messages (
                        id TEXT PRIMARY KEY,
                        session_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        role TEXT NOT NULL,
                        content TEXT NOT NULL,
                        tool_call_id TEXT,
                        tool_name TEXT,
                        usage_json TEXT,
                        created_at TEXT NOT NULL,
                        status TEXT,
                        FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS tool_calls (
                        message_id TEXT NOT NULL,
                        seq INTEGER NOT NULL,
                        id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        arguments_json TEXT NOT NULL,
                        PRIMARY KEY (message_id, id),
                        FOREIGN KEY(message_id) REFERENCES messages(id) ON DELETE CASCADE
                    )
                    """);
            try {
                st.execute("ALTER TABLE messages ADD COLUMN usage_json TEXT");
            } catch (SQLException ignored) {
                // The column already exists on new databases.
            }
            try {
                st.execute("ALTER TABLE messages ADD COLUMN status TEXT");
            } catch (SQLException ignored) {
                // The column already exists on new databases.
            }
            try {
                st.execute("ALTER TABLE sessions ADD COLUMN summary_through INTEGER NOT NULL DEFAULT 0");
            } catch (SQLException ignored) {
                // The column already exists on new databases.
            }
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_session ON messages(session_id, seq)");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать SQLite", e);
        }
    }

    private Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(url);
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
        }
        return c;
    }

    /** Статус отменённого или прерванного сообщения; {@code null} — обычное. */
    private static MessageStatus readStatus(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return MessageStatus.valueOf(value);
        } catch (IllegalArgumentException e) {
            // Неизвестное значение из старой базы не должно ломать историю.
            return null;
        }
    }

    private static String usageJson(Usage usage) {
        if (usage == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(usage);
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось сериализовать usage", e);
        }
    }

    private static Usage readUsage(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, Usage.class);
        } catch (Exception e) {
            throw new IllegalStateException("Некорректный usage сообщения", e);
        }
    }

    private static String toUrl(String dbPath) {
        if (dbPath.startsWith("jdbc:")) {
            return dbPath;
        }
        try {
            Path path = Path.of(dbPath).toAbsolutePath();
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            return "jdbc:sqlite:" + path;
        } catch (Exception e) {
            throw new IllegalArgumentException("Некорректный путь SQLite: " + dbPath, e);
        }
    }
}
