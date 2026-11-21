package ru.pyshkov.huginn.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.agent.tool.TaskPauseTool;
import ru.pyshkov.huginn.agent.tool.TaskPlanTool;
import ru.pyshkov.huginn.agent.tool.TaskResultTool;
import ru.pyshkov.huginn.agent.tool.TaskSurveyTool;
import ru.pyshkov.huginn.agent.tool.TaskTransitionTool;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolResult;

import java.time.Clock;

/**
 * Проверяет чат-инструменты задачи: заполнение анкеты, плана и результата,
 * паузу, переходы и отказы.
 */
public final class TaskChatToolsSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) {
        chatFlow();
        pauseAndRefusals();
        System.out.println("TaskChatToolsSelfTest OK");
    }

    private static void chatFlow() {
        String id = "chat-session";
        TaskService tasks = new TaskService();
        TaskSurveyTool survey = new TaskSurveyTool(tasks);
        TaskPlanTool plan = new TaskPlanTool(tasks);
        TaskResultTool result = new TaskResultTool(tasks);
        TaskTransitionTool transition = new TaskTransitionTool(tasks);
        ToolContext context = context(id, "");

        ToolResult off = survey.execute(args()
                .put(TaskService.GOAL, "Цель").build(), context);
        require(off.error(), "survey tool must fail when mode is off");
        require(off.content().contains("Режим задачи выключен"), "mode-off message");

        tasks.setEnabled(id, true);
        ToolResult partial = survey.execute(args()
                .put(TaskService.GOAL, "Цель").build(), context);
        require(!partial.error(), "partial survey saved");
        require(partial.content().contains("1 из 4"), "partial survey count");

        ToolResult complete = survey.execute(args()
                .put(TaskService.CONTEXT, "Контекст")
                .put(TaskService.CONSTRAINTS, "Ограничения")
                .put(TaskService.DONE_CRITERIA, "Критерии").build(), context);
        require(!complete.error(), "survey completed");
        require(complete.content().contains("4 из 4"), "complete survey count");

        ToolResult withoutRequest = transition.execute(args("PLANNING").build(),
                context(id, "Ограничения: без ночных запусков. Критерии: демо."));
        require(withoutRequest.error(), "transition without user request must fail");
        require(withoutRequest.content().contains("подтверждения"),
                "explicit confirmation required message");

        ToolResult planning = transition.execute(args("PLANNING").build(),
                context(id, "Перейди к планированию"));
        require(!planning.error(), "transition to planning through chat");
        require(planning.content().contains("PLANNING"), "tool reports new stage");

        ToolResult planSaved = plan.execute(args().put("plan", "план из чата").build(), context);
        require(!planSaved.error(), "plan saved through chat");
        require("план из чата".equals(tasks.get(id).data().get(TaskService.PLAN)),
                "plan is stored in task state");

        ToolResult execution = transition.execute(args("EXECUTION").build(),
                context(id, "Перейди к выполнению"));
        require(!execution.error(), "transition to execution through chat");

        ToolResult resultSaved = result.execute(args()
                .put("result", "результат из чата").build(), context);
        require(!resultSaved.error(), "result saved through chat");
        require("результат из чата".equals(tasks.get(id).data().get(TaskService.RESULT)),
                "result is stored in task state");

        ToolResult validation = transition.execute(args("VALIDATION").build(),
                context(id, "Перейди к проверке"));
        require(!validation.error(), "transition to validation through chat");
        require(tasks.get(id).validationPassed(), "validation passed");

        ToolResult doneWithoutConfirm = transition.execute(args("DONE").build(),
                context(id, "Да, подтверждаю завершение"));
        require(doneWithoutConfirm.error(), "done without confirmation must fail");
        require(doneWithoutConfirm.content().contains("подтверждения"),
                "confirmation error message");

        ToolResult done = transition.execute(args("DONE").put("confirm", true).build(),
                context(id, "Да, подтверждаю завершение"));
        require(!done.error(), "done with confirmation through chat");
        require(done.content().contains("DONE"), "tool reports done");

        ToolResult unknown = transition.execute(args("DONE_NOW").build(),
                context(id, "Перейди в DONE"));
        require(unknown.error(), "unknown target must fail");
        require(unknown.content().contains("неизвестный этап"), "unknown target message");
    }

    private static void pauseAndRefusals() {
        String id = "pause-session";
        TaskService tasks = new TaskService();
        TaskSurveyTool survey = new TaskSurveyTool(tasks);
        TaskPlanTool plan = new TaskPlanTool(tasks);
        TaskPauseTool pause = new TaskPauseTool(tasks);
        TaskTransitionTool transition = new TaskTransitionTool(tasks);
        ToolContext context = context(id, "");
        tasks.setEnabled(id, true);

        // Plan cannot be saved before planning starts.
        ToolResult earlyPlan = plan.execute(args().put("plan", "рано").build(), context);
        require(earlyPlan.error(), "plan before planning must fail");

        survey.execute(args()
                .put(TaskService.GOAL, "Цель")
                .put(TaskService.CONTEXT, "Контекст")
                .put(TaskService.CONSTRAINTS, "Ограничения")
                .put(TaskService.DONE_CRITERIA, "Критерии").build(), context);

        ToolResult paused = pause.execute(args().put("action", "pause").build(), context);
        require(!paused.error(), "pause through chat");
        require(tasks.get(id).paused(), "task is paused");

        ToolResult whilePaused = transition.execute(args("PLANNING").build(),
                context(id, "Перейди к планированию"));
        require(whilePaused.error(), "transition while paused must fail");
        require(whilePaused.content().contains("паузе"), "pause error message");

        ToolResult resumed = pause.execute(args().put("action", "resume").build(), context);
        require(!resumed.error(), "resume through chat");
        require(!tasks.get(id).paused(), "task resumed");

        ToolResult planning = transition.execute(args("PLANNING").build(),
                context(id, "Перейди к планированию"));
        require(!planning.error(), "transition after resume works");

        ToolResult unknownPause = pause.execute(args().put("action", "stop").build(), context);
        require(unknownPause.error(), "unknown pause action must fail");
    }

    private static Args args(String target) {
        return args().put("target", target);
    }

    private static Args args() {
        return new Args();
    }

    private static final class Args {
        private final ObjectNode node = JSON.createObjectNode();

        Args put(String key, String value) {
            node.put(key, value);
            return this;
        }

        Args put(String key, boolean value) {
            node.put(key, value);
            return this;
        }

        JsonNode build() {
            return node;
        }
    }

    private static ToolContext context(String id, String lastUserMessage) {
        return new ToolContext(id, Clock.systemUTC(), lastUserMessage);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
