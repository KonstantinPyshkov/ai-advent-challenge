package ru.pyshkov.huginn.agent.catalog;

import ru.pyshkov.huginn.agent.tool.ToolRegistry;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolSpec;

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

    private final List<ToolBinding> bindings;
    private final Map<String, ToolBinding> byName;
    private final Supplier<String> statusBlock;

    public ToolCatalog(List<ToolBinding> bindings) {
        this(bindings, "");
    }

    public ToolCatalog(List<ToolBinding> bindings, Supplier<String> statusBlock) {
        this.bindings = List.copyOf(bindings);
        this.byName = new LinkedHashMap<>();
        for (ToolBinding binding : this.bindings) {
            ToolBinding previous = byName.put(binding.name(), binding);
            if (previous != null) {
                throw new IllegalArgumentException("Дублирующийся инструмент: " + binding.name());
            }
        }
        this.statusBlock = statusBlock == null ? () -> "" : statusBlock;
    }

    public ToolCatalog(List<ToolBinding> bindings, String statusBlock) {
        this(bindings, () -> statusBlock);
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
}
