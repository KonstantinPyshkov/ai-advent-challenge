package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.runtime.SummaryService;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProfileStore;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.UserProfile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Самотест RAG-путей {@link AgentService}: очистка ответа и фиксированный отказ. */
public final class AgentServiceRagSelfTest {

    private static final String RAW = """
            Москва основана в 1147 году, и это подтверждается летописью.
            Источники:
            [1] data/a.md · Глава 1 · c1
            Цитаты:
            [1] «Москва основана в 1147 году, и это подтверждается летописью.»
            """;
    private static final String CLEAN =
            "Москва основана в 1147 году, и это подтверждается летописью.";
    private static final String SOURCES_ONLY = """
            Москва основана в 1147 году, и это подтверждается летописью.
            Источники:
            [1] data/a.md · Глава 1 · c1
            """;
    private static final String FIRST_NO_QUOTES = """
            Первый ответ.
            Источники:
            [1] data/a.md · Глава 1 · c1
            """;
    private static final String SECOND_NO_QUOTES = """
            Второй ответ.
            Источники:
            [1] data/a.md · Глава 1 · c1
            """;
    private static final String REPAIR_QUOTES = """
            Цитаты:
            [1] «Москва основана в 1147 году, и это подтверждается летописью.»
            """;
    private static final String MEMORY_ANSWER = """
            Цель — собрать отчёт.
            Источники:
            [M] память задачи · цель
            """;
    private static final String FACTS_JSON = "{\"проект\":\"Huginn\"}";
    private static final List<ScoredChunk> CHUNKS = List.of(
            new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Глава 1",
                    "Москва основана в 1147 году, и это подтверждается летописью. "
                            + "Город на реке.", 0.87));

    public static void main(String[] args) throws Exception {
        sendRagSavesCleanAnswerAndEvidence();
        quoteRepairMergesQuotes();
        quoteRepairWithoutQuotesBecomesRefusal();
        sendFixedDoesNotCallModel();
        memoryOnlyAnswerSkipsQuoteRepair();
        emptySourcesGoUsualRepairPath();
        refusalRetryUsesSecondAnswer();
        bothRefusalsKeepFirstRefusal();
        retryExceptionKeepsFirstRefusal();
        noRetryWhenFirstAnswerPresent();
        answerContentGoesToModelButNotHistory();
        blankAnswerContentKeepsPreviousBehavior();
        factsUseOriginalContent();
        fallbackOnlyWhenMemoryAnswerRequired();
        fallbackOnRefusalWhenMemoryAnswerRequired();
        observeUpdatesMemoryWithoutAnswer();
        System.out.println("AgentServiceRagSelfTest OK");
    }

    private static void sendRagSavesCleanAnswerAndEvidence() {
        FakeModel model = new FakeModel();
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s1"));
        AgentService service = service(store, model);

        List<AgentEvent> events = new ArrayList<>();
        RagTurnResult result = service.sendRag(
                "s1", "Когда основана Москва?", "RAG-ПРОМПТ", CHUNKS, events::add);

        require(model.calls == 1, "вызовов модели: " + model.calls);
        require(CLEAN.equals(result.turn().content()), "turn.content=" + result.turn().content());
        require(CLEAN.equals(result.answer().answer()), "answer=" + result.answer().answer());
        require(result.answer().quotes().size() == 1, "quotes=" + result.answer().quotes().size());
        require(result.answer().verifiedCount() == 1,
                "verified=" + result.answer().verifiedCount());
        require(result.answer().quotes().get(0).verified(), "цитата не подтверждена");
        require(result.answer().sources().size() == 1,
                "sources=" + result.answer().sources().size());
        require("c1".equals(result.answer().sources().get(0).chunkId()),
                "chunkId=" + result.answer().sources().get(0).chunkId());

        AgentSession saved = store.find("s1").orElseThrow();
        AgentMessage last = saved.messages().get(saved.messages().size() - 1);
        require(last.role() == Role.ASSISTANT, "последнее сообщение не assistant");
        require(CLEAN.equals(last.content()), "в истории сырой ответ: " + last.content());
        require(saved.messages().stream().noneMatch(message ->
                        message.content() != null && message.content().contains("Источники:")),
                "служебный блок сохранён в истории");
        require(model.commands.size() == 1, "команд модели: " + model.commands.size());
        require(system(model.commands.get(0)).contains("Ты Huginn"),
                "в RAG-ход не передан системный промпт");
        require(!system(model.commands.get(0)).contains("не более 280"),
                "RAG-ход получил short-клаузу");
    }

    private static void quoteRepairMergesQuotes() {
        FakeModel model = new FakeModel(SOURCES_ONLY, REPAIR_QUOTES);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s3"));
        AgentService service = service(store, model);

        List<AgentEvent> events = new ArrayList<>();
        RagTurnResult result = service.sendRag(
                "s3", "Когда основана Москва?", "RAG-ПРОМПТ", CHUNKS, events::add);

        require(model.calls == 2, "вызовов модели: " + model.calls);
        require(CLEAN.equals(result.answer().answer()),
                "ответ не взят из первого ответа: " + result.answer().answer());
        require(result.answer().sourcesPresent(), "потеряны источники первого ответа");
        require("c1".equals(result.answer().sources().get(0).chunkId()),
                "chunkId=" + result.answer().sources().get(0).chunkId());
        require(result.answer().quotesPresent(), "цитаты не появились после repair");
        require(result.answer().quotes().size() == 1,
                "quotes=" + result.answer().quotes().size());
        require(result.answer().verifiedCount() == 1,
                "verified=" + result.answer().verifiedCount());
        require(result.answer().unverifiedCount() == 0,
                "unverified=" + result.answer().unverifiedCount());
        require(CLEAN.equals(result.turn().content()),
                "turn.content=" + result.turn().content());
        require(events.stream().filter(event -> event instanceof AgentEvent.TurnFinished)
                        .count() == 1,
                "quote-only repair отправил SSE-события");
        require(model.commands.size() == 2, "команд модели: " + model.commands.size());
        String repairBlock = ragBlock(model.commands.get(1));
        require(repairBlock.contains("Ты уже дал ответ: " + CLEAN),
                "в repair нет готового ответа: " + repairBlock);
        require(repairBlock.contains("Верни только блок «Цитаты:»"),
                "в repair нет требования только цитат");
        require(repairBlock.contains("1–3 дословные цитаты"),
                "в repair нет требования 1–3 цитат");
        require(repairBlock.contains("без ответа и без блока источников"),
                "в repair не запрещены ответ и источники");
        AgentSession saved = store.find("s3").orElseThrow();
        require(CLEAN.equals(saved.messages().get(saved.messages().size() - 1).content()),
                "в истории не merged-ответ");
    }

    private static void quoteRepairWithoutQuotesBecomesRefusal() {
        FakeModel model = new FakeModel(FIRST_NO_QUOTES, SECOND_NO_QUOTES);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s4"));
        AgentService service = service(store, model);

        RagTurnResult result = service.sendRag(
                "s4", "Когда основана Москва?", "RAG-ПРОМПТ", CHUNKS, event -> {
                });

        require(model.calls == 2, "вызовов модели: " + model.calls);
        require(result.answer().refusal(), "нет отказа после repair без цитат");
        require("no-answer".equals(result.answer().refusalReason()),
                "reason=" + result.answer().refusalReason());
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
        require(result.answer().quotes().isEmpty() && result.answer().sources().isEmpty(),
                "у отказа есть блоки");
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(result.turn().content()),
                "turn.content=" + result.turn().content());
        require(result.answer().parseError().contains("не дал цитат"),
                "причина не зафиксирована: " + result.answer().parseError());
        AgentSession saved = store.find("s4").orElseThrow();
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(
                        saved.messages().get(saved.messages().size() - 1).content()),
                "в истории не отказ");
    }

    private static void sendFixedDoesNotCallModel() {
        FakeModel model = new FakeModel();
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s2"));
        AgentService service = service(store, model);

        List<AgentEvent> events = new ArrayList<>();
        RagTurnResult result = service.sendFixed(
                "s2", "Сколько стоит путёвка на Марс?",
                RagPromptBuilder.THRESHOLD_REFUSAL, "threshold", events::add);

        require(model.calls == 0, "модель вызвана: " + model.calls);
        require(events.isEmpty(), "sendFixed эмитит события: " + events);
        require(result.answer().refusal(), "отказ не отмечен");
        require("threshold".equals(result.answer().refusalReason()),
                "reason=" + result.answer().refusalReason());
        require(RagPromptBuilder.THRESHOLD_REFUSAL.equals(result.turn().content()),
                "turn.content=" + result.turn().content());
        require(result.answer().sources().isEmpty() && result.answer().quotes().isEmpty(),
                "у отказа есть блоки");

        AgentSession saved = store.find("s2").orElseThrow();
        require("Сколько стоит путёвка на Марс?".equals(saved.title()),
                "title=" + saved.title());
        require(saved.messages().size() == 2, "messages=" + saved.messages().size());
        require(saved.messages().get(0).role() == Role.USER, "нет вопроса пользователя");
        require(saved.messages().get(1).role() == Role.ASSISTANT, "нет ответа ассистента");
        require(RagPromptBuilder.THRESHOLD_REFUSAL.equals(saved.messages().get(1).content()),
                "в истории не отказ");
    }

    private static void memoryOnlyAnswerSkipsQuoteRepair() {
        FakeModel model = new FakeModel(MEMORY_ANSWER);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s5"));
        AgentService service = service(store, model);

        RagTurnResult result = service.sendRag("s5", "Покажи память задачи", "RAG-ПРОМПТ",
                List.of(), false, event -> {
                });

        require(model.calls == 1, "quote-only repair вызван: " + model.calls);
        require(result.answer().memoryOnlySources(), "memoryOnlySources=false");
        require(result.answer().sources().size() == 1,
                "sources=" + result.answer().sources().size());
        require(!result.answer().refusal(), "ответ заменён отказом");
        require(result.answer().quotes().isEmpty(), "появились цитаты");
        require("Цель — собрать отчёт.".equals(result.turn().content()),
                "turn.content=" + result.turn().content());
        AgentSession saved = store.find("s5").orElseThrow();
        require("Цель — собрать отчёт.".equals(
                        saved.messages().get(saved.messages().size() - 1).content()),
                "в истории не итоговый ответ");
    }

    private static void emptySourcesGoUsualRepairPath() {
        FakeModel model = new FakeModel("Ответ без источников.", REPAIR_QUOTES);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s6"));
        AgentService service = service(store, model);

        RagTurnResult result = service.sendRag("s6", "Вопрос", "RAG-ПРОМПТ", CHUNKS,
                false, event -> {
                });

        require(model.calls == 2, "repair не выполнен: " + model.calls);
        require(!result.answer().memoryOnlySources(), "пустой список назван memory-only");
        require(result.answer().quotesPresent(), "цитаты не появились после repair");
        require(result.answer().quotes().size() == 1,
                "quotes=" + result.answer().quotes().size());
        require(result.answer().verifiedCount() == 1,
                "verified=" + result.answer().verifiedCount());
    }

    private static void refusalRetryUsesSecondAnswer() {
        FakeModel model = new FakeModel(RagPromptBuilder.CITATIONS_REFUSAL, RAW);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s11"));
        AgentService service = service(store, model);
        List<AgentEvent> events = new ArrayList<>();

        RagTurnResult result = service.sendRag("s11", "Что описывает config/mcp-servers.json?",
                "RAG-ПРОМПТ", CHUNKS, false, events::add);

        require(model.calls == 2, "вызовов модели: " + model.calls);
        require(!result.answer().refusal(), "остался отказ");
        require(CLEAN.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
        require(result.answer().sources().size() == 1,
                "sources=" + result.answer().sources().size());
        require("c1".equals(result.answer().sources().get(0).chunkId()),
                "chunkId=" + result.answer().sources().get(0).chunkId());
        require(result.answer().verifiedCount() == 1,
                "verified=" + result.answer().verifiedCount());
        require(CLEAN.equals(result.turn().content()),
                "turn.content=" + result.turn().content());
        require(events.stream().filter(event -> event instanceof AgentEvent.TurnFinished)
                        .count() == 1,
                "повтор отправил SSE-события");

        String retryBlock = ragBlock(model.commands.get(1));
        require(retryBlock.contains("RAG-ПРОМПТ"), "потерян исходный RAG-промпт");
        require(retryBlock.contains("Повтор: фрагменты относятся к вопросу"),
                "нет инструкции повтора: " + retryBlock);
        require(retryBlock.contains("Не возвращай отказ"),
                "нет запрета на отказ в повторе: " + retryBlock);
        AgentSession saved = store.find("s11").orElseThrow();
        require(CLEAN.equals(saved.messages().get(saved.messages().size() - 1).content()),
                "в истории не ответ повтора");
    }

    private static void bothRefusalsKeepFirstRefusal() {
        FakeModel model = new FakeModel(RagPromptBuilder.CITATIONS_REFUSAL);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s12"));
        AgentService service = service(store, model);

        RagTurnResult result = service.sendRag("s12", "Вопрос с контекстом", "RAG-ПРОМПТ",
                CHUNKS, false, event -> {
                });

        require(model.calls == 2, "вызовов модели: " + model.calls);
        require(result.answer().refusal(), "отказ потерян");
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
        require(result.answer().parseError().contains("Повтор при отказе"),
                "нет причины повтора: " + result.answer().parseError());
        require(result.answer().parseError().contains("снова"),
                "нет причины повторного отказа: " + result.answer().parseError());
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(result.turn().content()),
                "turn.content=" + result.turn().content());
    }

    private static void retryExceptionKeepsFirstRefusal() {
        FakeModel model = new FakeModel(RagPromptBuilder.CITATIONS_REFUSAL);
        model.failOnCall = 2;
        model.failure = new IllegalStateException("модель недоступна");
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s13"));
        AgentService service = service(store, model);

        RagTurnResult result = service.sendRag("s13", "Вопрос с контекстом", "RAG-ПРОМПТ",
                CHUNKS, false, event -> {
                });

        require(model.calls == 2, "вызовов модели: " + model.calls);
        require(result.answer().refusal(), "исключение отменило первый отказ");
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
        require(result.answer().parseError().contains("Повтор при отказе завершился ошибкой"),
                "нет причины ошибки: " + result.answer().parseError());
        require(result.answer().parseError().contains("модель недоступна"),
                "нет текста исключения: " + result.answer().parseError());
        require(RagPromptBuilder.CITATIONS_REFUSAL.equals(result.turn().content()),
                "turn.content=" + result.turn().content());
    }

    private static void noRetryWhenFirstAnswerPresent() {
        FakeModel model = new FakeModel(RAW);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s14"));
        AgentService service = service(store, model);

        RagTurnResult result = service.sendRag("s14", "Вопрос с контекстом", "RAG-ПРОМПТ",
                CHUNKS, false, event -> {
                });

        require(model.calls == 1, "лишний вызов модели: " + model.calls);
        require(!result.answer().refusal(), "ложный отказ");
        require(CLEAN.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
    }

    private static void answerContentGoesToModelButNotHistory() {
        FakeModel model = new FakeModel(RAW);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s15"));
        AgentService service = service(store, model);
        String original = "Цель — понять, как выбирали царя. Ограничение: только учебник. "
                + "Среди претендентов был Михаил Романов.";
        String restored = "Кто был избран царём в 1613 году?";

        RagTurnResult result = service.sendRag("s15", original, restored, "RAG-ПРОМПТ",
                CHUNKS, false, event -> {
                });

        require(model.calls == 1, "вызовов модели: " + model.calls);
        require(restored.equals(lastUser(model.commands.get(0))),
                "модель получила не восстановленный вопрос: "
                        + lastUser(model.commands.get(0)));
        require(CLEAN.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
        AgentSession saved = store.find("s15").orElseThrow();
        require(saved.messages().size() == 2, "messages=" + saved.messages().size());
        require(original.equals(saved.messages().get(0).content()),
                "в истории не исходная реплика: " + saved.messages().get(0).content());
        require(CLEAN.equals(saved.messages().get(1).content()),
                "в истории не очищенный ответ: " + saved.messages().get(1).content());
    }

    private static void blankAnswerContentKeepsPreviousBehavior() {
        FakeModel model = new FakeModel(RAW);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s16"));
        AgentService service = service(store, model);
        String original = "Когда основана Москва?";

        service.sendRag("s16", original, (String) null, "RAG-ПРОМПТ", CHUNKS, false,
                event -> {
                });
        require(original.equals(lastUser(model.commands.get(0))),
                "null answerContent изменил вопрос: " + lastUser(model.commands.get(0)));

        FakeModel same = new FakeModel(RAW);
        InMemoryConversationStore second = new InMemoryConversationStore();
        second.create(session("s17"));
        service(second, same).sendRag("s17", original, original, "RAG-ПРОМПТ", CHUNKS,
                false, event -> {
                });
        require(same.calls == 1, "вызовов модели: " + same.calls);
        require(original.equals(lastUser(same.commands.get(0))),
                "равный answerContent изменил вопрос");
        AgentSession saved = second.find("s17").orElseThrow();
        require(original.equals(saved.messages().get(0).content()),
                "в истории не исходная реплика");
    }

    private static void factsUseOriginalContent() {
        FakeModel model = new FakeModel(FACTS_JSON, RAW);
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(session("s18", "facts"));
        AgentService service = service(store, model);
        String original = "Цель — понять, как выбирали царя. "
                + "Ограничение: только учебник. Проект Huginn.";
        String restored = "Кто был избран царём в 1613 году?";

        RagTurnResult result = service.sendRag("s18", original, restored, "RAG-ПРОМПТ",
                CHUNKS, false, event -> {
                });

        require(model.calls == 2, "вызовов модели: " + model.calls);
        require("facts".equals(model.commands.get(0).purpose()),
                "purpose=" + model.commands.get(0).purpose());
        String factsUser = lastUser(model.commands.get(0));
        require(factsUser.contains(original),
                "факты извлечены не из исходного сообщения: " + factsUser);
        require(!factsUser.contains(restored),
                "в факты попал восстановленный вопрос: " + factsUser);
        require(restored.equals(lastUser(model.commands.get(1))),
                "ответчик получил не восстановленный вопрос");
        require(CLEAN.equals(result.answer().answer()),
                "answer=" + result.answer().answer());
        AgentSession saved = store.find("s18").orElseThrow();
        require("Huginn".equals(saved.facts().get("проект")),
                "facts=" + saved.facts());
        require(original.equals(saved.messages().get(0).content()),
                "в истории не исходная реплика");
    }

    private static String lastUser(ChatCommand command) {
        String content = "";
        for (AgentMessage message : command.messages()) {
            if (message.role() == Role.USER) {
                content = message.content();
            }
        }
        return content;
    }

    private static void fallbackOnlyWhenMemoryAnswerRequired() throws Exception {
        Path db = Files.createTempFile("huginn-agent-fallback-", ".db");
        try {
            MemoryService memory = memory(db);
            memory.applyExtracted("s7", Map.of("цель", List.of("Собрать отчёт")),
                    Instant.now(), null);
            FakeModel model = new FakeModel(RAW);
            InMemoryConversationStore store = new InMemoryConversationStore();
            store.create(session("s7"));
            AgentService service = service(store, model, memory);

            RagTurnResult normal = service.sendRag("s7", "Вопрос", "RAG-ПРОМПТ", CHUNKS,
                    false, event -> {
                    });
            require(CLEAN.equals(normal.answer().answer()),
                    "ответ заменён без флага: " + normal.answer().answer());
            require(!normal.answer().memoryOnlySources(), "документный ответ назван memory-only");
            require(normal.answer().parseError().isEmpty(),
                    "parseError без флага: " + normal.answer().parseError());

            RagTurnResult fallback = service.sendRag("s7", "Покажи память задачи",
                    "RAG-ПРОМПТ", CHUNKS, true, event -> {
                    });
            require(fallback.answer().memoryOnlySources(),
                    "fallback не дал memory-источники");
            require("Цель: Собрать отчёт".equals(fallback.answer().answer()),
                    "fallback answer=" + fallback.answer().answer());
            require(fallback.answer().parseError().contains("запасным ответом"),
                    "причина fallback не записана: " + fallback.answer().parseError());
            require(fallback.answer().sources().size() == 1,
                    "sources=" + fallback.answer().sources().size());
            require(model.calls == 2, "вызовов модели: " + model.calls);
            AgentSession saved = store.find("s7").orElseThrow();
            require("Цель: Собрать отчёт".equals(
                            saved.messages().get(saved.messages().size() - 1).content()),
                    "в историю попал не fallback");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void fallbackOnRefusalWhenMemoryAnswerRequired() throws Exception {
        Path db = Files.createTempFile("huginn-agent-refusal-", ".db");
        try {
            MemoryService memory = memory(db);
            memory.applyExtracted("s9", Map.of("цель", List.of("Собрать отчёт")),
                    Instant.now(), null);
            FakeModel model = new FakeModel(RagPromptBuilder.CITATIONS_REFUSAL);
            InMemoryConversationStore store = new InMemoryConversationStore();
            store.create(session("s9"));
            AgentService service = service(store, model, memory);

            RagTurnResult result = service.sendRag("s9", "Покажи память задачи",
                    "RAG-ПРОМПТ", CHUNKS, true, event -> {
                    });

            require(!result.answer().refusal(), "отказ остался");
            require("Цель: Собрать отчёт".equals(result.answer().answer()),
                    "answer=" + result.answer().answer());
            require(result.answer().memoryOnlySources(), "нет memory-источников");
            // Первый отказ + ровно один повтор, тоже отказ, затем memory-fallback.
            require(model.calls == 2, "вызовов модели: " + model.calls);
            require(result.answer().parseError().contains("Повтор при отказе"),
                    "нет причины повтора: " + result.answer().parseError());
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void observeUpdatesMemoryWithoutAnswer() throws Exception {
        Path db = Files.createTempFile("huginn-agent-observe-", ".db");
        try {
            MemoryService memory = memory(db);
            FakeModel model = new FakeModel("{\"цель\":\"Собрать отчёт\"}");
            InMemoryConversationStore store = new InMemoryConversationStore();
            store.create(session("s10", "dialogue"));
            AgentService service = service(store, model, memory);

            AgentSession observed = service.observe("s10", "Цель — собрать отчёт.");

            require(model.calls == 1, "вызовов модели: " + model.calls);
            require("facts".equals(model.commands.get(0).purpose()),
                    "purpose=" + model.commands.get(0).purpose());
            require(observed.messages().isEmpty(), "появились сообщения: "
                    + observed.messages().size());
            require("Собрать отчёт".equals(memory.preview("s10").current().get("цель")),
                    "память не обновлена: " + memory.preview("s10").current());
            AgentSession saved = store.find("s10").orElseThrow();
            require(saved.messages().isEmpty(), "сохранены сообщения");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static MemoryService memory(Path db) {
        return new MemoryService(new SqliteMemoryStore(db.toString()),
                MemoryPolicy.defaults(), Clock.systemDefaultZone());
    }

    private static AgentService service(InMemoryConversationStore store, FakeModel model) {
        return service(store, model, null);
    }

    private static AgentService service(InMemoryConversationStore store, FakeModel model,
                                        MemoryService memory) {
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                model, ToolCatalog.ofLocal(List.of()), Clock.systemDefaultZone(),
                DefaultAgentRuntime.systemPrompt("short"), AgentSettings.defaults(),
                null, null, null, null, 40);
        return new AgentService(store, runtime, model,
                new SummaryService(model, 10, 10),
                new FactsService(model),
                memory,
                new ProfileService(new FakeProfileStore()));
    }

    private static AgentSession session(String id) {
        return session(id, "full");
    }

    private static AgentSession session(String id, String strategy) {
        return new AgentSession(id, "Новый чат", Mode.LOCAL, "fake", strategy,
                List.of(), Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
    }

    private static String system(ChatCommand command) {
        return command.messages().stream()
                .filter(message -> message.role() == Role.SYSTEM
                        && "system".equals(message.id()))
                .map(AgentMessage::content)
                .findFirst()
                .orElse("");
    }

    private static String ragBlock(ChatCommand command) {
        return command.messages().stream()
                .filter(message -> "rag-context".equals(message.id()))
                .map(AgentMessage::content)
                .findFirst()
                .orElse("");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeModel implements ModelPort {

        private final List<ChatCommand> commands = new ArrayList<>();
        private final List<String> responses;
        private int calls;
        private int failOnCall = -1;
        private RuntimeException failure;

        private FakeModel(String... responses) {
            this.responses = List.of(responses);
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, false, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            String content = responses.isEmpty()
                    ? RAW : responses.get(Math.min(calls, responses.size() - 1));
            calls++;
            commands.add(command);
            if (calls == failOnCall && failure != null) {
                throw failure;
            }
            return new ChatResult(content, List.of(), "stop", null);
        }
    }

    private static final class FakeProfileStore implements ProfileStore {

        private UserProfile active;

        @Override
        public List<UserProfile> list() {
            return active == null ? List.of() : List.of(active);
        }

        @Override
        public Optional<UserProfile> find(String id) {
            return active != null && id != null && id.equals(active.id())
                    ? Optional.of(active) : Optional.empty();
        }

        @Override
        public Optional<UserProfile> active() {
            return Optional.ofNullable(active);
        }

        @Override
        public UserProfile save(UserProfile profile) {
            active = profile;
            return active;
        }

        @Override
        public void activate(String id) {
            // один профиль в тесте
        }

        @Override
        public void delete(String id) {
            if (active != null && id != null && id.equals(active.id())) {
                active = null;
            }
        }
    }
}
