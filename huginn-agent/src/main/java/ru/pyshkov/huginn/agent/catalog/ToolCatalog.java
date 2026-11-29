package ru.pyshkov.huginn.agent.catalog;

import ru.pyshkov.huginn.agent.tool.ToolRegistry;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Все инструменты, которые агент может отдать модели: локальные, задачи и
 * инструменты MCP-серверов. Каталог решает, что попадает в запрос, и хранит
 * происхождение каждого инструмента.
 */
public final class ToolCatalog {

    private volatile List<ToolBinding> bindings;
    private volatile Map<String, ToolBinding> byName;
    private final List<ToolBinding> staticBindings;
    private final Supplier<String> statusBlock;
    private final Supplier<String> catalogBlock;

    public ToolCatalog(List<ToolBinding> bindings) {
        this(bindings, () -> "", () -> "");
    }

    public ToolCatalog(List<ToolBinding> bindings, Supplier<String> statusBlock) {
        this(bindings, statusBlock, () -> "");
    }

    public ToolCatalog(List<ToolBinding> bindings, String statusBlock) {
        this(bindings, () -> statusBlock, () -> "");
    }

    public ToolCatalog(List<ToolBinding> bindings, Supplier<String> statusBlock,
                       Supplier<String> catalogBlock) {
        List<ToolBinding> initial = List.copyOf(bindings);
        this.bindings = initial;
        this.byName = index(initial);
        this.staticBindings = initial.stream()
                .filter(binding -> binding.kind() != ToolKind.MCP)
                .toList();
        this.statusBlock = statusBlock == null ? () -> "" : statusBlock;
        this.catalogBlock = catalogBlock == null ? () -> "" : catalogBlock;
    }

    private static Map<String, ToolBinding> index(List<ToolBinding> bindings) {
        Map<String, ToolBinding> result = new LinkedHashMap<>();
        for (ToolBinding binding : bindings) {
            ToolBinding previous = result.put(binding.name(), binding);
            if (previous != null) {
                throw new IllegalArgumentException("Дублирующийся инструмент: " + binding.name());
            }
        }
        return Map.copyOf(result);
    }

    /** Обновляет MCP-часть каталога после reconnect, не трогая локальные и task. */
    public synchronized void refreshMcp(List<ToolBinding> mcpBindings) {
        List<ToolBinding> next = new ArrayList<>(staticBindings);
        if (mcpBindings != null) {
            next.addAll(mcpBindings);
        }
        Map<String, ToolBinding> nextIndex = index(next);
        this.bindings = List.copyOf(next);
        this.byName = nextIndex;
    }


    /** Каталог из локальных инструментов без MCP. */
    public static ToolCatalog ofLocal(List<ToolPort> tools) {
        return new ToolCatalog(tools.stream().map(ToolBinding::local).toList());
    }

    /** Каталог из готового реестра: все инструменты локальные. */
    public static ToolCatalog from(ToolRegistry registry) {
        return ofLocal(registry.ports());
    }

    public List<ToolBinding> bindings() {
        return bindings;
    }

    public List<ToolSpec> specs(boolean taskEnabled) {
        return bindings.stream()
                .filter(binding -> taskEnabled || binding.kind() != ToolKind.TASK)
                .map(binding -> binding.tool().spec())
                .toList();
    }

    public Optional<ToolBinding> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    /** Имя → источник, для панели: local, cbr и т.п. */
    public Map<String, String> sources() {
        Map<String, String> result = new LinkedHashMap<>();
        bindings.forEach(binding -> result.put(binding.name(), binding.source()));
        return result;
    }

    /** Строка о недоступных источниках для системного контекста. */
    public String statusBlock() {
        String text = statusBlock.get();
        return text == null ? "" : text.strip();
    }

    /** Список MCP-серверов и методов для ответа на вопрос «что подключено». */
    public String catalogBlock() {
        String text = catalogBlock.get();
        return text == null ? "" : text.strip();
    }
}
