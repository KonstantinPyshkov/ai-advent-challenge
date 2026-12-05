package ru.pyshkov.huginn.agent.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.rag.QdrantIndexLoader;
import ru.pyshkov.huginn.agent.rag.QdrantVectorIndex;
import ru.pyshkov.huginn.agent.rag.VectorIndexException;
import ru.pyshkov.huginn.agent.rag.VectorIndexPort;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

/**
 * Локальный запуск индексации документов без чата, веб-UI и инструментов агента.
 *
 * <p>Корпус фиксирован: {@code data/documents} относительно корня проекта
 * (рабочего каталога процесса); произвольные каталоги не принимаются.</p>
 *
 * <pre>
 * --db           файл SQLite-индекса (по умолчанию data/day21-index.db)
 * --out          путь к JSON-сводке (необязательный)
 * --model        модель эмбеддингов (по умолчанию bge-m3)
 * --ollama-url   адрес Ollama (по умолчанию http://127.0.0.1:11434)
 * --fixed-size   окно fixed-стратегии (по умолчанию 1000)
 * --target-size  целевой размер structural-стратегии (по умолчанию 1000)
 * --qdrant-url   адрес Qdrant; после индексации загрузить обе стратегии
 * --qdrant-only  загрузить существующую БД без Ollama (требует явный --db)
 * </pre>
 *
 * <p>Без {@code --qdrant-url} и {@code --qdrant-only} поведение прежнее: только
 * SQLite. В режиме {@code --qdrant-only} читаются только SQLite и Qdrant, Ollama
 * не вызывается. Коллекции Qdrant пересоздаются, чтобы не оставались устаревшие
 * точки. Ошибка Qdrant не портит уже сохранённый SQLite-индекс.</p>
 *
 * <p>При ошибке печатает сообщение в stderr и завершается с кодом 1.</p>
 */
public final class DocumentIndexCli {

    private static final String DEFAULT_DB = "data/day21-index.db";
    private static final String DEFAULT_MODEL = "bge-m3";
    private static final String DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434";
    private static final String DEFAULT_QDRANT_URL = "http://127.0.0.1:6333";
    private static final Duration QDRANT_TIMEOUT = Duration.ofSeconds(30);
    private static final int DEFAULT_SIZE = 1000;
    private static final int DEFAULT_BATCH = 16;

    private DocumentIndexCli() {
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Ошибка аргументов: " + e.getMessage());
            System.exit(1);
        } catch (Exception e) {
            System.err.println("Ошибка: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        String db = DEFAULT_DB;
        boolean dbExplicit = false;
        String outPath = null;
        String model = DEFAULT_MODEL;
        String ollamaUrl = DEFAULT_OLLAMA_URL;
        String qdrantUrl = null;
        boolean qdrantOnly = false;
        int fixedSize = DEFAULT_SIZE;
        int targetSize = DEFAULT_SIZE;

        for (int index = 0; index < args.length; index++) {
            String arg = args[index];
            String key = arg;
            String value = null;
            int equals = arg.indexOf('=');
            if (arg.startsWith("--") && equals > 2) {
                key = arg.substring(0, equals);
                value = arg.substring(equals + 1);
            }
            if ("--qdrant-only".equals(key)) {
                qdrantOnly = value == null || booleanValue(key, value);
                continue;
            }
            if (value == null) {
                if (index + 1 >= args.length) {
                    throw new IllegalArgumentException("для " + key + " нужно значение");
                }
                value = args[++index];
            }
            switch (key) {
                case "--db" -> {
                    db = value;
                    dbExplicit = true;
                }
                case "--out" -> outPath = value;
                case "--model" -> model = value;
                case "--ollama-url" -> ollamaUrl = value;
                case "--qdrant-url" -> qdrantUrl = value;
                case "--fixed-size" -> fixedSize = positive(key, value);
                case "--target-size" -> targetSize = positive(key, value);
                default -> throw new IllegalArgumentException("неизвестный аргумент " + key);
            }
        }
        if (qdrantOnly) {
            loadOnlyFromDb(db, dbExplicit, qdrantUrl, outPath);
            return;
        }
        Path dbPath = Path.of(db);
        DocumentIndexStore store = new SqliteDocumentIndexStore(db);
        EmbeddingPort port = new OllamaEmbeddingPort(ollamaUrl, model, DEFAULT_BATCH,
                Duration.ofSeconds(120));
        IndexRunner runner = new IndexRunner(dbPath.toString(), store, port,
                fixedSize, targetSize, System.out);
        IndexRunner.Report report = runner.run();
        if (qdrantUrl != null) {
            try {
                loadToQdrant(store, qdrantUrl);
            } catch (VectorIndexException e) {
                throw new IllegalStateException("SQLite-индекс сохранён в " + db
                        + ", но загрузка в Qdrant не удалась: " + e.getMessage(), e);
            }
        }
        PrintStream out = System.out;
        if (outPath == null) {
            out.println("JSON: не задан (--out)");
            return;
        }
        Path jsonPath = Path.of(outPath);
        Path parent = jsonPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String json = toJson(report);
        Files.writeString(jsonPath, json, StandardCharsets.UTF_8);
        out.println("JSON: " + jsonPath);
    }

    private static void loadOnlyFromDb(String db, boolean dbExplicit, String qdrantUrl,
                                       String outPath) {
        if (!dbExplicit) {
            throw new IllegalArgumentException("--qdrant-only требует явный --db");
        }
        Path dbPath = Path.of(db);
        if (!Files.isRegularFile(dbPath)) {
            throw new IllegalArgumentException("Файл БД не найден: " + db
                    + " (--qdrant-only не создаёт БД)");
        }
        DocumentIndexStore store = new SqliteDocumentIndexStore(db);
        String url = qdrantUrl == null ? DEFAULT_QDRANT_URL : qdrantUrl;
        loadToQdrant(store, url);
        if (outPath != null) {
            System.out.println("JSON: не создаётся в режиме --qdrant-only");
        }
    }

    private static void loadToQdrant(DocumentIndexStore store, String url) {
        VectorIndexPort index = new QdrantVectorIndex(url, QDRANT_TIMEOUT);
        QdrantIndexLoader.Report report = new QdrantIndexLoader(System.out)
                .loadAll(store, index, true);
        System.out.printf(Locale.ROOT, "Qdrant: %s, точек %d%n", url, report.totalPoints());
    }

    private static int positive(String key, String value) {
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " ожидает целое число, получено " + value);
        }
        if (parsed <= 0) {
            throw new IllegalArgumentException(key + " должен быть положительным: " + parsed);
        }
        return parsed;
    }

    private static boolean booleanValue(String key, String value) {
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new IllegalArgumentException(key + " ожидает true или false, получено " + value);
    }

    static String toJson(IndexRunner.Report report) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("generatedAt", report.generatedAt());

        ObjectNode corpus = root.putObject("corpus");
        corpus.put("dir", report.corpus().dir());
        ArrayNode files = corpus.putArray("files");
        for (IndexRunner.FileInfo file : report.corpus().files()) {
            ObjectNode node = files.addObject();
            node.put("file", file.file());
            node.put("chars", file.chars());
        }
        corpus.put("totalChars", report.corpus().totalChars());

        ObjectNode embedding = root.putObject("embedding");
        embedding.put("model", report.embedding().model());
        embedding.put("dim", report.embedding().dim());
        embedding.put("batchSize", report.embedding().batchSize());

        root.put("db", report.db());

        ArrayNode strategies = root.putArray("strategies");
        for (IndexRunner.StrategyReport strategy : report.strategies()) {
            ObjectNode node = strategies.addObject();
            node.put("name", strategy.name());
            node.put("chunks", strategy.chunks());
            ObjectNode chars = node.putObject("chars");
            chars.put("min", strategy.chars().min());
            chars.put("p50", strategy.chars().p50());
            chars.put("avg", strategy.chars().avg());
            chars.put("p95", strategy.chars().p95());
            chars.put("max", strategy.chars().max());
            ObjectNode histogram = node.putObject("histogram");
            histogram.put("lt300", strategy.histogram().lt300());
            histogram.put("c300-599", strategy.histogram().from300to599());
            histogram.put("c600-899", strategy.histogram().from600to899());
            histogram.put("c900-1199", strategy.histogram().from900to1199());
            histogram.put("c1200-1499", strategy.histogram().from1200to1499());
            histogram.put("ge1500", strategy.histogram().ge1500());
            ObjectNode breaks = node.putObject("breaks");
            breaks.put("sentence", strategy.breaks().sentence());
            breaks.put("list", strategy.breaks().list());
            breaks.put("table", strategy.breaks().table());
            breaks.put("code", strategy.breaks().code());
            node.put("withoutContext", strategy.withoutContext());
        }

        root.put("conclusion", report.conclusion());
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root)
                + System.lineSeparator();
    }
}
