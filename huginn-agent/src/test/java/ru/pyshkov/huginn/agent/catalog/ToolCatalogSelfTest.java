package ru.pyshkov.huginn.agent.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.util.List;
import java.util.Map;

public final class ToolCatalogSelfTest {

    public static void main(String[] args) {
        ToolPort a = tool("current_time");
        ToolPort b = tool("calculator");
        ToolPort c = tool("city_time");
        ToolPort t1 = tool("task_survey");
        ToolPort t2 = tool("task_transition");

        ToolCatalog catalog = new ToolCatalog(List.of(
                ToolBinding.local(a), ToolBinding.local(b), ToolBinding.local(c),
                ToolBinding.task(t1), ToolBinding.task(t2)));

        require(catalog.specs(false).size() == 3,
                "без режима задачи ожидалось 3, получено " + catalog.specs(false).size());
        require(catalog.specs(true).size() == 5,
                "с режимом задачи ожидалось 5, получено " + catalog.specs(true).size());
        require(catalog.find("task_survey").isPresent(), "task-инструмент не найден");
        require(catalog.sources().get("calculator").equals("local"), "источник calculator");
        require(catalog.statusBlock().isEmpty(), "статус без ошибок должен быть пуст");

        ToolCatalog withStatus = new ToolCatalog(List.of(ToolBinding.local(a)),
                "MCP cbr: unavailable");
        require(withStatus.statusBlock().contains("unavailable"), "блок статуса не сохранён");

        ToolCatalog withCatalog = new ToolCatalog(List.of(ToolBinding.local(a)),
                () -> "", () -> "MCP-серверы: подключено 1 из 1, методов 1.");
        require(withCatalog.catalogBlock().contains("подключено 1 из 1"),
                "блок каталога не сохранён");
        require(withStatus.catalogBlock().isEmpty(),
                "каталог без supplier должен быть пуст");

        boolean duplicateRejected = false;
        try {
            new ToolCatalog(List.of(ToolBinding.local(a), ToolBinding.local(tool("current_time"))));
        } catch (IllegalArgumentException e) {
            duplicateRejected = true;
        }
        require(duplicateRejected, "дубликат имени не отклонён");

        ToolBinding mcp = ToolBinding.mcp(tool("get_rate"), "cbr");
        require(mcp.kind() == ToolKind.MCP && "cbr".equals(mcp.source()),
                "MCP-привязка: " + mcp);
        require(catalog.specs(true).stream().anyMatch(s -> s.name().equals("calculator")),
                "calculator потерялся");

        ToolCatalog dynamic = new ToolCatalog(List.of(ToolBinding.local(a), mcp));
        dynamic.refreshMcp(List.of(ToolBinding.mcp(tool("statistics"), "cbr")));
        require(dynamic.find("get_rate").isEmpty(), "старый MCP-метод остался");
        require(dynamic.find("statistics").isPresent(), "новый MCP-метод не добавлен");
        require(dynamic.find("current_time").isPresent(), "локальный метод потерян");
        require("cbr".equals(dynamic.sources().get("statistics")), "источник statistics");
        System.out.println("ToolCatalogSelfTest OK");
    }

    private static ToolPort tool(String name) {
        return new ToolPort() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec(name, "тестовый " + name, null);
            }

            @Override
            public ToolResult execute(JsonNode arguments, ToolContext context) {
                return new ToolResult(null, name, "ok", false);
            }
        };
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
