package ru.pyshkov.huginn.mcp.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Проверка сервера цепочки: корпус, флаги шагов, идемпотентность, ошибки,
 * запись файла и остановка без следующего шага.
 */
public final class PipelineServerSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("pipeline-test");
        StepStore store = new StepStore(dir.resolve("pipeline.db").toString());
        Path out = dir.resolve("out");
        Corpus corpus = new Corpus();
        PipelineTools tools = new PipelineTools(corpus, store, new VolumeFileStore(out));

        corpusChecks(corpus);
        searchChecks(tools, store);
        summarizeAndSaveChecks(tools, store);
        brokenChainChecks(tools, store);
        corruptedParentChecks(tools, store);
        failingSaveCheck(dir, corpus);

        System.out.println("PipelineServerSelfTest OK");
    }

    private static void corpusChecks(Corpus corpus) {
        require(corpus.byId(Corpus.REPORT_ID).chars() == Corpus.REPORT_CHARS,
                "длина отчёта: " + corpus.byId(Corpus.REPORT_ID).chars());
        require(corpus.search("протокол MCP", 3).size() == 1, "протокол MCP");
        require("mcp-protocol".equals(corpus.search("протокол MCP", 3).get(0).id()),
                "протокол MCP → mcp-protocol");
        require(corpus.search("протокол MCP", 3).stream()
                .noneMatch(doc -> doc.id().equals(Corpus.REPORT_ID)), "отчёт не должен попасть");
        require("annual-report".equals(corpus.search("годовой отчёт", 3).get(0).id()),
                "годовой отчёт");
        require("memory".equals(corpus.search("память агента", 3).get(0).id()), "память");
        require(corpus.search("борщ с пампушками", 3).isEmpty(), "борщ");
        require(corpus.search("сделай выжимку по теме «борщ с пампушками» "
                + "и сохрани в файл", 3).isEmpty(), "фраза автоматизации");
        require(corpus.search("сохрани последнюю выжимку в файл", 3).isEmpty(),
                "сохрани последнюю выжимку");
        require(corpus.search("Huginn", 3).isEmpty(), "Huginn");
        require(corpus.search("документы", 3).isEmpty(), "документы");
        require(corpus.search("  Протокол   MCP.  ", 3).size() == 1, "нормализация");
    }

    private static void searchChecks(PipelineTools tools, StepStore store) throws IOException {
        CallResult empty = tools.search(Map.of("process", "doc-brief", "topic", "борщ"));
        JsonNode emptyNode = JSON.readTree(empty.text());
        require(!empty.error(), "empty не ошибка: " + empty.text());
        require("EMPTY".equals(emptyNode.path("status").asText()), "EMPTY: " + empty.text());
        require(!emptyNode.path("canProceed").asBoolean(), "EMPTY не даёт перейти дальше");
        require(emptyNode.path("data").path("count").asInt() == 0, "count 0");
        require(emptyNode.path("comment").asText().contains("не найдено"), "комментарий");

        int before = store.count();
        CallResult refused = tools.summarize(Map.of("parentStepId",
                emptyNode.path("stepId").asText()));
        require(refused.error(), "summarize на EMPTY должен быть ошибкой");
        require(store.count() == before, "отказ не создаёт запись");

        CallResult search = tools.search(Map.of("process", "doc-brief",
                "topic", "протокол MCP"));
        JsonNode searchNode = JSON.readTree(search.text());
        require(!search.error(), "search: " + search.text());
        require("OK".equals(searchNode.path("status").asText()), "search OK");
        require(searchNode.path("canProceed").asBoolean(), "search canProceed");
        require(searchNode.path("data").path("count").asInt() == 1, "один документ");
        require(searchNode.path("data").path("items").get(0).has("text") == false,
                "полный текст не уходит модели");
        String stepId = searchNode.path("stepId").asText();

        int rows = store.count();
        CallResult repeat = tools.search(Map.of("process", "doc-brief",
                "topic", "  Протокол   MCP.  "));
        JsonNode repeatNode = JSON.readTree(repeat.text());
        require(stepId.equals(repeatNode.path("stepId").asText()), "тот же stepId");
        require(repeatNode.path("reused").asBoolean(), "повтор reused");
        require(store.count() == rows, "повтор не создаёт запись");

        CallResult blank = tools.search(Map.of("process", "doc-brief", "topic", "   "));
        require(blank.error(), "пустая строка темы — ошибка");
        require("1".equals(store.meta("schema_version")), "schema_version");
    }

    private static void summarizeAndSaveChecks(PipelineTools tools, StepStore store)
            throws IOException {
        CallResult search = tools.search(Map.of("process", "doc-brief",
                "topic", "протокол MCP"));
        String searchId = JSON.readTree(search.text()).path("stepId").asText();
        int before = store.count();

        CallResult summarize = tools.summarize(Map.of("parentStepId", searchId));
        JsonNode sumNode = JSON.readTree(summarize.text());
        require(!summarize.error(), "summarize: " + summarize.text());
        require("OK".equals(sumNode.path("status").asText()), "summarize OK");
        require(sumNode.path("data").path("docs").size() == 1, "docs");
        String sumId = sumNode.path("stepId").asText();
        String sumSha = sumNode.path("data").path("sha256").asText();
        require(store.count() == before + 1, "summarize записан");

        CallResult save = tools.save(Map.of("parentStepId", sumId));
        JsonNode saveNode = JSON.readTree(save.text());
        require(!save.error(), "save: " + save.text());
        require("OK".equals(saveNode.path("status").asText()), "save OK");
        String file = saveNode.path("data").path("file").asText();
        require(Files.exists(Path.of(file)), "файл не создан: " + file);
        require(sumSha.equals(saveNode.path("data").path("sha256").asText()),
                "хеш файла не совпал с выжимкой");
        String saveId = saveNode.path("stepId").asText();

        StepRecord record = store.findById(saveId).orElseThrow();
        require("doc-brief".equals(record.process()), "process в записи");
        require(sumId.equals(record.parentStepId()), "parent в записи");
        require(record.inputJson().contains("parentStepId"), "вход в записи");
        require(record.outputJson().contains("sha256"), "выход в записи");
        require(record.canProceed(), "save canProceed");
        require(record.durationMs() >= 0, "duration");

        int after = store.count();
        CallResult saveRepeat = tools.save(Map.of("parentStepId", sumId));
        JsonNode saveRepeatNode = JSON.readTree(saveRepeat.text());
        require(saveId.equals(saveRepeatNode.path("stepId").asText()), "save reused id");
        require(saveRepeatNode.path("reused").asBoolean(), "save reused");
        require(store.count() == after, "save повтор не создаёт запись");
    }

    private static void brokenChainChecks(PipelineTools tools, StepStore store) throws IOException {
        CallResult search = tools.search(Map.of("process", "doc-brief",
                "topic", "годовой отчёт"));
        JsonNode searchNode = JSON.readTree(search.text());
        require("OK".equals(searchNode.path("status").asText()), "отчёт найден");
        CallResult summarize = tools.summarize(Map.of("parentStepId",
                searchNode.path("stepId").asText()));
        JsonNode sumNode = JSON.readTree(summarize.text());
        require(summarize.error(), "выжимка отчёта — ошибка");
        require("ERROR".equals(sumNode.path("status").asText()), "ERROR статус");
        require(!sumNode.path("canProceed").asBoolean(), "ERROR не пропускает дальше");
        require(sumNode.path("comment").asText().contains("60 000"), "символы в комментарии");
        require(sumNode.path("comment").asText().contains("20 000"), "лимит в комментарии");
        int before = store.count();
        CallResult save = tools.save(Map.of("parentStepId", sumNode.path("stepId").asText()));
        require(save.error(), "save на ERROR — отказ");
        require(store.count() == before, "отказ save не создаёт запись");
    }

    private static void corruptedParentChecks(PipelineTools tools, StepStore store)
            throws IOException {
        StepRecord badSearch = new StepRecord("bad-search", "doc-brief", null, "search",
                "idem-bad-search", "{}", "{\"count\":1,\"items\":[]}", "OK", true,
                "найдено", Instant.now().toString(), 1);
        store.insert(badSearch);
        CallResult badSum = tools.summarize(Map.of("parentStepId", "bad-search"));
        require(badSum.error(), "пустые items — ошибка");
        require(JSON.readTree(badSum.text()).path("comment").asText().contains("неполные"),
                "комментарий неполных данных");

        StepRecord badSummary = new StepRecord("bad-summary", "doc-brief", "bad-search",
                "summarize", "idem-bad-summary", "{}", "{}", "OK", true, "выжимка",
                Instant.now().toString(), 1);
        store.insert(badSummary);
        CallResult badSave = tools.save(Map.of("parentStepId", "bad-summary"));
        require(badSave.error(), "пустая выжимка — ошибка");
        require(JSON.readTree(badSave.text()).path("comment").asText().contains("неполные"),
                "комментарий неполной выжимки");
    }

    private static void failingSaveCheck(Path dir, Corpus corpus) throws IOException {
        StepStore failingStore = new StepStore(dir.resolve("failing.db").toString());
        FileStore broken = (name, data) -> {
            throw new IOException("нет прав записи");
        };
        PipelineTools tools = new PipelineTools(corpus, failingStore, broken);
        CallResult search = tools.search(Map.of("process", "doc-brief", "topic", "память агента"));
        String searchId = JSON.readTree(search.text()).path("stepId").asText();
        CallResult summarize = tools.summarize(Map.of("parentStepId", searchId));
        String sumId = JSON.readTree(summarize.text()).path("stepId").asText();
        CallResult save = tools.save(Map.of("parentStepId", sumId));
        JsonNode node = JSON.readTree(save.text());
        require(save.error(), "сбой записи — ошибка");
        require("ERROR".equals(node.path("status").asText()), "сбой записи ERROR");
        require(node.path("comment").asText().contains("Ошибка записи"), "комментарий записи");
        require("{}".equals(failingStore.findById(node.path("stepId").asText()).orElseThrow()
                .outputJson()), "у сбоя нет файла в данных");

        Path readonly = dir.resolve("readonly");
        Files.createDirectories(readonly);
        readonly.toFile().setWritable(false);
        try {
            StepStore roStore = new StepStore(dir.resolve("readonly.db").toString());
            PipelineTools ro = new PipelineTools(corpus, roStore,
                    new VolumeFileStore(readonly));
            String roSearch = JSON.readTree(ro.search(Map.of("process", "doc-brief",
                    "topic", "память агента")).text()).path("stepId").asText();
            String roSummary = JSON.readTree(ro.summarize(Map.of("parentStepId", roSearch))
                    .text()).path("stepId").asText();
            CallResult roSave = ro.save(Map.of("parentStepId", roSummary));
            require(roSave.error(), "запись в каталог без прав — ошибка");
            String comment = JSON.readTree(roSave.text()).path("comment").asText();
            require(comment.contains("нет прав") || comment.contains("каталог недоступен"),
                    "причина записи: " + comment);
        } finally {
            readonly.toFile().setWritable(true);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
