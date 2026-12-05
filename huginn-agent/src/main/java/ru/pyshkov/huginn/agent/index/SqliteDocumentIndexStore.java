package ru.pyshkov.huginn.agent.index;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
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
import java.util.List;

/**
 * SQLite-хранилище локального индекса.
 *
 * <p>Схема создаётся через {@code CREATE TABLE IF NOT EXISTS}; векторы хранятся
 * в BLOB как {@code float[]} в big-endian порядке ({@link ByteBuffer}).
 * Режим журнала — WAL. Замена стратегии выполняется одной транзакцией и
 * не затрагивает другие стратегии.</p>
 */
public final class SqliteDocumentIndexStore implements DocumentIndexStore {

    private static final String CREATE_CHUNKS = """
            CREATE TABLE IF NOT EXISTS index_chunks (
                strategy TEXT NOT NULL,
                source TEXT NOT NULL,
                title TEXT NOT NULL,
                section TEXT NOT NULL,
                chunk_id TEXT NOT NULL,
                ordinal INTEGER NOT NULL,
                text TEXT NOT NULL,
                chars INTEGER NOT NULL,
                dim INTEGER NOT NULL,
                vector BLOB NOT NULL,
                PRIMARY KEY (strategy, chunk_id)
            )""";

    private static final String CREATE_META = """
            CREATE TABLE IF NOT EXISTS index_meta (
                strategy TEXT PRIMARY KEY,
                model TEXT NOT NULL,
                dim INTEGER NOT NULL,
                chunks INTEGER NOT NULL,
                chars INTEGER NOT NULL,
                created_at TEXT NOT NULL
            )""";

    private static final String SELECT_CHUNKS = """
            SELECT strategy, source, title, section, chunk_id, ordinal, text, chars
            FROM index_chunks WHERE strategy = ? ORDER BY source, ordinal""";

    private final String url;

    /**
     * Создаёт хранилище и при необходимости каталог с файлом БД.
     *
     * @param dbPath путь к файлу SQLite
     */
    public SqliteDocumentIndexStore(String dbPath) {
        if (dbPath == null || dbPath.isBlank()) {
            throw new IllegalArgumentException("Путь к БД индекса обязателен");
        }
        Path path = Path.of(dbPath).toAbsolutePath();
        Path parent = path.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException e) {
                throw new IllegalStateException("Не удалось создать каталог БД: " + parent, e);
            }
        }
        this.url = "jdbc:sqlite:" + path;
        try (Connection connection = open()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute(CREATE_CHUNKS);
                statement.execute(CREATE_META);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать БД индекса: " + path, e);
        }
    }

    @Override
    public void replaceStrategy(String strategy, List<IndexedChunk> chunks,
                                List<float[]> vectors, String model, int dim) {
        if (strategy == null || strategy.isBlank()) {
            throw new IllegalArgumentException("Имя стратегии обязательно");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Имя модели обязательно");
        }
        if (dim <= 0) {
            throw new IllegalArgumentException("Размерность вектора должна быть положительной: " + dim);
        }
        if (chunks.size() != vectors.size()) {
            throw new IllegalArgumentException("Чанков " + chunks.size()
                    + ", векторов " + vectors.size());
        }
        for (float[] vector : vectors) {
            if (vector == null || vector.length != dim) {
                throw new IllegalArgumentException("Вектор не соответствует размерности " + dim);
            }
        }
        int totalChars = chunks.stream().mapToInt(IndexedChunk::chars).sum();
        String createdAt = Instant.now().toString();
        try (Connection connection = open()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM index_chunks WHERE strategy = ?")) {
                    delete.setString(1, strategy);
                    delete.executeUpdate();
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM index_meta WHERE strategy = ?")) {
                    delete.setString(1, strategy);
                    delete.executeUpdate();
                }
                insertChunks(connection, strategy, chunks, vectors, dim);
                insertMeta(connection, strategy, model, dim, chunks.size(), totalChars, createdAt);
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить стратегию " + strategy, e);
        }
    }

    @Override
    public List<IndexedChunk> readChunks(String strategy) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(SELECT_CHUNKS)) {
            statement.setString(1, strategy);
            try (ResultSet rs = statement.executeQuery()) {
                List<IndexedChunk> chunks = new ArrayList<>();
                while (rs.next()) {
                    chunks.add(new IndexedChunk(
                            rs.getString("strategy"),
                            rs.getString("source"),
                            rs.getString("title"),
                            rs.getString("section"),
                            rs.getString("chunk_id"),
                            rs.getInt("ordinal"),
                            rs.getString("text"),
                            rs.getInt("chars")));
                }
                return chunks;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать чанки стратегии " + strategy, e);
        }
    }

    @Override
    public List<float[]> readVectors(String strategy) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT vector, dim FROM index_chunks WHERE strategy = ? ORDER BY source, ordinal")) {
            statement.setString(1, strategy);
            try (ResultSet rs = statement.executeQuery()) {
                List<float[]> vectors = new ArrayList<>();
                while (rs.next()) {
                    vectors.add(fromBlob(rs.getBytes("vector"), rs.getInt("dim")));
                }
                return vectors;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать векторы стратегии " + strategy, e);
        }
    }

    @Override
    public StrategyMeta meta(String strategy) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT model, dim, chunks, chars, created_at FROM index_meta WHERE strategy = ?")) {
            statement.setString(1, strategy);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new StrategyMeta(rs.getString("model"), rs.getInt("dim"),
                        rs.getInt("chunks"), rs.getInt("chars"), rs.getString("created_at"));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать метаданные стратегии " + strategy, e);
        }
    }

    @Override
    public boolean hasStrategy(String strategy) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT 1 FROM index_meta WHERE strategy = ? LIMIT 1")) {
            statement.setString(1, strategy);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось проверить стратегию " + strategy, e);
        }
    }

    private static void insertChunks(Connection connection, String strategy,
                                     List<IndexedChunk> chunks, List<float[]> vectors, int dim)
            throws SQLException {
        if (chunks.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO index_chunks
                    (strategy, source, title, section, chunk_id, ordinal, text, chars, dim, vector)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
            for (int index = 0; index < chunks.size(); index++) {
                IndexedChunk chunk = chunks.get(index);
                statement.setString(1, strategy);
                statement.setString(2, chunk.source());
                statement.setString(3, chunk.title());
                statement.setString(4, chunk.section());
                statement.setString(5, chunk.chunkId());
                statement.setInt(6, chunk.ordinal());
                statement.setString(7, chunk.text());
                statement.setInt(8, chunk.chars());
                statement.setInt(9, dim);
                statement.setBytes(10, toBlob(vectors.get(index)));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static void insertMeta(Connection connection, String strategy, String model, int dim,
                                   int chunks, int chars, String createdAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO index_meta (strategy, model, dim, chunks, chars, created_at)
                VALUES (?, ?, ?, ?, ?, ?)""")) {
            statement.setString(1, strategy);
            statement.setString(2, model);
            statement.setInt(3, dim);
            statement.setInt(4, chunks);
            statement.setInt(5, chars);
            statement.setString(6, createdAt);
            statement.executeUpdate();
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url);
    }

    private static byte[] toBlob(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES);
        buffer.asFloatBuffer().put(vector);
        return buffer.array();
    }

    private static float[] fromBlob(byte[] bytes, int dim) {
        if (bytes == null || bytes.length != dim * Float.BYTES) {
            throw new IllegalStateException("Повреждён BLOB вектора: ожидалось "
                    + (dim * Float.BYTES) + " байт, получено "
                    + (bytes == null ? 0 : bytes.length));
        }
        FloatBuffer buffer = ByteBuffer.wrap(bytes).asFloatBuffer();
        float[] vector = new float[dim];
        buffer.get(vector);
        return vector;
    }
}
