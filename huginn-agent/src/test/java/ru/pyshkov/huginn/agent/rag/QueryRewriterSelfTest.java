package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Самотест {@link QueryRewriter}: успех, очистка, пустой ответ, ошибка и таймаут. */
public final class QueryRewriterSelfTest {

    private static final String QUESTION = "Как адаптер Ollama собирает collectToolCalls?";

    public static void main(String[] args) {
        successfulCallUsesSearchPurpose();
        quotesAndBackticksAreStripped();
        unchangedAnswerIsNotMarkedChanged();
        emptyAnswerFallsBackToQuestion();
        exceptionFallsBackToQuestion();
        timeoutFallsBackToQuestion();
        preserveExactTokensKeepsTechnicalTokens();
        preserveExactTokensIsIdempotent();
        preserveExactTokensIgnoresPlainTextAndEmpty();
        constructorIsChecked();
        System.out.println("QueryRewriterSelfTest OK");
    }

    private static void successfulCallUsesSearchPurpose() {
        FakeModel model = new FakeModel();
        model.answer = "collectToolCalls Ollama потоковый ответ";
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);

        QueryRewriter.Rewritten rewritten = rewriter.rewrite(QUESTION);
        require(rewritten.error() == null, "ошибка: " + rewritten.error());
        require(rewritten.query().equals("collectToolCalls Ollama потоковый ответ"),
                "запрос: " + rewritten.query());
        require(rewritten.changed(), "изменение не отмечено");

        require(model.commands.size() == 1, "вызовов модели: " + model.commands.size());
        ChatCommand command = model.commands.get(0);
        require(command.temperature() == 0.0, "temperature: " + command.temperature());
        require(command.maxTokens() == 60, "maxTokens: " + command.maxTokens());
        require(!command.stream(), "stream включён");
        require(command.tools().isEmpty(), "tools не пусты");
        require("rag-rewrite".equals(command.purpose()), "purpose: " + command.purpose());
        require(command.messages().size() == 2, "сообщений: " + command.messages().size());
        require(command.messages().get(0).role() == Role.SYSTEM, "нет system-сообщения");
        require(command.messages().get(0).content().contains("поисковый запрос"),
                "system-промпт: " + command.messages().get(0).content());
        require(command.messages().get(1).role() == Role.USER, "нет user-сообщения");
        require(QUESTION.equals(command.messages().get(1).content()), "вопрос не передан");
    }

    private static void quotesAndBackticksAreStripped() {
        FakeModel model = new FakeModel();
        model.answer = "`краткий поисковый запрос`\nпояснение модели";
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);
        QueryRewriter.Rewritten rewritten = rewriter.rewrite(QUESTION);
        require("краткий поисковый запрос".equals(rewritten.query()),
                "очистка: " + rewritten.query());
        require(rewritten.error() == null, "ошибка: " + rewritten.error());

        model.answer = "  \"версия 0.1.11\"  ";
        rewritten = rewriter.rewrite(QUESTION);
        require("версия 0.1.11".equals(rewritten.query()),
                "кавычки: " + rewritten.query());
    }

    private static void unchangedAnswerIsNotMarkedChanged() {
        FakeModel model = new FakeModel();
        model.answer = QUESTION;
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);
        QueryRewriter.Rewritten rewritten = rewriter.rewrite(QUESTION);
        require(!rewritten.changed(), "ложное изменение");
        require(rewritten.error() == null, "ошибка: " + rewritten.error());
    }

    private static void emptyAnswerFallsBackToQuestion() {
        FakeModel model = new FakeModel();
        model.answer = "   ";
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);
        QueryRewriter.Rewritten rewritten = rewriter.rewrite(QUESTION);
        require(QUESTION.equals(rewritten.query()), "не исходный вопрос: " + rewritten.query());
        require(!rewritten.changed(), "ложное изменение");
        require(rewritten.error() != null, "нет причины");
    }

    private static void exceptionFallsBackToQuestion() {
        FakeModel model = new FakeModel();
        model.failure = new IllegalStateException("модель недоступна");
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);
        QueryRewriter.Rewritten rewritten = rewriter.rewrite(QUESTION);
        require(QUESTION.equals(rewritten.query()), "не исходный вопрос: " + rewritten.query());
        require(!rewritten.changed(), "ложное изменение");
        require(rewritten.error() != null && rewritten.error().contains("модель недоступна"),
                "причина: " + rewritten.error());
    }

    private static void timeoutFallsBackToQuestion() {
        FakeModel model = new FakeModel();
        model.delayMillis = 2_000;
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofMillis(50), 60);
        long startedAt = System.nanoTime();
        QueryRewriter.Rewritten rewritten = rewriter.rewrite(QUESTION);
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;
        require(QUESTION.equals(rewritten.query()), "не исходный вопрос: " + rewritten.query());
        require(!rewritten.changed(), "ложное изменение");
        require(rewritten.error() != null && rewritten.error().contains("Таймаут"),
                "причина: " + rewritten.error());
        require(elapsedMillis < 1_500, "таймаут не сработал: " + elapsedMillis + " мс");
    }

    private static void preserveExactTokensKeepsTechnicalTokens() {
        String original = "Как в запросе Ollama передаются tool_calls и версия 0.1.11?";
        String rewritten = "Ollama запрос передача";
        String preserved = QueryRewriter.preserveExactTokens(original, rewritten);
        require(preserved.startsWith(rewritten), "база изменена: " + preserved);
        require(preserved.contains("tool_calls"), "tool_calls потерян: " + preserved);
        require(preserved.contains("0.1.11"), "версия потеряна: " + preserved);
        require(preserved.indexOf("tool_calls") < preserved.indexOf("0.1.11"),
                "порядок токенов: " + preserved);
        require(preserved.indexOf("Ollama") == preserved.lastIndexOf("Ollama"),
                "Ollama задублирован: " + preserved);
        require(!preserved.contains("Как") && !preserved.contains("запросе"),
                "русские слова добавлены: " + preserved);
    }

    private static void preserveExactTokensIsIdempotent() {
        String original = "Как в запросе Ollama передаются tool_calls и версия 0.1.11?";
        String preserved = QueryRewriter.preserveExactTokens(original, "Ollama запрос передача");
        String again = QueryRewriter.preserveExactTokens(original, preserved);
        require(again.equals(preserved), "повторный вызов добавил токены: " + again);

        String caseAware = QueryRewriter.preserveExactTokens("Tool_Calls в ответе", "tool_calls поиск");
        require(caseAware.equals("tool_calls поиск"),
                "регистр не учтён при сравнении: " + caseAware);
    }

    private static void preserveExactTokensIgnoresPlainTextAndEmpty() {
        String russian = QueryRewriter.preserveExactTokens("Как устроена крепость?",
                "устройство крепости");
        require(russian.equals("устройство крепости"),
                "русский вопрос изменён: " + russian);

        String shortToken = QueryRewriter.preserveExactTokens("язык Go", "поиск");
        require(shortToken.equals("поиск"), "короткий токен добавлен: " + shortToken);

        require("".equals(QueryRewriter.preserveExactTokens("", "")), "пустые строки");
        require("".equals(QueryRewriter.preserveExactTokens("tool_calls", "")),
                "пустая переформулировка дополнена");
        require("Ollama".equals(QueryRewriter.preserveExactTokens("", "Ollama")),
                "пустой вопрос изменён");
        require(QueryRewriter.preserveExactTokens(null, "Ollama").equals("Ollama"),
                "null-вопрос");
        require(QueryRewriter.preserveExactTokens("tool_calls", null) == null,
                "null-переформулировка");
    }

    private static void constructorIsChecked() {
        FakeModel model = new FakeModel();
        expectIllegal(() -> new QueryRewriter(null, Duration.ofSeconds(1), 60));
        expectIllegal(() -> new QueryRewriter(model, null, 60));
        expectIllegal(() -> new QueryRewriter(model, Duration.ZERO, 60));
        expectIllegal(() -> new QueryRewriter(model, Duration.ofSeconds(1), 0));
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(1), 60);
        QueryRewriter.Rewritten blank = rewriter.rewrite(" ");
        require(blank.error() != null && !blank.changed(), "пустой вопрос не обработан");
    }

    private static void expectIllegal(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            require(e.getMessage() != null && !e.getMessage().isBlank(), "пустое сообщение");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeModel implements ModelPort {

        final List<ChatCommand> commands = new CopyOnWriteArrayList<>();
        volatile String answer = "краткий запрос";
        volatile RuntimeException failure;
        volatile long delayMillis;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("переформулировка прервана", e);
                }
            }
            if (failure != null) {
                throw failure;
            }
            return new ChatResult(answer, List.of(), "stop", null);
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
