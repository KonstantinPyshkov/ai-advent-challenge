package ru.pyshkov.huginn.agent.rag.control;

import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/** Самотест одного контрольного запроса: ретраи, отказ, ловушки, метрики. */
public final class RagControlRunnerSelfTest {

    private static final String SOURCE = "data/documents/book.md";
    private static final String SECTION = "Раздел 1";
    private static final String ANCHOR = "всадник с копьём";

    private static final ScoredChunk C1 = new ScoredChunk("c1", "structural", SOURCE,
            "book", SECTION,
            "На копейках был изображён всадник с копьём. Это серебряная монета.",
            0.91);
    private static final ScoredChunk C2 = new ScoredChunk("c2", "structural", SOURCE,
            "book", "Раздел 2", "Полушка — четверть копейки.", 0.72);

    private static final String VALID = "{\"answer\":\"На копейках был всадник с копьём, "
            + "полушка — четверть копейки.\",\"refused\":false,"
            + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
            + "\",\"section\":\"" + SECTION + "\",\"chunkId\":\"c1\"}],"
            + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}";

    private static final String REFUSAL = "{\"answer\":\"Не знаю. Уточните вопрос: "
            + "в найденных фрагментах нет прямого ответа.\",\"refused\":true,"
            + "\"sources\":[],\"citations\":[]}";

    private static final String INVALID = "{\"answer\":\"oops\"}";

    private static final String VALID_C2 = "{\"answer\":\"На копейках был всадник с копьём, "
            + "полушка — четверть копейки.\",\"refused\":false,"
            + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
            + "\",\"section\":\"Раздел 2\",\"chunkId\":\"c2\"}],"
            + "\"citations\":[{\"n\":1,\"quote\":\"Полушка\"}]}";

    public static void main(String[] args) {
        retriesUntilValid();
        refusalOnKnowledgeRetried();
        refusalOnKnowledgeFinal();
        trapHallucination();
        trapRefusal();
        trapInvalidJsonRetried();
        reducedMode();
        modelError();
        tightContext();
        estimatedPrompt();
        factsAndAnchorMisses();
        System.out.println("RagControlRunnerSelfTest OK");
    }

    private static void retriesUntilValid() {
        FakeModel model = new FakeModel(List.of(INVALID, VALID), 123, 7, true);
        FakeRetriever retriever = new FakeRetriever(List.of(C1, C2));
        RagControlResult result = runner(model, retriever, config(2, 600), 8192)
                .run(question(), false);

        require(result.attempts().size() == 2, "attempts: " + result.attempts().size());
        require(result.retries() == 1, "retries: " + result.retries());
        require(result.finalValid(), "finalValid");
        require(result.correct(), "correct");
        require(!result.invalid(), "invalid");
        require(!result.refused(), "refused");
        require(model.commands.size() == 2, "вызовов модели: " + model.commands.size());
        require(!result.attempts().get(0).formatValid(), "первая попытка валидна");
        require(!result.attempts().get(0).errors().isEmpty(), "нет ошибок первой попытки");
        require(result.attempts().get(1).formatValid(), "вторая попытка невалидна");
        checkCommand(model.commands.get(0), 600, 8192);
        String repair = model.commands.get(1).messages().get(0).content();
        require(repair.contains("Ошибки предыдущей попытки"),
                "нет repair-заголовка: " + repair);
        require(repair.contains("Верни только исправленный JSON"),
                "нет repair-инструкции");
        require(result.anchorHit(), "anchorHit");
        require(result.factsInTopK(), "factsInTopK");
        require(result.fitsContext(), "fitsContext");
        require(!result.truncated(), "truncated");
        require(result.latencyMs() >= 0, "latency");
        require(result.totalLatencyMs() >= result.latencyMs(), "totalLatency");
    }

    private static void refusalOnKnowledgeRetried() {
        FakeModel model = new FakeModel(List.of(REFUSAL, VALID), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).run(question(), false);
        require(result.attempts().size() == 2, "refusal retry attempts");
        require(result.retries() == 1, "refusal retries");
        require(result.finalValid() && result.correct(), "refusal retry correct");
        require(model.commands.get(1).messages().get(0).content()
                        .contains("Фрагменты содержат ответ"),
                "нет refusal repair");
    }

    private static void refusalOnKnowledgeFinal() {
        FakeModel model = new FakeModel(List.of(REFUSAL, REFUSAL, REFUSAL), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).run(question(), false);
        require(result.finalValid(), "два отказа: finalValid");
        require(result.refused(), "два отказа: refused");
        require(!result.correct(), "два отказа: correct");
        require(result.attempts().size() == 3, "два отказа: attempts");
        require(result.retries() == 2, "два отказа: retries");
    }

    private static void trapHallucination() {
        FakeModel model = new FakeModel(List.of(VALID), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).runTrap(trap());
        require(result.trap(), "trap flag");
        require(result.finalValid(), "trap hallucination finalValid");
        require(!result.refused(), "trap hallucination refused");
        require(!result.correct(), "trap hallucination correct");
        require(result.hallucinated(), "trap hallucination hallucinated");
        require(result.attempts().size() == 1, "ловушку за ответ не ретраят");
    }

    private static void trapRefusal() {
        FakeModel model = new FakeModel(List.of(REFUSAL), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).runTrap(trap());
        require(result.correct(), "trap refusal correct");
        require(!result.hallucinated(), "trap refusal hallucinated");
        require(result.attempts().size() == 1, "trap refusal attempts");
    }

    private static void trapInvalidJsonRetried() {
        FakeModel model = new FakeModel(List.of(INVALID, REFUSAL), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).runTrap(trap());
        require(result.attempts().size() == 2, "trap invalid retry attempts");
        require(result.correct(), "trap invalid retry correct");
    }

    private static void reducedMode() {
        FakeModel model = new FakeModel(List.of(VALID), 123, 7, true);
        FakeRetriever retriever = new FakeRetriever(List.of(C1, C2));
        RagControlResult result = runner(model, retriever, config(2, 600), 8192)
                .run(question(), true);
        require("reduced".equals(result.phase()), "phase: " + result.phase());
        require(result.topK() == 2, "reduced topK: " + result.topK());
        require(result.chunks().size() == 2, "reduced chunks: " + result.chunks().size());
        require(retriever.limits.equals(List.of(2)), "лимит поиска: " + retriever.limits);
        require(result.correct(), "reduced correct");
    }

    private static void modelError() {
        FakeModel model = new FakeModel(List.of(new RuntimeException("boom")), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).run(question(), false);
        require(result.invalid(), "model error invalid");
        require(!result.finalValid(), "model error finalValid");
        require(!result.correct(), "model error correct");
        require(result.attempts().size() == 1, "model error attempts");
        require(result.error() != null && result.error().contains("boom"),
                "model error text: " + result.error());
        require(result.attempts().get(0).error() != null, "attempt error");
    }

    private static void tightContext() {
        FakeModel model = new FakeModel(List.of(VALID), 8000, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).run(question(), false);
        require(result.promptTokens() == 8000, "promptTokens: " + result.promptTokens());
        require(!result.fitsContext(), "fitsContext должен быть false");
    }

    private static void estimatedPrompt() {
        FakeModel model = new FakeModel(List.of(VALID), 0, 0, false);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C1, C2)),
                config(2, 600), 8192).run(question(), false);
        require(result.promptEstimated(), "promptEstimated");
        require(result.promptTokens() > 0, "оценка токенов: " + result.promptTokens());
        require(result.attempts().get(0).estimated(), "attempt estimated");
    }

    private static void factsAndAnchorMisses() {
        FakeModel model = new FakeModel(List.of(VALID_C2), 123, 7, true);
        RagControlResult result = runner(model, new FakeRetriever(List.of(C2)),
                config(2, 600), 8192).run(question(), false);
        require(!result.anchorHit(), "anchorHit без якоря не должен быть true");
        require(!result.factsInTopK(), "factsInTopK без всадника не должен быть true");
    }

    private static void checkCommand(ChatCommand command, int maxTokens, int numCtx) {
        require("rag-control".equals(command.purpose()), "purpose: " + command.purpose());
        require(command.temperature() == 0.0, "temperature");
        require(command.maxTokens() == maxTokens, "maxTokens: " + command.maxTokens());
        require(command.stream(), "stream");
        require(command.tools().isEmpty(), "tools");
        require(command.stop().isEmpty(), "stop");
        require(command.options() != null, "options");
        require(command.options().json(), "JSON-режим не включён");
        require(command.options().numCtx() != null && command.options().numCtx() == numCtx,
                "numCtx: " + command.options().numCtx());
        require(command.messages().size() == 2, "messages");
        require(command.messages().get(0).role() == Role.SYSTEM, "SYSTEM");
        require(command.messages().get(1).role() == Role.USER, "USER");
    }

    private static RagControlRunner runner(FakeModel model, FakeRetriever retriever,
                                           RagControlConfig config, int numCtx) {
        return new RagControlRunner(model, retriever, config, "huginn_structural", numCtx);
    }

    private static RagControlConfig config(int maxRetries, int maxOutputTokens) {
        return new RagControlConfig(true, "config/day28/rag-eval.json",
                "config/day28/rag-traps.json", "data/day28/control-local.json",
                "data/day28/control-cloud.json", 5, 2, maxRetries, maxOutputTokens,
                "strict-json-v1", null);
    }

    private static RagControlQuestion question() {
        return new RagControlQuestion("q1", "Что было на копейках?", SOURCE, ANCHOR,
                "Всадник с копьём и полушка",
                List.of(List.of("всадник с копьём"), List.of("полушка")),
                null, "c1", "book");
    }

    private static RagControlTrap trap() {
        return new RagControlTrap("t1", "Как называлось перемирие 1658 года?",
                "Тема", "Ответа нет");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeRetriever implements RagControlRetriever {

        private final List<ScoredChunk> results;
        private final List<Integer> limits = new ArrayList<>();

        private FakeRetriever(List<ScoredChunk> results) {
            this.results = results;
        }

        @Override
        public float[] embed(String question) {
            return new float[]{0.1f, 0.2f};
        }

        @Override
        public List<ScoredChunk> search(float[] vector, String collection, int limit) {
            limits.add(limit);
            return results.subList(0, Math.min(limit, results.size()));
        }
    }

    private static final class FakeModel implements ModelPort {

        private final Deque<Object> replies = new ArrayDeque<>();
        private final int promptTokens;
        private final int completionTokens;
        private final boolean withUsage;
        private final List<ChatCommand> commands = new ArrayList<>();

        private FakeModel(List<Object> replies, int promptTokens, int completionTokens,
                          boolean withUsage) {
            this.replies.addAll(replies);
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.withUsage = withUsage;
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake-model", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return chat(command, event -> {
            });
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            commands.add(command);
            if (replies.isEmpty()) {
                throw new AssertionError("очередь ответов модели пуста");
            }
            Object reply = replies.removeFirst();
            if (reply instanceof RuntimeException error) {
                throw error;
            }
            String text = (String) reply;
            if (!text.isEmpty()) {
                events.accept(new AgentEvent.ModelDelta(text));
            }
            if (!withUsage) {
                return new ChatResult(text, List.of(), "stop", null, null);
            }
            ModelMetrics metrics = new ModelMetrics(0, 0, 0, 0, 10, promptTokens,
                    completionTokens, 8192, "fake-model", null, 0);
            Usage usage = new Usage(promptTokens, completionTokens, null, 25L, metrics);
            events.accept(new AgentEvent.UsageUpdated(usage));
            return new ChatResult(text, List.of(), "stop", usage, metrics);
        }
    }
}
