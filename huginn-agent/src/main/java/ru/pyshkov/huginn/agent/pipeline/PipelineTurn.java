package ru.pyshkov.huginn.agent.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.PipelineState;
import ru.pyshkov.huginn.core.PipelineStepState;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolResult;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Состояние цепочки. Цепочка живёт между ходами: на один запрос выполняется
 * один шаг, следующий шаг продолжает её после новой просьбы пользователя.
 * Состояние восстанавливается из истории сообщений по записям шагов.
 */
public final class PipelineTurn {

    public enum State {
        NOT_STARTED, RUNNING, DONE, STOPPED, INCOMPLETE, BLOCKED
    }

    public static final String OK = "OK";
    public static final String EMPTY = "EMPTY";
    public static final String ERROR = "ERROR";
    public static final String PENDING = "PENDING";
    public static final String SKIPPED = "SKIPPED";
    public static final String BLOCKED = "BLOCKED";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CLAIM = "(?:сохранён|сохранен|записан|создан|готов"
            + "|выполнен|завершён|завершен)(?:а|о|ы)?(?!\\p{L})";
    private static final Pattern SUCCESS_CLAIMS = Pattern.compile("(?iu)" + CLAIM);
    private static final Pattern NEGATED_CLAIMS = Pattern.compile(
            "(?iu)не\\s+(?:был[аиоы]?\\s+|будет\\s+|быть\\s+)?" + CLAIM);

    private final PipelineDefinition definition;
    private final List<StepProgress> progress = new ArrayList<>();

    private State state = State.NOT_STARTED;
    private int completed;
    private String lastStepId;
    private String stopComment = "";
    private String blockedReason = "";
    private boolean stepDoneThisTurn;

    public PipelineTurn(PipelineDefinition definition) {
        this.definition = definition;
        for (PipelineStep step : definition.steps()) {
            progress.add(new StepProgress(step.index(), step.tool()));
        }
    }

    /**
     * Продолжение цепочки из истории: последняя непрерывная последовательность
     * записей шагов, начинающаяся с шага 1.
     */
    public static PipelineTurn resume(PipelineDefinition definition, List<AgentMessage> messages) {
        PipelineTurn turn = new PipelineTurn(definition);
        List<StepOutcome> chain = new ArrayList<>();
        for (AgentMessage message : messages) {
            if (message.role() != Role.TOOL || message.content() == null) {
                continue;
            }
            StepOutcome outcome;
            try {
                outcome = StepOutcome.parse(message.content());
            } catch (IOException e) {
                continue;
            }
            if (!definition.id().equals(outcome.process())) {
                continue;
            }
            int index = definition.indexOf(outcome.tool());
            if (index < 0) {
                continue;
            }
            if (index == 0) {
                chain.clear();
                chain.add(outcome);
            } else if (index == chain.size()) {
                chain.add(outcome);
            }
        }
        if (chain.isEmpty()) {
            return turn;
        }
        for (int index = 0; index < chain.size(); index++) {
            turn.progress.get(index).complete(chain.get(index));
        }
        StepOutcome last = chain.get(chain.size() - 1);
        int lastIndex = chain.size() - 1;
        if (OK.equals(last.status()) && last.canProceed()) {
            turn.lastStepId = last.stepId();
            turn.completed = chain.size();
            turn.state = turn.completed >= definition.size() ? State.DONE : State.RUNNING;
        } else {
            turn.completed = lastIndex;
            turn.stopComment = reason(last);
            turn.state = State.STOPPED;
            turn.markSkipped(lastIndex + 1);
        }
        return turn;
    }

    public PipelineDefinition definition() {
        return definition;
    }

    public State state() {
        return state;
    }

    public boolean hasOutput() {
        return state != State.NOT_STARTED;
    }

    public String nextTool() {
        return state == State.RUNNING ? definition.toolAt(completed) : "";
    }

    public boolean handles(ToolBinding binding) {
        return binding != null
                && definition.indexOf(binding.name()) >= 0
                && definition.server().equals(binding.source());
    }

    public Prepared prepare(ToolBinding binding, JsonNode arguments) {
        if (!handles(binding)) {
            return Prepared.pass(arguments);
        }
        if (stepDoneThisTurn) {
            return Prepared.block("На один запрос выполняется один шаг. Следующий шаг — "
                    + "после новой просьбы пользователя.");
        }
        if (state == State.RUNNING) {
            String expected = definition.toolAt(completed);
            if (!expected.equals(binding.name())) {
                int index = definition.indexOf(binding.name());
                markBlocked(index, "не ожидается: следующий шаг — " + expected);
                return Prepared.block("шаг " + binding.name()
                        + " не ожидается: следующий шаг — " + expected);
            }
            return Prepared.invoke(merge(definition.step(completed).args(), arguments,
                    "parentStepId", lastStepId));
        }
        if (definition.step(0).tool().equals(binding.name())) {
            reset();
            state = State.RUNNING;
            return Prepared.invoke(merge(definition.step(0).args(), arguments,
                    "process", definition.id()));
        }
        if (state == State.NOT_STARTED) {
            int index = definition.indexOf(binding.name());
            markBlocked(index, "шаг ещё не может быть первым");
            state = State.BLOCKED;
            blockedReason = "вызов " + binding.name() + " отклонён — шаг "
                    + definition.toolAt(0) + " ещё не выполнен";
            return Prepared.block(blockedReason);
        }
        if (state == State.BLOCKED) {
            return Prepared.block(blockedReason);
        }
        if (state == State.DONE) {
            return Prepared.block("цепочка уже завершена");
        }
        return Prepared.block("цепочка остановлена: " + stopComment);
    }

    public void after(String toolName, ToolResult result) {
        if (state != State.RUNNING) {
            return;
        }
        if (result == null) {
            stop("нет результата шага");
            return;
        }
        StepOutcome outcome;
        try {
            outcome = StepOutcome.parse(result.content());
        } catch (IOException e) {
            stop(result.error() ? result.content()
                    : "нарушен контракт шага: " + e.getMessage());
            return;
        }
        if (outcome.stepId().isBlank()) {
            stop(reason(outcome));
            return;
        }
        if (!definition.id().equals(outcome.process())) {
            stop("шаг принадлежит процессу " + outcome.process());
            return;
        }
        StepProgress step = progress.get(completed);
        step.complete(outcome);
        stepDoneThisTurn = true;
        if (!outcome.canProceed()) {
            state = State.STOPPED;
            stopComment = reason(outcome);
            markSkipped(completed + 1);
            return;
        }
        lastStepId = outcome.stepId();
        completed++;
        if (completed >= definition.size()) {
            state = State.DONE;
        }
    }

    public void interrupted(String reason) {
        if (state != State.RUNNING) {
            return;
        }
        state = State.INCOMPLETE;
        stopComment = "ход прерван: " + (reason == null || reason.isBlank()
                ? "неизвестная причина" : reason);
    }

    public PipelineState snapshot() {
        List<PipelineStepState> steps = progress.stream()
                .map(step -> new PipelineStepState(step.index, step.tool, step.status,
                        step.canProceed, step.comment, step.durationMs))
                .toList();
        return new PipelineState(definition.id(), definition.title(), state.name(), steps, line());
    }

    /** Строка итога появляется только у завершённой или остановленной цепочки. */
    public String line() {
        if (state == State.NOT_STARTED) {
            return "";
        }
        String title = definition.title().isBlank() ? "цепочка" : definition.title();
        return switch (state) {
            case DONE -> doneLine(title);
            case STOPPED -> stoppedLine(title);
            case INCOMPLETE -> incompleteLine(title);
            case BLOCKED -> "Цепочка не выполнена: " + sentence(blockedReason);
            default -> "";
        };
    }

    public String honest(String text) {
        if (state != State.STOPPED && state != State.INCOMPLETE && state != State.BLOCKED) {
            return text;
        }
        if (text == null || text.isBlank()) {
            return text;
        }
        String cleaned = NEGATED_CLAIMS.matcher(text).replaceAll(" ");
        return SUCCESS_CLAIMS.matcher(cleaned).find()
                ? "Результат не создан: цепочка не дошла до сохранения."
                : text;
    }

    private String doneLine(String title) {
        String base = "Цепочка «" + title + "» завершена: "
                + definition.size() + "/" + definition.size() + " OK";
        String file = lastData("file");
        String sha = lastData("sha256");
        if (!file.isBlank()) {
            base += " · файл " + file;
        }
        if (!sha.isBlank()) {
            base += " · sha256 " + sha;
        }
        return base;
    }

    private String stoppedLine(String title) {
        int index = Math.min(completed, Math.max(0, definition.size() - 1));
        String base = "Цепочка «" + title + "» остановлена на шаге " + (index + 1)
                + " из " + definition.size() + " (" + definition.toolAt(index) + "): "
                + sentence(stopComment);
        if (index + 1 < definition.size()) {
            base += " Шаг " + (index + 2) + " (" + definition.toolAt(index + 1)
                    + ") не выполнялся.";
        }
        return base;
    }

    private String incompleteLine(String title) {
        int done = Math.min(completed, definition.size());
        String last = done > 0 ? definition.toolAt(done - 1) : "—";
        return "Цепочка «" + title + "» не завершена: выполнено " + done + " из "
                + definition.size() + " (" + last + "). " + sentence(stopComment);
    }

    private String lastData(String field) {
        for (int index = progress.size() - 1; index >= 0; index--) {
            JsonNode data = progress.get(index).data;
            if (data != null && data.hasNonNull(field)) {
                return data.path(field).asText("");
            }
        }
        return "";
    }

    private void stop(String reason) {
        state = State.STOPPED;
        stopComment = reason == null || reason.isBlank() ? "шаг не выполнен" : reason;
        stepDoneThisTurn = true;
        int index = Math.min(completed, Math.max(0, progress.size() - 1));
        progress.get(index).failIfPending(stopComment);
        markSkipped(completed + 1);
    }

    private void reset() {
        progress.forEach(StepProgress::reset);
        completed = 0;
        lastStepId = null;
        stopComment = "";
        blockedReason = "";
    }

    private void markBlocked(int index, String comment) {
        if (index >= 0 && index < progress.size()) {
            progress.get(index).block(comment);
        }
    }

    private void markSkipped(int from) {
        for (int index = Math.max(0, from); index < progress.size(); index++) {
            progress.get(index).skip();
        }
    }

    private static String reason(StepOutcome outcome) {
        return outcome.comment() == null || outcome.comment().isBlank()
                ? outcome.status() : outcome.comment();
    }

    private static String sentence(String text) {
        if (text == null || text.isBlank()) {
            return "причина не указана.";
        }
        String value = text.strip();
        return value.endsWith(".") || value.endsWith("!") || value.endsWith("?")
                ? value : value + ".";
    }

    private static JsonNode merge(Map<String, Object> fixed, JsonNode arguments,
                                  String key, String value) {
        ObjectNode merged = arguments != null && arguments.isObject()
                ? ((ObjectNode) arguments).deepCopy()
                : JSON.createObjectNode();
        fixed.forEach((name, fixedValue) -> merged.set(name, JSON.valueToTree(fixedValue)));
        if (key != null) {
            merged.put(key, (String) value);
        }
        return merged;
    }

    /** Решение по вызову: пропустить, выполнить с подставленными аргументами или отклонить. */
    public record Prepared(boolean blocked, String reason, JsonNode arguments) {

        static Prepared pass(JsonNode arguments) {
            return new Prepared(false, "", arguments);
        }

        static Prepared invoke(JsonNode arguments) {
            return new Prepared(false, "", arguments);
        }

        static Prepared block(String reason) {
            return new Prepared(true, reason, null);
        }
    }

    private static final class StepProgress {

        private final int index;
        private final String tool;
        private String status = PENDING;
        private boolean canProceed;
        private String comment = "";
        private long durationMs;
        private JsonNode data;

        private StepProgress(int index, String tool) {
            this.index = index;
            this.tool = tool;
        }

        private void complete(StepOutcome outcome) {
            status = outcome.status();
            canProceed = outcome.canProceed();
            comment = outcome.comment() == null ? "" : outcome.comment();
            durationMs = outcome.durationMs();
            data = outcome.data();
        }

        private void block(String value) {
            if (PENDING.equals(status)) {
                status = BLOCKED;
                comment = value;
            }
        }

        private void failIfPending(String value) {
            if (PENDING.equals(status)) {
                status = ERROR;
                comment = value;
            }
        }

        private void skip() {
            if (PENDING.equals(status)) {
                status = SKIPPED;
            }
        }

        private void reset() {
            status = PENDING;
            canProceed = false;
            comment = "";
            durationMs = 0;
            data = null;
        }
    }
}
