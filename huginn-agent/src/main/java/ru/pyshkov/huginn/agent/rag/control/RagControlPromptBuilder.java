package ru.pyshkov.huginn.agent.rag.control;

import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Строит отдельный строгий JSON-промпт контрольного прогона.
 *
 * <p>Это не {@link RagPromptBuilder}: лимит 6000 знаков не применяется.
 * Бюджет считается от окна модели: {@code (numCtx - maxOutputTokens) * 3}.
 * Если фрагменты не влезают, последние чанки отбрасываются целиком, а
 * {@code truncated=true} — текст чанка не режется молча.</p>
 */
public final class RagControlPromptBuilder {

    private static final String INSTRUCTIONS = String.join("\n",
            "Ты — ассистент контрольного RAG-прогона и отвечаешь только по фрагментам.",
            "Верни РОВНО один JSON-объект без markdown-обёрток и без текста вокруг:",
            "{\"answer\":\"...\",\"refused\":false,\"sources\":[{\"n\":1,"
                    + "\"source\":\"...\",\"section\":\"...\",\"chunkId\":\"...\"}],"
                    + "\"citations\":[{\"n\":1,\"quote\":\"...\"}]}",
            "Правила:",
            "1. answer — 1–3 предложения; используй только фрагменты, "
                    + "внешние знания запрещены.",
            "2. sources — 1–3 источника, реально использованных в ответе; "
                    + "n — номер фрагмента [N].",
            "3. citations — 1–3 дословные цитаты; quote — точная непрерывная часть "
                    + "текста фрагмента n; пересказ, сокращение и многоточие запрещены.",
            "4. section — раздел фрагмента или пустая строка; "
                    + "chunkId — chunk_id фрагмента.",
            "5. Каждое утверждение answer должно подтверждаться хотя бы одной цитатой.",
            "6. Если прямого ответа во фрагментах нет: refused=true, answer ровно "
                    + "\"%s\", sources и citations — пустые массивы.",
            "7. [N] — номер фрагмента; score в ответе не упоминай.")
            .formatted(RagPromptBuilder.CITATIONS_REFUSAL);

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
     * Собирает промпт.
     *
     * @param chunks          найденные чанки в порядке релевантности
     * @param numCtx          окно модели
     * @param maxOutputTokens лимит ответа
     * @return промпт, число включённых чанков, флаг усечения и сами включённые чанки
     */
    public Prompt build(List<ScoredChunk> chunks, int numCtx, int maxOutputTokens) {
        if (numCtx <= 0) {
            throw new IllegalArgumentException("numCtx должен быть положительным: " + numCtx);
        }
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens должен быть положительным: "
                    + maxOutputTokens);
        }
        List<ScoredChunk> safe = new ArrayList<>();
        if (chunks != null) {
            for (ScoredChunk chunk : chunks) {
                if (chunk != null) {
                    safe.add(chunk);
                }
            }
        }
        int budget = maxChars(numCtx, maxOutputTokens);
        StringBuilder prompt = new StringBuilder(INSTRUCTIONS).append(FRAGMENTS_HEADER);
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
            // Пустой блок «Фрагменты:» не оставляем: без единого чанка
            // промпт должен явно сообщать, что фрагментов нет.
            prompt = new StringBuilder(INSTRUCTIONS).append("\n\n").append(NO_FRAGMENTS);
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
     * @param text            системный промпт
     * @param includedChunks  сколько чанков вошло
     * @param truncated       последние чанки отброшены из-за бюджета
     * @param chunks          вошедшие чанки в порядке нумерации
     */
    public record Prompt(String text, int includedChunks, boolean truncated,
                         List<ScoredChunk> chunks) {

        public Prompt {
            text = text == null ? "" : text;
            chunks = chunks == null ? List.of() : List.copyOf(chunks);
        }
    }
}
