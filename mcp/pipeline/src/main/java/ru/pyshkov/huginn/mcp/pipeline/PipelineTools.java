package ru.pyshkov.huginn.mcp.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Три шага цепочки: поиск, выжимка, сохранение. Шаг знает только родителя:
 * принимает данные, обрабатывает, пишет запись и выставляет флаг перехода.
 */
public final class PipelineTools {

    public static final String SEARCH = "search";
    public static final String SUMMARIZE = "summarize";
    public static final String SAVE = "save_to_file";

    static final int MAX_TOPIC = 200;
    static final int DEFAULT_LIMIT = 3;
    static final int MAX_LIMIT = 5;
    static final int MAX_DOC_CHARS = 20_000;
    static final String PROCESS_PATTERN = "[a-z0-9-]{1,32}";

    private static final int MAX_SENTENCE = 200;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Corpus corpus;
    private final StepStore store;
    private final FileStore files;

    public PipelineTools(Corpus corpus, StepStore store, FileStore files) {
        this.corpus = corpus;
        this.store = store;
        this.files = files;
    }

    public synchronized CallResult search(Map<String, Object> arguments) {
        try {
            String process = text(arguments, "process");
            if (process == null || !process.matches(PROCESS_PATTERN)) {
                return failure(null, SEARCH, null,
                        "Ошибка: процесс не задан или неверен");
            }
            String topic = text(arguments, "topic");
            if (topic == null || topic.isBlank()) {
                return failure(process, SEARCH, null, "Ошибка: тема не задана");
            }
            if (topic.length() > MAX_TOPIC) {
                return failure(process, SEARCH, null,
                        "Ошибка: тема длиннее " + MAX_TOPIC + " символов");
            }
            int limit = Math.max(1, Math.min(MAX_LIMIT,
                    integer(arguments == null ? null : arguments.get("limit"), DEFAULT_LIMIT)));
            String normalized = Corpus.normalizeTopic(topic);
            String idem = sha("search|" + process + "|" + normalized + "|" + limit);
            Optional<StepRecord> existing = store.findByIdem(idem);
            if (existing.isPresent()) {
                return envelope(existing.get(), true);
            }
            long started = System.nanoTime();
            List<Document> found = corpus.search(topic, limit);
            String status = found.isEmpty() ? StepStore.EMPTY : StepStore.OK;
            String comment = found.isEmpty()
                    ? "по теме «" + normalized + "» документов не найдено"
                    : "найдено документов: " + found.size();
            ObjectNode output = JSON.createObjectNode();
            output.put("count", found.size());
            ArrayNode items = output.putArray("items");
            for (Document document : found) {
                ObjectNode item = items.addObject();
                item.put("id", document.id());
                item.put("title", document.title());
                item.put("chars", document.chars());
                item.put("text", document.text());
            }
            StepRecord record = new StepRecord(UUID.randomUUID().toString(), process, null,
                    SEARCH, idem, argsJson(arguments), output.toString(), status,
                    StepStore.OK.equals(status), comment, Instant.now().toString(),
                    millis(started));
            store.insert(record);
            return envelope(record, false);
        } catch (RuntimeException | IOException e) {
            return failure(null, SEARCH, null, "Ошибка: " + message(e));
        }
    }

    public synchronized CallResult summarize(Map<String, Object> arguments) {
        try {
            String parentId = text(arguments, "parentStepId");
            if (parentId == null || parentId.isBlank()) {
                return failure(null, SUMMARIZE, null,
                        "Ошибка: не передан предыдущий шаг");
            }
            StepRecord parent = store.findById(parentId).orElse(null);
            if (parent == null) {
                return failure(null, SUMMARIZE, parentId,
                        "Ошибка: шаг " + parentId + " не найден");
            }
            if (!SEARCH.equals(parent.tool())) {
                return failure(parent.process(), SUMMARIZE, parentId,
                        "Ошибка: предыдущий шаг должен быть " + SEARCH);
            }
            if (!parent.canProceed()) {
                return failure(parent.process(), SUMMARIZE, parentId,
                        "Шаг " + SUMMARIZE + " невозможен: шаг " + parent.tool()
                                + " в статусе " + parent.status()
                                + (parent.comment() == null ? "" : ": " + parent.comment()));
            }
            String process = parent.process();
            String idem = sha(SUMMARIZE + "|" + process + "|" + parentId);
            Optional<StepRecord> existing = store.findByIdem(idem);
            if (existing.isPresent()) {
                return envelope(existing.get(), true);
            }
            long started = System.nanoTime();
            JsonNode full = JSON.readTree(parent.outputJson());
            List<JsonNode> documents = new ArrayList<>();
            full.path("items").forEach(documents::add);
            boolean incomplete = !full.path("items").isArray() || documents.isEmpty()
                    || documents.stream().anyMatch(document ->
                    !document.hasNonNull("text") || document.path("text").asText().isBlank());
            if (incomplete) {
                return failure(process, SUMMARIZE, parentId,
                        "Ошибка: данные предыдущего шага неполные (нет документов с текстом)");
            }
            for (JsonNode document : documents) {
                int chars = document.path("chars").asInt();
                if (chars > MAX_DOC_CHARS) {
                    String comment = "документ «" + document.path("title").asText() + "»: "
                            + number(chars) + " символов, лимит " + number(MAX_DOC_CHARS);
                    StepRecord record = new StepRecord(UUID.randomUUID().toString(), process,
                            parentId, SUMMARIZE, idem, argsJson(arguments), "{}",
                            StepStore.ERROR, false, comment, Instant.now().toString(),
                            millis(started));
                    store.insert(record);
                    return envelope(record, false);
                }
            }
            StringBuilder summary = new StringBuilder();
            for (JsonNode document : documents) {
                if (!summary.isEmpty()) {
                    summary.append('\n');
                }
                summary.append("• ").append(document.path("title").asText())
                        .append(": ").append(firstSentence(document.path("text").asText()));
            }
            String text = summary.toString();
            ObjectNode output = JSON.createObjectNode();
            ArrayNode ids = output.putArray("docs");
            documents.forEach(document -> ids.add(document.path("id").asText()));
            output.put("chars", text.length());
            output.put("sha256", sha(text));
            output.put("text", text);
            String comment = "выжимка по документам: " + documents.size()
                    + ", " + text.length() + " символов";
            StepRecord record = new StepRecord(UUID.randomUUID().toString(), process, parentId,
                    SUMMARIZE, idem, argsJson(arguments), output.toString(), StepStore.OK,
                    true, comment, Instant.now().toString(), millis(started));
            store.insert(record);
            return envelope(record, false);
        } catch (RuntimeException | IOException e) {
            return failure(null, SUMMARIZE, null, "Ошибка: " + message(e));
        }
    }

    public synchronized CallResult save(Map<String, Object> arguments) {
        try {
            String parentId = text(arguments, "parentStepId");
            if (parentId == null || parentId.isBlank()) {
                return failure(null, SAVE, null, "Ошибка: не передан предыдущий шаг");
            }
            StepRecord parent = store.findById(parentId).orElse(null);
            if (parent == null) {
                return failure(null, SAVE, parentId, "Ошибка: шаг " + parentId + " не найден");
            }
            if (!SUMMARIZE.equals(parent.tool())) {
                return failure(parent.process(), SAVE, parentId,
                        "Ошибка: предыдущий шаг должен быть " + SUMMARIZE);
            }
            if (!parent.canProceed()) {
                return failure(parent.process(), SAVE, parentId,
                        "Шаг " + SAVE + " невозможен: шаг " + parent.tool()
                                + " в статусе " + parent.status()
                                + (parent.comment() == null ? "" : ": " + parent.comment()));
            }
            String process = parent.process();
            String idem = sha(SAVE + "|" + process + "|" + parentId);
            Optional<StepRecord> existing = store.findByIdem(idem);
            if (existing.isPresent()) {
                return envelope(existing.get(), true);
            }
            long started = System.nanoTime();
            JsonNode data = JSON.readTree(parent.outputJson());
            String text = data.path("text").asText("");
            String expected = data.path("sha256").asText("");
            if (text.isBlank() || expected.isBlank()) {
                return failure(process, SAVE, parentId,
                        "Ошибка: данные предыдущего шага неполные (нет выжимки)");
            }
            String stepId = UUID.randomUUID().toString();
            String name = "brief-" + stepId.replace("-", "").substring(0, 8) + ".md";
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            Path file;
            try {
                file = files.write(name, bytes);
            } catch (IOException e) {
                String comment = "Ошибка записи файла: " + ioMessage(e);
                StepRecord record = new StepRecord(stepId, process, parentId, SAVE, idem,
                        argsJson(arguments), "{}", StepStore.ERROR, false, comment,
                        Instant.now().toString(), millis(started));
                store.insert(record);
                return envelope(record, false);
            }
            String actual = sha(bytes);
            ObjectNode output = JSON.createObjectNode();
            output.put("file", file.toString());
            output.put("bytes", bytes.length);
            output.put("sha256", actual);
            String comment = actual.equals(expected)
                    ? "файл сохранён: " + bytes.length + " байт"
                    : "файл сохранён, но хеш отличается от выжимки";
            StepRecord record = new StepRecord(stepId, process, parentId, SAVE, idem,
                    argsJson(arguments), output.toString(), StepStore.OK, true, comment,
                    Instant.now().toString(), millis(started));
            store.insert(record);
            return envelope(record, false);
        } catch (RuntimeException | IOException e) {
            return failure(null, SAVE, null, "Ошибка: " + message(e));
        }
    }

    private CallResult envelope(StepRecord record, boolean reused) throws IOException {
        ObjectNode node = JSON.createObjectNode();
        node.put("stepId", record.stepId());
        node.put("process", record.process());
        node.put("parentStepId", record.parentStepId());
        node.put("tool", record.tool());
        node.put("status", record.status());
        node.put("canProceed", record.canProceed());
        node.put("comment", record.comment());
        node.put("reused", reused);
        node.put("durationMs", record.durationMs());
        node.set("data", compact(record.tool(), JSON.readTree(record.outputJson())));
        return new CallResult(JSON.writeValueAsString(node),
                StepStore.ERROR.equals(record.status()));
    }

    private static JsonNode compact(String tool, JsonNode full) {
        ObjectNode data = JSON.createObjectNode();
        if (SEARCH.equals(tool)) {
            data.put("count", full.path("count").asInt());
            ArrayNode items = data.putArray("items");
            full.path("items").forEach(item -> {
                ObjectNode copy = items.addObject();
                copy.put("id", item.path("id").asText());
                copy.put("title", item.path("title").asText());
                copy.put("chars", item.path("chars").asInt());
            });
        } else if (SUMMARIZE.equals(tool)) {
            data.set("docs", full.path("docs"));
            data.put("chars", full.path("chars").asInt());
            data.put("sha256", full.path("sha256").asText());
        } else {
            full.fields().forEachRemaining(entry -> data.set(entry.getKey(), entry.getValue()));
        }
        return data;
    }

    private static CallResult failure(String process, String tool, String parentStepId,
                                      String comment) {
        ObjectNode node = JSON.createObjectNode();
        node.put("stepId", (String) null);
        node.put("process", process);
        node.put("parentStepId", parentStepId);
        node.put("tool", tool);
        node.put("status", StepStore.ERROR);
        node.put("canProceed", false);
        node.put("comment", comment);
        node.put("reused", false);
        node.put("durationMs", 0);
        node.set("data", JSON.createObjectNode());
        return new CallResult(node.toString(), true);
    }

    private static String firstSentence(String text) {
        String value = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        int cut = -1;
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (symbol == '.' || symbol == '!' || symbol == '?') {
                cut = i + 1;
                break;
            }
        }
        String sentence = cut > 0 ? value.substring(0, cut) : value;
        if (sentence.length() > MAX_SENTENCE) {
            sentence = sentence.substring(0, MAX_SENTENCE).strip() + "…";
        }
        return sentence;
    }

    private static String text(Map<String, Object> arguments, String key) {
        if (arguments == null) {
            return null;
        }
        Object value = arguments.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString().strip();
        return text.isEmpty() ? null : text;
    }

    private static int integer(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.strip());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String argsJson(Map<String, Object> arguments) throws IOException {
        return JSON.writeValueAsString(arguments == null ? Map.of() : new LinkedHashMap<>(arguments));
    }

    private static String number(long value) {
        return String.format(java.util.Locale.ROOT, "%,d", value).replace(',', ' ');
    }

    private static long millis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    private static String sha(String text) {
        return sha(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 недоступен", e);
        }
    }

    private static String ioMessage(IOException error) {
        String text = error.getMessage();
        String reason = error instanceof java.nio.file.FileSystemException fileError
                ? fileError.getReason() : null;
        if (reason == null || reason.isBlank()) {
            reason = error instanceof java.nio.file.AccessDeniedException
                    ? "нет прав записи" : null;
        }
        if (reason == null || reason.isBlank()) {
            reason = error instanceof java.nio.file.FileSystemException
                    ? "каталог недоступен для записи" : null;
        }
        if (reason != null && !reason.isBlank()) {
            return (text == null || text.isBlank() ? "" : text + ": ") + reason;
        }
        return text == null || text.isBlank() ? error.getClass().getSimpleName() : text;
    }

    private static String message(Throwable error) {
        String text = error.getMessage();
        return text == null || text.isBlank() ? error.getClass().getSimpleName() : text;
    }
}
