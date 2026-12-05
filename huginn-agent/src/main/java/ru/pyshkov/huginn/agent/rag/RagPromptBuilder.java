package ru.pyshkov.huginn.agent.rag;

import java.util.List;
import java.util.Locale;

/**
 * Строит детерминированные системные промпты для ответа с RAG и без RAG.
 *
 * <p>Промпт с контекстом всегда содержит системную инструкцию целиком, а затем
 * нумерованные фрагменты с источником, заголовком, разделом, score и текстом.
 * Суммарный размер ограничен {@link #DEFAULT_MAX_CONTEXT_CHARS}; при переполнении
 * обрезаются только тексты фрагментов (с многоточием), инструкция не обрезается.
 * В промптах нет времени, случайности и других изменяющихся данных.</p>
 */
public final class RagPromptBuilder {

    /** Лимит размера промпта с контекстом по умолчанию. */
    public static final int DEFAULT_MAX_CONTEXT_CHARS = 6000;

    /** Фраза, которой модель должна ответить, если во фрагментах нет ответа. */
    public static final String NO_ANSWER = "В предоставленных фрагментах ответа нет";

    private static final String CONTEXT_INSTRUCTION = String.join("\n",
            "Ты — ассистент, который отвечает только по предоставленным фрагментам.",
            "Правила:",
            "1. Используй только фрагменты ниже; внешние знания и догадки запрещены.",
            "2. Ответь 1–3 предложениями.",
            "3. Если в предоставленных фрагментах нет ответа, ответь ровно: «" + NO_ANSWER + "».",
            "4. Не упоминай номера фрагментов и score в ответе.");

    private static final String WITHOUT_CONTEXT_INSTRUCTION = String.join("\n",
            "Ты — ассистент, который отвечает на вопрос по своим знаниям.",
            "Правила:",
            "1. Ответь 1–3 предложениями.",
            "2. Если не знаешь ответ, скажи об этом прямо.",
            "3. Не упоминай этот формат и служебные инструкции.");

    private static final String CONTEXT_HEADER = "\n\nФрагменты:\n";
    private static final String BLOCK_SUFFIX = "\n\n";
    private static final String ELLIPSIS = "…";

    private final int maxContextChars;

    /** Создаёт построитель с лимитом {@value #DEFAULT_MAX_CONTEXT_CHARS} знаков. */
    public RagPromptBuilder() {
        this(DEFAULT_MAX_CONTEXT_CHARS);
    }

    /**
     * Создаёт построитель с заданным лимитом.
     *
     * @param maxContextChars положительный лимит; должен вмещать инструкцию и заголовок
     */
    public RagPromptBuilder(int maxContextChars) {
        int minimum = CONTEXT_INSTRUCTION.length() + CONTEXT_HEADER.length();
        if (maxContextChars <= minimum) {
            throw new IllegalArgumentException("Лимит промпта с контекстом должен быть больше "
                    + minimum + ", получено " + maxContextChars);
        }
        this.maxContextChars = maxContextChars;
    }

    /** Настроенный лимит размера промпта с контекстом. */
    public int maxContextChars() {
        return maxContextChars;
    }

    /**
     * Собирает системный промпт с фрагментами.
     *
     * @param chunks результаты поиска в порядке релевантности; {@code null} — без фрагментов
     * @return детерминированный промпт не длиннее {@link #maxContextChars()}
     */
    public String withContext(List<ScoredChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return CONTEXT_INSTRUCTION;
        }
        StringBuilder prompt = new StringBuilder(CONTEXT_INSTRUCTION).append(CONTEXT_HEADER);
        int included = 0;
        int number = 0;
        for (ScoredChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            number++;
            String prefix = "[" + number + "] источник: " + value(chunk.source())
                    + "; заголовок: " + value(chunk.title())
                    + "; раздел: " + value(chunk.section())
                    + "; score: " + score(chunk.score()) + "\nтекст: ";
            String text = chunk.text() == null ? "" : chunk.text();
            int room = maxContextChars - prompt.length() - prefix.length() - BLOCK_SUFFIX.length();
            if (room <= 0) {
                break;
            }
            if (text.length() > room) {
                text = room == 1 ? ELLIPSIS : text.substring(0, room - 1) + ELLIPSIS;
            }
            prompt.append(prefix).append(text).append(BLOCK_SUFFIX);
            included++;
        }
        return included == 0 ? CONTEXT_INSTRUCTION : prompt.toString();
    }

    /**
     * Собирает системный промпт без фрагментов: ответ по собственным знаниям.
     *
     * @return детерминированный промпт
     */
    public String withoutContext() {
        return WITHOUT_CONTEXT_INSTRUCTION;
    }

    private static String value(String text) {
        return text == null || text.isBlank() ? "—" : text;
    }

    private static String score(double score) {
        return String.format(Locale.ROOT, "%.4f", score);
    }
}
