package ru.pyshkov.huginn.agent.index;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Локальный пайплайн индексации: корпус → две стратегии → эмбеддинги → SQLite → метрики.
 *
 * <p>Корпус фиксирован: {@code data/documents} относительно корня проекта.
 * Прогресс печатается в stdout: файлы и размеры, стратегия, число чанков,
 * число батчей и затраченные секунды. Итоговые таблицы и короткий вывод
 * строятся по фактическим числам.</p>
 */
public final class IndexRunner {

    private static final int DEFAULT_BATCH_SIZE = 16;

    /** Единственный допустимый каталог корпуса относительно корня проекта. */
    static final Path CORPUS_DIR = Path.of("data/documents");

    /** Размер одного файла корпуса. */
    public record FileInfo(String file, int chars) {
    }

    /** Состав загруженного корпуса. */
    public record CorpusInfo(String dir, List<FileInfo> files, int totalChars) {
    }

    /** Параметры эмбеддингов. */
    public record EmbeddingInfo(String model, int dim, int batchSize) {
    }

    /** Итоги одной стратегии. */
    public record StrategyReport(String name, int chunks, IndexMetrics.CharStats chars,
                                 IndexMetrics.Histogram histogram, IndexMetrics.BreakStats breaks,
                                 int withoutContext) {
    }

    /** Полный отчёт запуска индексации. */
    public record Report(String generatedAt, CorpusInfo corpus, EmbeddingInfo embedding,
                         String db, List<StrategyReport> strategies, String conclusion) {
    }

    private final Path dir;
    private final String dbLabel;
    private final DocumentIndexStore store;
    private final EmbeddingPort port;
    private final int fixedSize;
    private final int targetSize;
    private final int batchSize;
    private final PrintStream out;

    /**
     * Создаёт раннер для фиксированного корпуса {@code data/documents}.
     *
     * @param dbLabel   отображаемый путь к БД для отчёта
     * @param store     хранилище индекса
     * @param port      порт эмбеддингов
     * @param fixedSize размер окна fixed-стратегии
     * @param targetSize целевой размер structural-стратегии
     * @param out       поток прогресса и таблиц
     */
    public IndexRunner(String dbLabel, DocumentIndexStore store, EmbeddingPort port,
                       int fixedSize, int targetSize, PrintStream out) {
        this(CORPUS_DIR, dbLabel, store, port, fixedSize, targetSize, DEFAULT_BATCH_SIZE, out);
    }

    IndexRunner(Path dir, String dbLabel, DocumentIndexStore store, EmbeddingPort port,
                int fixedSize, int targetSize, PrintStream out) {
        this(dir, dbLabel, store, port, fixedSize, targetSize, DEFAULT_BATCH_SIZE, out);
    }

    IndexRunner(Path dir, String dbLabel, DocumentIndexStore store, EmbeddingPort port,
                int fixedSize, int targetSize, int batchSize, PrintStream out) {
        if (dir == null || store == null || port == null || out == null) {
            throw new IllegalArgumentException("Каталог, хранилище, порт и поток вывода обязательны");
        }
        if (fixedSize <= 0 || targetSize <= 0) {
            throw new IllegalArgumentException("Размеры нарезки должны быть положительными");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("Размер батча должен быть положительным");
        }
        this.dir = dir;
        this.dbLabel = dbLabel;
        this.store = store;
        this.port = port;
        this.fixedSize = fixedSize;
        this.targetSize = targetSize;
        this.batchSize = batchSize;
        this.out = out;
    }

    /** Загружает корпус, индексирует его двумя стратегиями и возвращает отчёт. */
    public Report run() throws IOException {
        String generatedAt = Instant.now().toString();
        List<CorpusDocument> documents = loadCorpus();
        int totalChars = documents.stream().mapToInt(doc -> doc.text().length()).sum();
        List<FileInfo> files = documents.stream()
                .map(doc -> new FileInfo(doc.source(), doc.text().length()))
                .toList();
        CorpusInfo corpus = new CorpusInfo(dir.toString(), files, totalChars);

        List<StrategyReport> strategies = new ArrayList<>();
        strategies.add(runStrategy(new FixedSizeChunker(fixedSize), documents));
        strategies.add(runStrategy(new StructuralChunker(targetSize), documents));

        int dim = 0;
        for (StrategyReport strategy : strategies) {
            DocumentIndexStore.StrategyMeta meta = store.meta(strategy.name());
            if (meta != null && meta.dim() > 0) {
                dim = meta.dim();
                break;
            }
        }
        EmbeddingInfo embedding = new EmbeddingInfo(port.model(), dim, batchSize);
        String conclusion = conclusion(strategies.get(0), strategies.get(1));
        printSummary(strategies, conclusion);
        out.println("БД: " + dbLabel);
        return new Report(generatedAt, corpus, embedding, dbLabel, strategies, conclusion);
    }

    private List<CorpusDocument> loadCorpus() throws IOException {
        if (!Files.isDirectory(dir)) {
            throw new IOException("Каталог корпуса не найден: " + dir);
        }
        List<Path> paths;
        try (Stream<Path> stream = Files.list(dir)) {
            paths = stream.filter(Files::isRegularFile)
                    .filter(IndexRunner::supported)
                    .sorted()
                    .toList();
        }
        out.println("Корпус " + dir + ": " + paths.size() + " файлов");
        List<CorpusDocument> documents = new ArrayList<>();
        for (Path path : paths) {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            DocumentType type = path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".java")
                    ? DocumentType.JAVA
                    : DocumentType.MARKDOWN;
            documents.add(new CorpusDocument(path.toString(), path.getFileName().toString(), text, type));
            out.println("  " + path.getFileName() + " — " + formatNumber(text.length()) + " знаков");
        }
        int total = documents.stream().mapToInt(doc -> doc.text().length()).sum();
        out.println("Всего: " + documents.size() + " файлов, " + formatNumber(total) + " знаков");
        return documents;
    }

    private StrategyReport runStrategy(ChunkingStrategy chunker, List<CorpusDocument> documents) {
        long chunkStarted = System.nanoTime();
        List<IndexedChunk> all = new ArrayList<>();
        Map<CorpusDocument, List<IndexedChunk>> byDocument = new LinkedHashMap<>();
        for (CorpusDocument document : documents) {
            List<IndexedChunk> documentChunks = new ArrayList<>();
            for (RawChunk raw : chunker.chunk(document)) {
                String chunkId = chunkId(chunker.name(), document.fileName(), raw.ordinal());
                documentChunks.add(new IndexedChunk(chunker.name(), document.source(),
                        document.fileName(), raw.section(), chunkId, raw.ordinal(),
                        raw.text(), raw.text().length()));
            }
            byDocument.put(document, documentChunks);
            all.addAll(documentChunks);
        }
        double chunkSeconds = secondsSince(chunkStarted);
        int batchCount = (all.size() + batchSize - 1) / batchSize;
        out.printf("Стратегия %s: %d чанков за %.2f с, батчей %d%n",
                chunker.name(), all.size(), chunkSeconds, batchCount);

        IndexMetrics.CharStats chars = IndexMetrics.chars(all);
        IndexMetrics.Histogram histogram = IndexMetrics.histogram(all);
        int sentence = 0;
        int list = 0;
        int table = 0;
        int code = 0;
        int withoutContext = 0;
        for (Map.Entry<CorpusDocument, List<IndexedChunk>> entry : byDocument.entrySet()) {
            IndexMetrics.BreakStats breaks = IndexMetrics.breaks(entry.getKey(), entry.getValue());
            sentence += breaks.sentence();
            list += breaks.list();
            table += breaks.table();
            code += breaks.code();
            withoutContext += IndexMetrics.withoutContext(entry.getKey(), entry.getValue());
        }

        List<float[]> vectors = List.of();
        if (!all.isEmpty()) {
            long embedStarted = System.nanoTime();
            vectors = port.embed(all.stream().map(IndexedChunk::text).toList());
            out.printf("  эмбеддинги: %d текстов за %.2f с%n",
                    all.size(), secondsSince(embedStarted));
            int dim = vectors.isEmpty() ? 0 : vectors.get(0).length;
            long storeStarted = System.nanoTime();
            store.replaceStrategy(chunker.name(), all, vectors, port.model(), dim);
            out.printf("  сохранение: %.2f с%n", secondsSince(storeStarted));
        }
        return new StrategyReport(chunker.name(), all.size(), chars, histogram,
                new IndexMetrics.BreakStats(sentence, list, table, code), withoutContext);
    }

    private void printSummary(List<StrategyReport> strategies, String conclusion) {
        out.println();
        out.println("Размеры чанков:");
        out.printf("  %-12s %6s %7s %7s %7s %7s %7s%n",
                "стратегия", "count", "min", "p50", "avg", "p95", "max");
        for (StrategyReport strategy : strategies) {
            IndexMetrics.CharStats chars = strategy.chars();
            out.printf("  %-12s %6d %7d %7d %7d %7d %7d%n", strategy.name(), strategy.chunks(),
                    chars.min(), chars.p50(), chars.avg(), chars.p95(), chars.max());
        }
        out.println();
        out.println("Качество нарезки:");
        out.printf("  %-12s %8s %6s %6s %6s %15s%n",
                "стратегия", "sentence", "list", "table", "code", "withoutContext");
        for (StrategyReport strategy : strategies) {
            IndexMetrics.BreakStats breaks = strategy.breaks();
            out.printf("  %-12s %8d %6d %6d %6d %15d%n", strategy.name(),
                    breaks.sentence(), breaks.list(), breaks.table(), breaks.code(),
                    strategy.withoutContext());
        }
        out.println();
        out.println("Гистограмма размеров:");
        out.printf("  %-12s %7s %10s %10s %11s %12s %8s%n", "стратегия",
                "<300", "300-599", "600-899", "900-1199", "1200-1499", ">=1500");
        for (StrategyReport strategy : strategies) {
            IndexMetrics.Histogram histogram = strategy.histogram();
            out.printf("  %-12s %7d %10d %10d %11d %12d %8d%n", strategy.name(),
                    histogram.lt300(), histogram.from300to599(), histogram.from600to899(),
                    histogram.from900to1199(), histogram.from1200to1499(), histogram.ge1500());
        }
        out.println();
        out.println("Вывод: " + conclusion);
    }

    private static String conclusion(StrategyReport fixed, StrategyReport structural) {
        String first = String.format(Locale.ROOT,
                "%s: %d чанков, p50 %d и p95 %d знаков; %s: %d чанков, p50 %d и p95 %d знаков.",
                structural.name(), structural.chunks(), structural.chars().p50(),
                structural.chars().p95(), fixed.name(), fixed.chunks(),
                fixed.chars().p50(), fixed.chars().p95());
        String second = String.format(Locale.ROOT,
                "Разрывов предложений: structural %d против fixed %d; списков: %d против %d; "
                        + "таблиц: %d против %d; кода: %d против %d; чанков без контекста: %d против %d.",
                structural.breaks().sentence(), fixed.breaks().sentence(),
                structural.breaks().list(), fixed.breaks().list(),
                structural.breaks().table(), fixed.breaks().table(),
                structural.breaks().code(), fixed.breaks().code(),
                structural.withoutContext(), fixed.withoutContext());
        return first + " " + second;
    }

    private static String chunkId(String strategy, String fileName, int ordinal) {
        return strategy + "-" + baseName(fileName) + "-" + String.format(Locale.ROOT, "%05d", ordinal);
    }

    private static String baseName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        return base.replace(" ", "");
    }

    private static boolean supported(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".java");
    }

    private static double secondsSince(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000_000.0;
    }

    private static String formatNumber(int value) {
        return String.format(Locale.ROOT, "%,d", value).replace(',', ' ');
    }
}
