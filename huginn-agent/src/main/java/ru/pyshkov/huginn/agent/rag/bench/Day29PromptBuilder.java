package ru.pyshkov.huginn.agent.rag.bench;

import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Строит JSON-промпт Дня 29 по выбранному шаблону.
 *
 * <p>Формат фрагментов совпадает с
 * {@link ru.pyshkov.huginn.agent.rag.control.RagControlPromptBuilder}: номер,
 * source, section, chunk_id, score и полный текст. Бюджет считается от окна
 * модели: {@code (numCtx - maxOutputTokens) * 3} знаков. Фрагменты добавляются
 * целиком; если очередной блок не влезает, он и все последующие отбрасываются,
 * а {@code truncated=true}. Текст чанка не режется молча.</p>
 */
public final class Day29PromptBuilder {

    private static final String FRAGMENTS_HEADER = "\n\nФрагменты:\n";
    private static final String NO_FRAGMENTS = "Фрагменты не переданы.";
    private static final String BLOCK_SUFFIX = "\n\n";

    /**
     * Бюджет промпта в знаках.
     *
     * @param numCtx          окно модели
     * @param maxOutputTokens зарезервированные токены ответа
     * @return положительный бюджет или 0, если окно уже занято ответом
     */
    public static int maxChars(int numCtx, int maxOutputTokens) {
        long value = ((long) numCtx - maxOutputTokens) * 3L;
        return value <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, value);
    }

    /**
     * Собирает промпт по шаблону.
     *
     * @param template        шаблон с уже подставленной фразой отказа
     * @param chunks          найденные чанки в порядке релевантности
     * @param numCtx          окно модели
     * @param maxOutputTokens лимит ответа
     * @return промпт, число включённых чанков, флаг усечения и сами чанки
     */
    public Prompt build(Day29Template template, List<ScoredChunk> chunks,
                        int numCtx, int maxOutputTokens) {
        if (template == null) {
            throw new IllegalArgumentException("Шаблон промпта обязателен");
        }
        if (numCtx <= 0) {
            throw new IllegalArgumentException("numCtx должен быть положительным: " + numCtx);
        }
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens должен быть положительным: "
                    + maxOutputTokens);
        }
        String instructions = template.instructions() == null
                ? "" : template.instructions();
        int budget = maxChars(numCtx, maxOutputTokens);
        List<ScoredChunk> safe = new ArrayList<>();
        if (chunks != null) {
            for (ScoredChunk chunk : chunks) {
                if (chunk != null) {
                    safe.add(chunk);
                }
            }
        }
        StringBuilder prompt = new StringBuilder(instructions).append(FRAGMENTS_HEADER);
        List<ScoredChunk> included = new ArrayList<>();
        boolean truncated = false;
        int number = 0;
        for (ScoredChunk chunk : safe) {
            number++;
            String block = fragment(number, chunk);
            if (prompt.length() + block.length() > budget) {
                truncated = true;
                break;
            }
            prompt.append(block);
            included.add(chunk);
        }
        if (included.isEmpty()) {
            prompt = new StringBuilder(instructions).append("\n\n").append(NO_FRAGMENTS);
        }
        return new Prompt(prompt.toString(), included.size(), truncated,
                List.copyOf(included));
    }

    private static String fragment(int number, ScoredChunk chunk) {
        return "[" + number + "] source: " + value(chunk.source())
                + "; section: " + sectionValue(chunk.section())
                + "; chunk_id: " + value(chunk.chunkId())
                + "; score: " + String.format(Locale.ROOT, "%.4f", chunk.score())
                + "\nтекст: " + (chunk.text() == null ? "" : chunk.text())
                + BLOCK_SUFFIX;
    }

    private static String value(String text) {
        return text == null || text.isBlank() ? "—" : text;
    }

    /** Пустая секция остаётся пустой строкой, чтобы модель не копировала «—». */
    private static String sectionValue(String text) {
        return text == null ? "" : text.strip();
    }

    /**
     * Результат построения.
     *
     * @param text           системный промпт
     * @param includedChunks сколько чанков вошло
     * @param truncated      последние чанки отброшены из-за бюджета
     * @param chunks         вошедшие чанки в порядке нумерации
     */
    public record Prompt(String text, int includedChunks, boolean truncated,
                         List<ScoredChunk> chunks) {
        public Prompt {
            text = text == null ? "" : text;
            chunks = chunks == null ? List.of() : List.copyOf(chunks);
        }
    }
}
