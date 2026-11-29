package ru.pyshkov.huginn.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.math.BigDecimal;

public final class CalculatorTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final ToolSpec spec;

    public CalculatorTool() {
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject("expression")
                .put("type", "string")
                .put("description", "Например: (100000 - 37500) / 3");
        parameters.putArray("required").add("expression");
        this.spec = new ToolSpec(
                "calculator",
                "Вычисляет арифметическое выражение: числа, +, -, *, /, скобки",
                parameters
        );
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String expression = arguments.path("expression").asText("");
        if (expression.isBlank()) {
            return new ToolResult(null, spec.name(), "Ошибка: expression пустой", true);
        }
        try {
            double value = new Parser(normalize(expression)).parse();
            String result = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
            return new ToolResult(null, spec.name(), result, false);
        } catch (RuntimeException e) {
            return new ToolResult(null, spec.name(), "Ошибка: " + e.getMessage(), true);
        }
    }

    /**
     * Приводит запись к виду, который понимает парсер: знак умножения,
     * десятичная запятая и пробелы в числах больше не ломают вычисление.
     */
    static String normalize(String expression) {
        if (expression == null) {
            return "";
        }
        return expression
                .replace('×', '*')
                .replace('÷', '/')
                .replace(',', '.')
                .replaceAll("\\s+", "");
    }

    private static final class Parser {
        private final String source;
        private int pos;

        private Parser(String source) {
            this.source = source;
        }

        double parse() {
            double value = expression();
            skipSpaces();
            if (pos != source.length()) {
                throw new IllegalArgumentException("недопустимый символ: " + source.charAt(pos));
            }
            return value;
        }

        private double expression() {
            double value = term();
            while (true) {
                skipSpaces();
                if (take('+')) value += term();
                else if (take('-')) value -= term();
                else return value;
            }
        }

        private double term() {
            double value = factor();
            while (true) {
                skipSpaces();
                if (take('*')) value *= factor();
                else if (take('/')) {
                    double divisor = factor();
                    if (divisor == 0) throw new IllegalArgumentException("деление на ноль");
                    value /= divisor;
                } else return value;
            }
        }

        private double factor() {
            skipSpaces();
            if (take('-')) return -factor();
            if (take('+')) return factor();
            if (take('(')) {
                double value = expression();
                if (!take(')')) throw new IllegalArgumentException("нет закрывающей скобки");
                return value;
            }
            int start = pos;
            while (pos < source.length()
                    && (Character.isDigit(source.charAt(pos)) || source.charAt(pos) == '.')) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("ожидалось число");
            }
            return Double.parseDouble(source.substring(start, pos));
        }

        private void skipSpaces() {
            while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) pos++;
        }

        private boolean take(char expected) {
            skipSpaces();
            if (pos < source.length() && source.charAt(pos) == expected) {
                pos++;
                return true;
            }
            return false;
        }
    }
}
