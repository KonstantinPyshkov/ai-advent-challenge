package ru.pyshkov.huginn.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ToolSpec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Декоратор модели: сохраняет тело каждого запроса, чтобы его можно было
 * показать в панели и распечатать. Последние N файлов, без секретов.
 */
public final class RecordingModelPort implements ModelPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final System.Logger LOG = System.getLogger("huginn.requests");

    private final ModelPort delegate;
    private final Path directory;
    private final int keep;
    private volatile JsonNode last;

    public RecordingModelPort(ModelPort delegate, Path directory, int keep) {
        this.delegate = delegate;
        this.directory = directory;
        this.keep = Math.max(1, keep);
        this.last = loadLast();
    }

    /** После перезапуска показываем последнее сохранённое тело запроса. */
    private JsonNode loadLast() {
        try {
            if (!Files.isDirectory(directory)) {
                return null;
            }
            try (Stream<Path> files = Files.list(directory)) {
                Path newest = files
                        .filter(path -> path.getFileName().toString().endsWith(".json"))
                        .max(Comparator.comparing(path -> path.getFileName().toString()))
                        .orElse(null);
                return newest == null ? null : JSON.readTree(newest.toFile());
            }
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public ModelDescriptor descriptor() {
        return delegate.descriptor();
    }

    @Override
    public ChatResult chat(ChatCommand command) {
        return chat(command, event -> {
        });
    }

    @Override
    public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
        record(command);
        return delegate.chat(command, events);
    }

    /** Тело последнего запроса. */
    public JsonNode last() {
        return last;
    }

    private synchronized void record(ChatCommand command) {
        ObjectNode root = JSON.createObjectNode();
        root.put("purpose", command.purpose());
        root.put("model", delegate.descriptor().id());
        ArrayNode tools = root.putArray("tools");
        for (ToolSpec spec : command.tools()) {
            ObjectNode item = tools.addObject();
            item.put("name", spec.name());
            item.put("description", spec.description());
            item.set("parameters", spec.parameters() == null ? JSON.createObjectNode() : spec.parameters());
        }
        root.put("toolCount", command.tools().size());
        ArrayNode messages = root.putArray("messages");
        for (AgentMessage message : command.messages()) {
            ObjectNode item = messages.addObject();
            item.put("role", message.role().name());
            item.put("content", message.content());
        }
        last = root;

        try {
            Files.createDirectories(directory);
            Path file = directory.resolve(
                    LocalDateTime.now().format(STAMP) + "-" + command.purpose() + ".json");
            JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), root);
            rotate();
            String names = String.join(", ",
                    command.tools().stream().map(ToolSpec::name).toList());
            LOG.log(System.Logger.Level.INFO,
                    "Тело запроса к модели: инструментов " + command.tools().size()
                            + " (" + names + "), сообщений " + command.messages().size()
                            + ", файл " + file.getFileName());
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "Не удалось сохранить тело запроса: " + e.getMessage());
        }
    }

    private void rotate() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            List<Path> stored = files
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
            for (int i = 0; i < stored.size() - keep; i++) {
                Files.deleteIfExists(stored.get(i));
            }
        }
    }
}
