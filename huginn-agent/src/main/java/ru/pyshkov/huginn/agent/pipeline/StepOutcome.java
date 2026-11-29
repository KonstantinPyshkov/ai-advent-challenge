package ru.pyshkov.huginn.agent.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;

/** Разобранный результат шага: статус, флаг перехода, комментарий и данные. */
public record StepOutcome(
        String stepId,
        String process,
        String parentStepId,
        String tool,
        String status,
        boolean canProceed,
        String comment,
        long durationMs,
        JsonNode data
) {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static StepOutcome parse(String content) throws IOException {
        JsonNode node = JSON.readTree(content);
        if (node == null || !node.isObject()) {
            throw new IOException("ответ шага не JSON-объект");
        }
        String stepId = node.path("stepId").asText("");
        boolean failure = "ERROR".equals(node.path("status").asText(""))
                && !node.path("comment").asText("").isBlank();
        if (stepId.isBlank() && !failure) {
            throw new IOException("в ответе шага нет stepId");
        }
        String parent = node.hasNonNull("parentStepId")
                ? node.path("parentStepId").asText() : null;
        return new StepOutcome(
                stepId,
                node.path("process").asText(""),
                parent,
                node.path("tool").asText(""),
                node.path("status").asText(""),
                node.path("canProceed").asBoolean(false),
                node.path("comment").asText(""),
                node.path("durationMs").asLong(0),
                node.path("data"));
    }
}
