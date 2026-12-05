package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Прогон контрольных вопросов RAG-проверки: валидация по индексу, два ответа
 * модели на вопрос, детерминированная оценка по фактам, классификация ошибок
 * и сохранение отчёта в JSON.
 *
 * <p>Для каждого вопроса эмбеддинг вычисляется один раз. Поиск выполняется
 * в Qdrant-коллекции основной стратегии ({@code collection}) и в дополнительной
 * коллекции {@code fixedCollection}; {@code strategy} используется для валидации
 * по локальному индексу и в отчёте. Сначала вызывается модель без RAG, затем
 * с RAG; оба вызова идут с {@code temperature=0}, {@code maxTokens=300}, пустыми
 * tools/stop и {@code purpose="rag-eval"}. Полные тексты чанков в отчёт не
 * попадают.</p>
 */
public final class RagEvaluation {

    /** Фаза прогресса: вопрос обработан. */
    public static final String PHASE_QUESTION = "question";

    private static final int MAX_TOKENS = 300;
    private static final String PURPOSE = "rag-eval";
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** Тип ошибки RAG-ответа. */
    public enum ErrorType {
        /** Ответ неверен, якорь не попал в topK: не нашли нужный фрагмент. */
        SEARCH,
        /** Ответ неверен, якорь попал в topK: нашли, но сгенерировали неверно. */
        GENERATION,
        /** Ответ верен. */
        NONE
    }

    /**
     * Найденный чанк в отчёте, без полного текста.
     *
     * @param chunkId идентификатор чанка
     * @param title   заголовок
     * @param section раздел
     * @param score   близость
     */
    public record TopChunk(String chunkId, String title, String section, double score) {
    }

    /**
     * Строка отчёта по одному вопросу.
     *
     * @param id             идентификатор вопроса
     * @param question       текст вопроса
     * @param source         ожидаемый источник
     * @param expected       ожидаемый ответ
     * @param anchorHit      якорь найден в topK структурной выдачи
     * @param fixedAnchorHit якорь найден в topK fixed-выдачи
     * @param noRagAnswer    ответ без RAG
     * @param ragAnswer      ответ с RAG
     * @param noRagCorrect   ответ без RAG содержит все группы фактов
     * @param ragCorrect     ответ с RAG содержит все группы фактов
     * @param errorType      классификация ошибки RAG-ответа
     * @param anchorChunkId  id чанка с якорем из локального индекса
     * @param topChunks      topK структурной выдачи без текстов
     */
    public record Row(String id,
                      String question,
                      String source,
                      String expected,
                      boolean anchorHit,
                      boolean fixedAnchorHit,
                      String noRagAnswer,
                      String ragAnswer,
                      boolean noRagCorrect,
                      boolean ragCorrect,
                      ErrorType errorType,
                      String anchorChunkId,
                      List<TopChunk> topChunks) {

        public Row {
            topChunks = topChunks == null ? List.of() : List.copyOf(topChunks);
        }
    }

    /**
     * Сводка прогона.
     *
     * @param total            всего вопросов
     * @param ragCorrect       верных ответов с RAG
     * @param noRagCorrect     верных ответов без RAG
     * @param searchHits       вопросов, где якорь попал в topK структурной выдачи
     * @param searchMisses     вопросов, где якорь не попал в topK (независимо от ответа)
     * @param generationMisses неверных ответов при найденном якоре
     * @param fixedSearchHits  вопросов, где якорь попал в topK fixed-выдачи
     */
    public record Summary(int total,
                          int ragCorrect,
                          int noRagCorrect,
                          int searchHits,
                          int searchMisses,
                          int generationMisses,
                          int fixedSearchHits) {

        /**
         * Неверные ответы, у которых якорь не попал в topK.
         *
         * <p>По определению {@code searchErrors + generationMisses = total - ragCorrect}.
         * Может отличаться от {@link #searchMisses()}, если верный ответ был получен
         * без попадания якоря.</p>
         */
        public int searchErrors() {
            return total - ragCorrect - generationMisses;
        }
    }

    /**
     * Сведения об индексе, по которому шла проверка.
     *
     * @param strategy имя стратегии
     * @param chunks   число чанков стратегии
     */
    public record IndexInfo(String strategy, int chunks) {
    }

    /**
     * Полный отчёт прогона.
     *
     * @param generatedAt момент создания в ISO-8601
     * @param model       id модели
     * @param strategy    стратегия поиска
     * @param topK        число фрагментов
     * @param index       сведения об индексе
     * @param questions   строки по вопросам
     * @param summary     сводка
     */
    public record Report(String generatedAt,
                         String model,
                         String strategy,
                         int topK,
                         IndexInfo index,
                         List<Row> questions,
                         Summary summary) {

        public Report {
            questions = questions == null ? List.of() : List.copyOf(questions);
        }
    }

    /**
     * Событие прогресса.
     *
     * @param index       номер обработанного вопроса, начиная с 1
     * @param total       всего вопросов
     * @param phase       фаза обработки
     * @param questionId  идентификатор вопроса
     */
    public record Progress(int index, int total, String phase, String questionId) {
    }

    private final ModelPort model;
    private final RagRetriever retriever;
    private final DocumentIndexStore store;
    private final String strategy;
    private final String collection;
    private final String fixedCollection;
    private final int topK;
    private final Path resultsPath;
    private final RagPromptBuilder promptBuilder = new RagPromptBuilder();

    /**
     * Создаёт прогон.
     *
     * @param model           модель для ответов
     * @param retriever       RAG-поиск
     * @param store           локальный индекс
     * @param strategy        основная стратегия, например {@code structural}
     * @param collection      Qdrant-коллекция основной стратегии, например
     *                        {@code huginn_structural}
     * @param fixedCollection коллекция fixed-выдачи
     * @param topK            число фрагментов
     * @param resultsPath     путь к JSON-отчёту
     */
    public RagEvaluation(ModelPort model, RagRetriever retriever, DocumentIndexStore store,
                         String strategy, String collection, String fixedCollection,
                         int topK, Path resultsPath) {
        if (model == null) {
            throw new IllegalArgumentException("Модель обязательна");
        }
        if (retriever == null) {
            throw new IllegalArgumentException("RAG-поиск обязателен");
        }
        if (store == null) {
            throw new IllegalArgumentException("Хранилище индекса обязательно");
        }
        if (strategy == null || strategy.isBlank()) {
            throw new IllegalArgumentException("Стратегия индекса обязательна");
        }
        if (collection == null || collection.isBlank()) {
            throw new IllegalArgumentException("Коллекция основной стратегии обязательна");
        }
        if (fixedCollection == null || fixedCollection.isBlank()) {
            throw new IllegalArgumentException("Коллекция fixed обязательна");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK должен быть положительным: " + topK);
        }
        if (resultsPath == null || resultsPath.toString().isBlank()) {
            throw new IllegalArgumentException("Путь к результатам обязателен");
        }
        this.model = model;
        this.retriever = retriever;
        this.store = store;
        this.strategy = strategy;
        this.collection = collection;
        this.fixedCollection = fixedCollection;
        this.topK = topK;
        this.resultsPath = resultsPath;
    }

    /**
     * Выполняет прогон всех вопросов.
     *
     * <p>Сначала все вопросы валидируются по индексу. Только после успешной
     * валидации начинаются вызовы эмбеддингов и модели.</p>
     *
     * @param questions вопросы в порядке прогона
     * @param progress  необязательный приёмник прогресса
     * @return отчёт, который также сохранён в {@code resultsPath}
     * @throws RagEvalException если валидация, вызовы модели или сохранение не удались
     * @throws RagException     если не удался эмбеддинг или поиск
     */
    public Report run(List<RagEvalQuestion> questions, Consumer<Progress> progress) {
        if (questions == null) {
            throw new IllegalArgumentException("Список вопросов обязателен");
        }
        List<RagEvalQuestion> list = List.copyOf(questions);
        RagEvalValidator validator = new RagEvalValidator(store, strategy);
        List<RagEvalValidator.Validated> validated = validator.validate(list);

        List<Row> rows = new ArrayList<>(list.size());
        int total = list.size();
        for (int position = 0; position < total; position++) {
            RagEvalQuestion question = list.get(position);
            RagEvalValidator.Validated checked = validated.get(position);

            float[] vector = embed(question);
            List<ScoredChunk> structural = limit(search(question, vector, collection));
            List<ScoredChunk> fixed = limit(search(question, vector, fixedCollection));

            String noRagAnswer = ask(question, promptBuilder.withoutContext());
            String ragAnswer = ask(question, promptBuilder.withContext(structural));

            boolean noRagCorrect = factsPresent(noRagAnswer, question);
            boolean ragCorrect = factsPresent(ragAnswer, question);
            boolean anchorHit = containsAnchor(structural, question.anchor());
            boolean fixedAnchorHit = containsAnchor(fixed, question.anchor());
            ErrorType errorType = ragCorrect
                    ? ErrorType.NONE
                    : anchorHit ? ErrorType.GENERATION : ErrorType.SEARCH;

            rows.add(new Row(question.id(), question.question(), question.source(),
                    question.expected(), anchorHit, fixedAnchorHit, noRagAnswer, ragAnswer,
                    noRagCorrect, ragCorrect, errorType, checked.chunk().chunkId(),
                    topChunks(structural)));

            if (progress != null) {
                progress.accept(new Progress(position + 1, total, PHASE_QUESTION, question.id()));
            }
        }

        Report report = new Report(Instant.now().toString(), modelId(), strategy, topK,
                new IndexInfo(strategy, chunkCount()), List.copyOf(rows), summarize(rows, total));
        save(report);
        return report;
    }

    /**
     * Загружает последний сохранённый отчёт.
     *
     * @param path путь к JSON-отчёту
     * @return отчёт
     * @throws IllegalArgumentException если путь не задан
     * @throws RagEvalException        если файл не найден, не читается или содержит
     *                                 некорректный JSON
     */
    public static Report load(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь к результатам RAG-проверки обязателен");
        }
        if (!Files.exists(path)) {
            throw new RagEvalException("Файл результатов RAG-проверки не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new RagEvalException("Путь к результатам RAG-проверки не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RagEvalException("Не удалось прочитать файл результатов RAG-проверки "
                    + path + ": " + e.getMessage(), e);
        }
        try {
            Report report = MAPPER.readValue(json, Report.class);
            if (report == null) {
                throw new RagEvalException("Файл результатов RAG-проверки пуст: " + path);
            }
            if (report.index() == null || report.summary() == null) {
                throw new RagEvalException("Файл результатов RAG-проверки не содержит "
                        + "обязательных полей index/summary: " + path);
            }
            return report;
        } catch (RagEvalException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new RagEvalException("Некорректный JSON в файле результатов RAG-проверки "
                    + path + ": " + e.getOriginalMessage(), e);
        } catch (RuntimeException e) {
            throw new RagEvalException("Некорректные данные в файле результатов RAG-проверки "
                    + path + ": " + message(e), e);
        }
    }

    private float[] embed(RagEvalQuestion question) {
        float[] vector;
        try {
            vector = retriever.embed(question.question());
        } catch (RuntimeException e) {
            throw new RagException("вопрос " + question.id()
                    + ": не удалось получить эмбеддинг: " + message(e), e);
        }
        if (vector == null || vector.length == 0) {
            throw new RagException("вопрос " + question.id() + ": эмбеддинг вопроса пуст");
        }
        return vector;
    }

    private List<ScoredChunk> search(RagEvalQuestion question, float[] vector, String collection) {
        try {
            return retriever.search(vector, collection);
        } catch (RuntimeException e) {
            throw new RagException("вопрос " + question.id() + ": поиск в коллекции "
                    + collection + " не удался: " + message(e), e);
        }
    }

    private String ask(RagEvalQuestion question, String systemPrompt) {
        ChatCommand command = new ChatCommand(
                List.of(
                        new AgentMessage("rag-eval-system", Role.SYSTEM, systemPrompt,
                                List.of(), null, null, null, Instant.now()),
                        new AgentMessage("rag-eval-user", Role.USER, question.question(),
                                List.of(), null, null, null, Instant.now())),
                List.of(), 0.0, MAX_TOKENS, false, List.of(), PURPOSE);
        ChatResult result;
        try {
            result = model.chat(command);
        } catch (RuntimeException e) {
            throw new RagEvalException("вопрос " + question.id()
                    + ": вызов модели не удался: " + message(e), e);
        }
        if (result == null) {
            throw new RagEvalException("вопрос " + question.id()
                    + ": модель вернула null вместо ответа");
        }
        return result.content() == null ? "" : result.content().strip();
    }

    private List<ScoredChunk> limit(List<ScoredChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return List.of();
        }
        List<ScoredChunk> found = new ArrayList<>(chunks.size());
        for (ScoredChunk chunk : chunks) {
            if (chunk != null) {
                found.add(chunk);
            }
        }
        if (found.size() > topK) {
            found = found.subList(0, topK);
        }
        return List.copyOf(found);
    }

    private static boolean factsPresent(String answer, RagEvalQuestion question) {
        for (List<String> group : question.facts()) {
            boolean found = false;
            for (String alternative : group) {
                if (RagText.contains(answer, alternative)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsAnchor(List<ScoredChunk> chunks, String anchor) {
        for (ScoredChunk chunk : chunks) {
            if (RagText.contains(chunk.text(), anchor)) {
                return true;
            }
        }
        return false;
    }

    private static List<TopChunk> topChunks(List<ScoredChunk> chunks) {
        List<TopChunk> top = new ArrayList<>(chunks.size());
        for (ScoredChunk chunk : chunks) {
            top.add(new TopChunk(chunk.chunkId(), chunk.title(), chunk.section(), chunk.score()));
        }
        return List.copyOf(top);
    }

    private static Summary summarize(List<Row> rows, int total) {
        int ragCorrect = 0;
        int noRagCorrect = 0;
        int searchHits = 0;
        int generationMisses = 0;
        int fixedSearchHits = 0;
        for (Row row : rows) {
            if (row.ragCorrect()) {
                ragCorrect++;
            }
            if (row.noRagCorrect()) {
                noRagCorrect++;
            }
            if (row.anchorHit()) {
                searchHits++;
            }
            if (!row.ragCorrect() && row.anchorHit()) {
                generationMisses++;
            }
            if (row.fixedAnchorHit()) {
                fixedSearchHits++;
            }
        }
        return new Summary(total, ragCorrect, noRagCorrect, searchHits,
                total - searchHits, generationMisses, fixedSearchHits);
    }

    private int chunkCount() {
        try {
            List<IndexedChunk> chunks = store.readChunks(strategy);
            return chunks == null ? 0 : chunks.size();
        } catch (RuntimeException e) {
            throw new RagEvalException("Не удалось прочитать чанки стратегии "
                    + strategy + ": " + message(e), e);
        }
    }

    private String modelId() {
        try {
            ModelDescriptor descriptor = model.descriptor();
            if (descriptor != null && descriptor.id() != null && !descriptor.id().isBlank()) {
                return descriptor.id();
            }
        } catch (RuntimeException ignored) {
            // Отчёт всё равно должен сохраниться, если модель не отдала описание.
        }
        return "unknown";
    }

    private void save(Report report) {
        Path parent = resultsPath.toAbsolutePath().getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(resultsPath.toFile(), report);
        } catch (IOException e) {
            throw new RagEvalException("Не удалось сохранить результаты RAG-проверки в "
                    + resultsPath + ": " + e.getMessage(), e);
        }
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }
}
