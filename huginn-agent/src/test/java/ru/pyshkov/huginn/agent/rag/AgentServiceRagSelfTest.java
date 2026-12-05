package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.runtime.SummaryService;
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
    private static final List<ScoredChunk> CHUNKS = List.of(
            new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Глава 1",
                    "Москва основана в 1147 году, и это подтверждается летописью. "
                            + "Город на реке.", 0.87));

    public static void main(String[] args) {
        sendRagSavesCleanAnswerAndEvidence();
        quoteRepairMergesQuotes();
        quoteRepairWithoutQuotesBecomesRefusal();
        sendFixedDoesNotCallModel();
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

    private static AgentService service(InMemoryConversationStore store, FakeModel model) {
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                model, ToolCatalog.ofLocal(List.of()), Clock.systemDefaultZone(),
                DefaultAgentRuntime.systemPrompt("short"), AgentSettings.defaults(),
                null, null, null, null, 40);
        return new AgentService(store, runtime, model,
                new SummaryService(model, 10, 10),
                new FactsService(model),
                null,
                new ProfileService(new FakeProfileStore()));
    }

    private static AgentSession session(String id) {
        return new AgentSession(id, "Новый чат", Mode.LOCAL, "fake", "full",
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
