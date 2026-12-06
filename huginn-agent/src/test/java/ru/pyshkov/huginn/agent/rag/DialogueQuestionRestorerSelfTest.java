package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Самотест {@link DialogueQuestionRestorer}: восстановление, пустая история,
 * ошибка, таймаут, очистка ответа, лимит истории и точные токены.
 */
public final class DialogueQuestionRestorerSelfTest {

    private static final String QUESTION = "а как это настроить?";

    public static void main(String[] args) {
        restoresIncompleteQuestion();
        emptyHistoryDoesNotCallModel();
        errorFallsBackToQuestion();
        timeoutFallsBackToQuestion();
        quotesAndLineBreaksAreCleaned();
        unchangedAnswerIsNotMarkedChanged();
        historyIsLimitedAndTruncated();
        preambleIsStripped();
        copiedMetaIsStripped();
        metaOnlyAnswerFallsBack();
        mixedTopicsStayAnchoredToCurrentQuestion();
        firstMessageMetaClauseIsRemoved();
        lastQuestionSentenceIsTaken();
        metaWithoutQuestionFallsBack();
        plainFullQuestionIsUnchanged();
        constructorIsChecked();
        System.out.println("DialogueQuestionRestorerSelfTest OK");
    }

    private static void restoresIncompleteQuestion() {
        FakeModel model = new FakeModel();
        model.answer = "Как включить стриминг в адаптере Ollama?";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Хочу настроить адаптер Ollama"),
                        assistant("Для этого нужно включить стриминг.")),
                "Цель: настроить адаптер Ollama\nОграничения: локальный запуск", QUESTION);

        require(restored.error() == null, "ошибка: " + restored.error());
        require("Как включить стриминг в адаптере Ollama?".equals(restored.question()),
                "вопрос: " + restored.question());
        require(restored.changed(), "изменение не отмечено");
        require(model.commands.size() == 1, "вызовов модели: " + model.commands.size());

        ChatCommand command = model.commands.get(0);
        require(command.temperature() == 0.0, "temperature: " + command.temperature());
        require(command.maxTokens() == 42, "maxTokens: " + command.maxTokens());
        require(!command.stream(), "stream включён");
        require(command.tools().isEmpty(), "tools не пусты");
        require("rag-restore".equals(command.purpose()), "purpose: " + command.purpose());
        require(command.messages().size() == 2, "сообщений: " + command.messages().size());
        require(command.messages().get(0).role() == Role.SYSTEM, "нет system-сообщения");
        String system = command.messages().get(0).content();
        require(system.contains("самодостаточный"), "system-промпт: " + system);
        require(system.contains("одной строкой"), "system-промпт: " + system);
        require(system.contains("точные имена"), "system-промпт: " + system);
        require(command.messages().get(1).role() == Role.USER, "нет user-сообщения");
        String user = command.messages().get(1).content();
        require(user.contains("Память задачи:"), "нет блока памяти: " + user);
        require(user.contains("Цель: настроить адаптер Ollama"), "нет цели: " + user);
        require(user.contains("Пользователь: Хочу настроить адаптер Ollama"),
                "нет реплики пользователя: " + user);
        require(user.contains("Ассистент: Для этого нужно включить стриминг."),
                "нет реплики ассистента: " + user);
        require(user.contains("Текущее сообщение: " + QUESTION),
                "нет текущего сообщения: " + user);
    }

    private static void emptyHistoryDoesNotCallModel() {
        FakeModel model = new FakeModel();
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(), "", QUESTION);
        require(QUESTION.equals(restored.question()),
                "вопрос изменён: " + restored.question());
        require(!restored.changed(), "ложное изменение");
        require(restored.error() == null, "ошибка: " + restored.error());
        require(model.commands.isEmpty(), "модель вызвана: " + model.commands.size());

        DialogueQuestionRestorer.Restored nullHistory = restorer.restore(null, null, QUESTION);
        require(QUESTION.equals(nullHistory.question()), "null-история изменила вопрос");
        require(model.commands.isEmpty(), "модель вызвана на null-истории");
    }

    private static void errorFallsBackToQuestion() {
        FakeModel model = new FakeModel();
        model.failure = new IllegalStateException("модель недоступна");
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Привет")), "", QUESTION);
        require(QUESTION.equals(restored.question()), "не исходный вопрос: " + restored.question());
        require(!restored.changed(), "ложное изменение");
        require(restored.error() != null && restored.error().contains("модель недоступна"),
                "причина: " + restored.error());
    }

    private static void timeoutFallsBackToQuestion() {
        FakeModel model = new FakeModel();
        model.delayMillis = 2_000;
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofMillis(50), 42);
        long startedAt = System.nanoTime();
        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Привет")), "", QUESTION);
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;
        require(QUESTION.equals(restored.question()), "не исходный вопрос: " + restored.question());
        require(!restored.changed(), "ложное изменение");
        require(restored.error() != null && restored.error().contains("Таймаут"),
                "причина: " + restored.error());
        require(elapsedMillis < 1_500, "таймаут не сработал: " + elapsedMillis + " мс");
    }

    private static void quotesAndLineBreaksAreCleaned() {
        FakeModel model = new FakeModel();
        model.answer = "«`Как включить стриминг в Ollama?`»\nпояснение модели";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Привет")), "", QUESTION);
        require("Как включить стриминг в Ollama?".equals(restored.question()),
                "очистка: " + restored.question());
        require(restored.error() == null, "ошибка: " + restored.error());

        model.answer = "   ";
        DialogueQuestionRestorer.Restored empty = restorer.restore(
                List.of(user("Привет")), "", QUESTION);
        require(QUESTION.equals(empty.question()), "пустой ответ изменил вопрос");
        require(empty.error() != null, "нет причины пустого ответа");
    }

    private static void unchangedAnswerIsNotMarkedChanged() {
        FakeModel model = new FakeModel();
        model.answer = QUESTION;
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Привет")), "", QUESTION);
        require(!restored.changed(), "ложное изменение");
        require(restored.error() == null, "ошибка: " + restored.error());
    }

    private static void historyIsLimitedAndTruncated() {
        FakeModel model = new FakeModel();
        List<AgentMessage> history = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            history.add(index % 2 == 0
                    ? user("Сообщение " + index)
                    : assistant("Ответ " + index));
        }
        history.add(user("НАЧАЛО " + "а".repeat(700) + " ХВОСТ"));
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        restorer.restore(history, "", QUESTION);

        String user = model.commands.get(0).messages().get(1).content();
        require(!user.contains("Сообщение 0"), "история не обрезана до 10: " + user);
        require(!user.contains("Сообщение 2"), "история не обрезана до 10: " + user);
        require(user.contains("Ответ 3"), "потеряна последняя реплика: " + user);
        require(user.contains("НАЧАЛО"), "нет начала длинной реплики: " + user);
        require(!user.contains("ХВОСТ"), "длинная реплика не обрезана до 600: " + user);
    }

    private static void preambleIsStripped() {
        FakeModel model = new FakeModel();
        model.answer = "Опираясь только на параграфы учебника по истории России XVII века, "
                + "какой пролив открыл Семён Дежнёв в 1648 году?";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Расскажи про Дежнёва")),
                "Цель: разобраться в экспедиции 1648 года\nОграничения: только учебник",
                "Какой пролив он открыл?");

        require(restored.error() == null, "ошибка: " + restored.error());
        require("какой пролив открыл Семён Дежнёв в 1648 году?".equals(restored.question()),
                "вводная фраза не срезана: " + restored.question());
        require(restored.changed(), "изменение не отмечено");
    }

    private static void copiedMetaIsStripped() {
        FakeModel model = new FakeModel();
        model.answer = "Цель: собрать отчёт. Ограничения: до 12 человек. "
                + "Уточнили, что ночёвка в палатках. "
                + "Какой пролив открыл Семён Дежнёв в 1648 году?";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Расскажи про Дежнёва")), "", "Какой пролив он открыл?");

        require(restored.error() == null, "ошибка: " + restored.error());
        require("Какой пролив открыл Семён Дежнёв в 1648 году?".equals(restored.question()),
                "цель/ограничения скопированы в вопрос: " + restored.question());
    }

    private static void metaOnlyAnswerFallsBack() {
        FakeModel model = new FakeModel();
        model.answer = "Опираясь только на предоставленные фрагменты, "
                + "не выходя за рамки периода.";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Расскажи про Дежнёва")), "Цель: разобраться",
                "Какой пролив он открыл?");

        require("Какой пролив он открыл?".equals(restored.question()),
                "вместо отката принята вводная фраза: " + restored.question());
        require(!restored.changed(), "ложное изменение");
        require(restored.error() != null, "нет пометки о вводной части");
    }

    private static void mixedTopicsStayAnchoredToCurrentQuestion() {
        FakeModel model = new FakeModel();
        model.answer = "Где лежит файл config/mcp-servers.json?";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(
                        user("Настроил MCP-сервер monitor, конфиг config/mcp-servers.json"),
                        assistant("Конфиг лежит в config/mcp-servers.json, база — monitor.db."),
                        user("А память задачи где хранится?"),
                        assistant("Память задачи хранится в рабочей и долговременной памяти.")),
                "", "А где всё это лежит?");

        require("Где лежит файл config/mcp-servers.json?".equals(restored.question()),
                "вопрос: " + restored.question());
        String system = model.commands.get(0).messages().get(0).content();
        require(system.contains("Не добавляй новых деталей"),
                "system-промпт не запрещает новые детали: " + system);
        require(system.contains("Заменяй только местоимения"),
                "system-промпт не ограничивает замену ссылок: " + system);
        require(system.contains("Не смешивай темы"),
                "system-промпт не запрещает смешение тем: " + system);
        String prompt = model.commands.get(0).messages().get(1).content();
        require(prompt.endsWith("Текущее сообщение: А где всё это лежит?"),
                "текущее сообщение не последнее: " + prompt);
        require(prompt.indexOf("А память задачи где хранится?")
                        < prompt.indexOf("Текущее сообщение:"),
                "история тем потеряна: " + prompt);
    }

    private static void firstMessageMetaClauseIsRemoved() {
        FakeModel model = new FakeModel();
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        String message = "Цель — понять, как выбирали царя. "
                + "Ограничение: опираемся только на учебник, не выходим за рамки периода, "
                + "и по каждому вопросу называем царя и год. "
                + "Примечание: смотри параграф 4. "
                + "Среди претендентов на престол был Михаил Романов. "
                + "Кто был избран царём в 1613 году?";

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(), "Цель: понять, как выбирали царя", message);

        require(restored.error() == null, "ошибка: " + restored.error());
        require("Кто был избран царём в 1613 году?".equals(restored.question()),
                "мета-часть не снята: " + restored.question());
        require(restored.changed(), "изменение не отмечено");
        require(model.commands.isEmpty(), "модель вызвана без истории");
    }

    private static void lastQuestionSentenceIsTaken() {
        FakeModel model = new FakeModel();
        model.answer = "Семён Дежнёв жил в XVII веке. Экспедиция 1648 года была тяжёлой. "
                + "Какой пролив открыл Дежнёв?";
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(user("Расскажи про Дежнёва")), "", "Какой пролив он открыл?");

        require(restored.error() == null, "ошибка: " + restored.error());
        require("Какой пролив открыл Дежнёв?".equals(restored.question()),
                "взято не последнее предложение с вопросом: " + restored.question());
        require(restored.changed(), "изменение не отмечено");
    }

    private static void metaWithoutQuestionFallsBack() {
        FakeModel model = new FakeModel();
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        String message = "Цель — понять, как выбирали царя. "
                + "Ограничение: только учебник. Уточнено: царь и год.";

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(), "", message);

        require(message.equals(restored.question()),
                "вернулся не исходный текст: " + restored.question());
        require(!restored.changed(), "ложное изменение");
        require(restored.error() != null, "нет пометки об отсутствии вопроса");
        require(model.commands.isEmpty(), "модель вызвана без истории");
    }

    private static void plainFullQuestionIsUnchanged() {
        FakeModel model = new FakeModel();
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(2), 42);
        String question = "Кто был избран царём в 1613 году?";

        DialogueQuestionRestorer.Restored restored = restorer.restore(
                List.of(), "", question);

        require(question.equals(restored.question()),
                "полный вопрос изменён: " + restored.question());
        require(!restored.changed(), "ложное изменение");
        require(restored.error() == null, "ошибка: " + restored.error());
        require(model.commands.isEmpty(), "модель вызвана без истории");
    }

    private static void constructorIsChecked() {
        FakeModel model = new FakeModel();
        expectIllegal(() -> new DialogueQuestionRestorer(null, Duration.ofSeconds(1), 60));
        expectIllegal(() -> new DialogueQuestionRestorer(model, null, 60));
        expectIllegal(() -> new DialogueQuestionRestorer(model, Duration.ZERO, 60));
        expectIllegal(() -> new DialogueQuestionRestorer(model, Duration.ofSeconds(1), 0));
        DialogueQuestionRestorer restorer = new DialogueQuestionRestorer(
                model, Duration.ofSeconds(1), 60);
        DialogueQuestionRestorer.Restored blank = restorer.restore(List.of(user("x")), "", " ");
        require(blank.error() != null && !blank.changed(), "пустой вопрос не обработан");
        require(model.commands.isEmpty(), "модель вызвана для пустого вопроса");
    }

    private static AgentMessage user(String text) {
        return new AgentMessage("u-" + text.hashCode(), Role.USER, text, List.of(),
                null, null, null, Instant.now());
    }

    private static AgentMessage assistant(String text) {
        return new AgentMessage("a-" + text.hashCode(), Role.ASSISTANT, text, List.of(),
                null, null, null, Instant.now());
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
        volatile String answer = "восстановленный вопрос";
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
                    throw new IllegalStateException("восстановление прервано", e);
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
