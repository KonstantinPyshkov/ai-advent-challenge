package ru.pyshkov.huginn.agent.index;

import java.util.ArrayList;
import java.util.List;

/** Самотест метрик: точные размеры, гистограмма и разрывы на детерминированной фикстуре. */
public final class IndexMetricsSelfTest {

    public static void main(String[] args) {
        charStatsAndHistogram();
        nearestRankOnHundred();
        breaksOnKnownFixture();
        multilinePrefixIsResolved();
        withoutContextRules();
        System.out.println("IndexMetricsSelfTest OK");
    }

    private static void charStatsAndHistogram() {
        List<IndexedChunk> chunks = new ArrayList<>();
        int[] sizes = {100, 200, 400, 1000, 1600};
        for (int index = 0; index < sizes.length; index++) {
            chunks.add(chunk(index, "x".repeat(sizes[index])));
        }
        IndexMetrics.CharStats stats = IndexMetrics.chars(chunks);
        require(stats.min() == 100, "min: " + stats.min());
        require(stats.p50() == 400, "p50: " + stats.p50());
        require(stats.avg() == 660, "avg: " + stats.avg());
        require(stats.p95() == 1600, "p95: " + stats.p95());
        require(stats.max() == 1600, "max: " + stats.max());

        IndexMetrics.Histogram histogram = IndexMetrics.histogram(chunks);
        require(histogram.lt300() == 2, "lt300: " + histogram.lt300());
        require(histogram.from300to599() == 1, "300-599: " + histogram.from300to599());
        require(histogram.from600to899() == 0, "600-899: " + histogram.from600to899());
        require(histogram.from900to1199() == 1, "900-1199: " + histogram.from900to1199());
        require(histogram.from1200to1499() == 0, "1200-1499: " + histogram.from1200to1499());
        require(histogram.ge1500() == 1, ">=1500: " + histogram.ge1500());
        require(histogram.sum() == chunks.size(), "сумма гистограммы: " + histogram.sum());

        IndexMetrics.CharStats empty = IndexMetrics.chars(List.of());
        require(empty.min() == 0 && empty.p95() == 0, "пустая статистика");
    }

    private static void nearestRankOnHundred() {
        List<IndexedChunk> chunks = new ArrayList<>();
        for (int size = 1; size <= 100; size++) {
            chunks.add(chunk(size - 1, "x".repeat(size)));
        }
        IndexMetrics.CharStats stats = IndexMetrics.chars(chunks);
        require(stats.p50() == 50, "nearest-rank p50: " + stats.p50());
        require(stats.p95() == 95, "nearest-rank p95: " + stats.p95());
        require(stats.min() == 1 && stats.max() == 100, "nearest-rank min/max");
    }

    private static void breaksOnKnownFixture() {
        String text = String.join("\n",
                "## Заголовок",
                "",
                "Вступление.",
                "",
                "Альфа-предложение заканчивается точкой. Бета-предложение тоже.",
                "",
                "1. Первый пункт.",
                "2. Второй пункт.",
                "3. Третий пункт.",
                "",
                "| ТаблицаОдин | Значение |",
                "| ТаблицаДва | Значение |",
                "| ТаблицаТри | Значение |",
                "",
                "```",
                "КодОдин",
                "КодДва",
                "КодТри",
                "```");
        CorpusDocument doc = new CorpusDocument("data/documents/metrics.md", "metrics.md",
                text, DocumentType.MARKDOWN);

        int[] starts = {
                0,
                text.indexOf("предложение"),
                text.indexOf("2. Второй пункт."),
                text.indexOf("| ТаблицаДва |"),
                text.indexOf("КодДва")
        };
        require(starts[1] > 0 && starts[2] > starts[1] && starts[3] > starts[2]
                && starts[4] > starts[3], "фикстура: границы не найдены");
        List<IndexedChunk> chunks = new ArrayList<>();
        for (int index = 0; index < starts.length; index++) {
            int end = index + 1 < starts.length ? starts[index + 1] : text.length();
            chunks.add(chunk(index, text.substring(starts[index], end)));
        }

        IndexMetrics.BreakStats breaks = IndexMetrics.breaks(doc, chunks);
        require(breaks.sentence() == 1, "sentence: " + breaks.sentence());
        require(breaks.list() == 1, "list: " + breaks.list());
        require(breaks.table() == 1, "table: " + breaks.table());
        require(breaks.code() == 1, "code: " + breaks.code());
        require(IndexMetrics.withoutContext(doc, chunks) == 4,
                "withoutContext: " + IndexMetrics.withoutContext(doc, chunks));
    }

    private static void multilinePrefixIsResolved() {
        String java = String.join("\n",
                "package ru.test;",
                "",
                "final class ChatSample {",
                "    @Override",
                "    public void chat(String text) {",
                "        int first = 1;",
                "        int second = 2;",
                "        System.out.println(text + first + second);",
                "    }",
                "}");
        CorpusDocument doc = new CorpusDocument("data/documents/ChatSample.java",
                "ChatSample.java", java, DocumentType.JAVA);
        int bodyStart = java.indexOf("int second = 2;");
        int fragmentEnd = java.indexOf("System.out.println");
        require(bodyStart > 0 && fragmentEnd > bodyStart, "фикстура: границы фрагмента");
        String prefix = "@Override\n    public void chat(String text) ";
        String chunkText = prefix + "\n" + java.substring(bodyStart, fragmentEnd);
        IndexedChunk chunk = chunk(0, chunkText);
        require(IndexMetrics.unresolvedStarts(doc, List.of(chunk)) == 0,
                "многострочный префикс не восстановлен");
        IndexMetrics.BreakStats breaks = IndexMetrics.breaks(doc, List.of(chunk));
        require(breaks.code() == 1, "разрыв метода не учтён: code=" + breaks.code());
    }

    private static void withoutContextRules() {
        String java = String.join("\n",
                "package ru.test;",
                "",
                "final class Sample {",
                "    void run() {",
                "        int x = 1;",
                "    }",
                "}",
                "",
                "record Pair(String left, String right) {",
                "}");
        CorpusDocument doc = new CorpusDocument("data/documents/Sample.java", "Sample.java",
                java, DocumentType.JAVA);
        List<IndexedChunk> chunks = List.of(
                chunk(0, "package ru.test;\nfinal class Sample {"),
                chunk(1, "record Pair(String left, String right) {"),
                chunk(2, "void run() {"),
                chunk(3, "int x = 1;"),
                chunk(4, "System.out.println(x);"),
                chunk(5, "String classifier = subclassName;"));
        require(IndexMetrics.withoutContext(doc, chunks) == 3,
                "java withoutContext: " + IndexMetrics.withoutContext(doc, chunks));
        require(IndexMetrics.withoutContext(doc,
                List.of(chunk(0, "record Pair(String left, String right) {"))) == 0,
                "record-объявление должно давать контекст");
        require(IndexMetrics.withoutContext(doc, List.of(chunk(0, "int x = 1;"))) == 1,
                "обрезанный фрагмент метода должен считаться без контекста");
        require(IndexMetrics.withoutContext(doc,
                List.of(chunk(0, "String classifier = subclassName;"))) == 1,
                "classifier/subclassName не являются объявлением типа");

        CorpusDocument noHeadings = new CorpusDocument("data/documents/plain.md", "plain.md",
                "Только текст без заголовков.", DocumentType.MARKDOWN);
        require(IndexMetrics.withoutContext(noHeadings, List.of(chunk(0, "Только текст"))) == 0,
                "markdown без заголовков не должен считаться");
    }

    private static IndexedChunk chunk(int ordinal, String text) {
        return new IndexedChunk("fixed", "data/documents/metrics.md", "metrics.md", "",
                String.format("fixed-metrics-%05d", ordinal), ordinal, text, text.length());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
