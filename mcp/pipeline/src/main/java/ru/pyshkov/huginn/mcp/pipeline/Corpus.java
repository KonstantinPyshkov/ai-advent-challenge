package ru.pyshkov.huginn.mcp.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Корпус документов: пять коротких текстов и сгенерированный годовой отчёт.
 * Поиск идёт по заголовку и тегам: служебные слова запроса совпадений не дают.
 */
public final class Corpus {

    public static final String REPORT_ID = "annual-report";
    public static final int REPORT_CHARS = 60_000;

    private static final String REPORT_PARAGRAPH = "Выручка росла равномерно, поставки в регионы "
            + "выполнялись по графику, склад работал без простоев, а затраты оставались "
            + "в пределах плана. Совет директоров отметил устойчивость основных направлений "
            + "и предложил продолжить программу обновления оборудования. ";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final List<Document> documents;

    public Corpus() {
        this(load());
    }

    Corpus(List<Document> documents) {
        this.documents = List.copyOf(documents);
    }

    public List<Document> documents() {
        return documents;
    }

    public Document byId(String id) {
        return documents.stream().filter(doc -> doc.id().equals(id)).findFirst().orElse(null);
    }

    /**
     * Документы, у которых тема совпала с заголовком или тегом. Вес заголовка
     * выше; текст для совпадения не используется.
     */
    public List<Document> search(String topic, int limit) {
        List<String> query = tokens(normalizeTopic(topic));
        if (query.isEmpty()) {
            return List.of();
        }
        List<Hit> hits = new ArrayList<>();
        for (Document document : documents) {
            Set<String> title = new HashSet<>(tokens(document.title()));
            Set<String> tags = new HashSet<>(tokens(String.join(" ", document.tags())));
            int score = 0;
            for (String token : query) {
                if (title.contains(token)) {
                    score += 3;
                } else if (tags.contains(token)) {
                    score += 2;
                }
            }
            if (score > 0) {
                hits.add(new Hit(document, score));
            }
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed()
                .thenComparing(hit -> hit.document().title()));
        return hits.stream()
                .limit(Math.max(1, limit))
                .map(Hit::document)
                .toList();
    }

    /** Нижний регистр, trim, без кавычек, сжатые пробелы, без точки в конце. */
    public static String normalizeTopic(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim().toLowerCase(Locale.ROOT);
        text = text.replaceAll("[«»\"'`]", " ");
        text = text.replaceAll("\\s+", " ").strip();
        while (!text.isEmpty() && ".,!?".indexOf(text.charAt(text.length() - 1)) >= 0) {
            text = text.substring(0, text.length() - 1).strip();
        }
        return text;
    }

    static List<String> tokens(String text) {
        List<String> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        for (String part : text.toLowerCase(Locale.ROOT).split("[^a-zа-яё0-9]+")) {
            if (part.length() >= 3) {
                result.add(part);
            }
        }
        return result;
    }

    private static List<Document> load() {
        List<Document> docs = new ArrayList<>();
        try (InputStream in = Corpus.class.getResourceAsStream("/corpus.json")) {
            if (in == null) {
                throw new IllegalStateException("нет corpus.json");
            }
            JsonNode root = JSON.readTree(in);
            for (JsonNode node : root.path("documents")) {
                List<String> tags = new ArrayList<>();
                node.path("tags").forEach(tag -> tags.add(tag.asText()));
                docs.add(new Document(node.path("id").asText(), node.path("title").asText(),
                        tags, node.path("text").asText()));
            }
        } catch (IOException e) {
            throw new IllegalStateException("не удалось прочитать corpus.json", e);
        }
        docs.add(report());
        return docs;
    }

    private static Document report() {
        StringBuilder text = new StringBuilder("Годовой отчёт проекта. Итоги года. ");
        while (text.length() < REPORT_CHARS) {
            text.append(REPORT_PARAGRAPH);
        }
        return new Document(REPORT_ID, "Годовой отчёт проекта",
                List.of("отчёт", "годовой", "итоги"),
                text.substring(0, REPORT_CHARS));
    }

    private record Hit(Document document, int score) {
    }
}
