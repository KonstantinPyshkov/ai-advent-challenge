package ru.pyshkov.huginn.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolResult;

import java.time.Clock;

public final class CalculatorToolSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) {
        CalculatorTool tool = new CalculatorTool();
        ToolContext context = new ToolContext("s", Clock.systemDefaultZone(), "");

        require(value(tool, context, "5000 × 82,5").equals("412500"),
                "знак умножения и запятая: " + value(tool, context, "5000 × 82,5"));
        require(value(tool, context, "10 000 ÷ 4").equals("2500"),
                "пробелы и знак деления: " + value(tool, context, "10 000 ÷ 4"));
        require(value(tool, context, "(2+3)*4").equals("20"),
                "скобки: " + value(tool, context, "(2+3)*4"));

        ToolResult broken = tool.execute(JSON.createObjectNode().put("expression", "2 +"), context);
        require(broken.error(), "некорректное выражение должно быть ошибкой");
        require(broken.content().startsWith("Ошибка:"), "текст ошибки: " + broken.content());
        System.out.println("CalculatorToolSelfTest OK");
    }

    private static String value(CalculatorTool tool, ToolContext context, String expression) {
        ToolResult result = tool.execute(JSON.createObjectNode().put("expression", expression), context);
        if (result.error()) {
            throw new AssertionError("выражение " + expression + " не вычислено: " + result.content());
        }
        return result.content();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
