package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Восстановление самодостаточного вопроса из истории диалога одним вызовом
 * модели.
 *
 * <p>Нужен для неполных реплик вида «а как это настроить?»: в истории остаётся
 * предмет разговора, и поиск по базе должен идти по полному вопросу. В отличие
 * от {@link QueryRewriter} восстанавливается вопрос, а не короткий поисковый
 * запрос, поэтому вход включает историю и блок памяти задачи.</p>
 *
 * <p>Любая проблема — таймаут, исключение модели или пустой ответ — не роняет
 * ход: возвращается исходный вопрос с понятной причиной в
 * {@link Restored#error()}. Пустая история не вызывает модель. Исполнитель
 * один на экземпляр, его поток — daemon, поэтому JVM может завершиться без
 * ожидания.</p>
 */
public final class DialogueQuestionRestorer {

    private static final String SYSTEM_PROMPT = "Восстанови самодостаточный вопрос "
            + "из истории диалога. Верни только один вопрос, без вводных слов, пояснений, "
            + "ограничений и служебных фраз. Не добавляй новых деталей, условий и уточнений, "
            + "которых не было в текущем сообщении или в истории. Заменяй только местоимения "
            + "и неполные ссылки («он», «это», «этот договор») на предмет из истории. "
            + "Не смешивай темы разных реплик: заменяй ссылку предметом из ближайшей "
            + "подходящей реплики. "
            + "Сохраняй смысл и объём текущего вопроса; если вопрос уже полный, верни его "
            + "по смыслу без изменений. Не копируй в ответ цель, ограничения и пометки "
            + "«Уточнили…». Сохрани точные имена, версии и коды. Верни только вопрос одной "
            + "строкой, без пояснений.";
    private static final int MAX_HISTORY_MESSAGES = 10;
    private static final int MAX_HISTORY_MESSAGE_CHARS = 600;
    private static final int MAX_QUESTION_CHARS = 300;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final String QUOTE_CHARS = "\"'`«»“”„";

    /**
     * Типовые вводные фразы модели: срезаются до первого разделителя, чтобы
     * восстановленный вопрос не начинался с «Опираясь только на…».
     */
    private static final Pattern PREAMBLE = Pattern.compile(
            "(?iu)^\\s*(?:опираясь|основываясь|исходя\\s+из|учитывая|в\\s+рамках|"
            + "не\\s+выходя\\s+за\\s+рамки|принимая\\s+во\\s+внимание|согласно|"
            + "в\\s+соответствии\\s+с)(?![\\p{L}])[^?]*?[,:—]\\s*");
    /**
     * Вводная клауза с маркером «Цель —/Цель:/Ограничение:/Ограничения:/
     * Уточнено:/Примечание:/Уточнили, что…» снимается целиком до конца
     * предложения. Предложение-вопрос при этом не съедается: маркер требует
     * разделителя, а клауза заканчивается на {@code .}, {@code !},
     * {@code ;} или в конце строки.
     */
    private static final Pattern META_CLAUSE = Pattern.compile(
            "(?iu)(?:^|(?<=[.!?]))\\s*(?:(?:цель|ограничение|ограничения|уточнено|примечание)"
            + "\\s*(?:[—–-]|:)|уточнили\\s*,?\\s*что(?![\\p{L}]))[^.!?]*(?:[.!;]|$)");
    /** С этих слов не должен начинаться принятый восстановленный вопрос. */
    private static final String[] META_PREFIXES = {
            "цель", "ограничени", "уточнено", "уточнили", "примечание", "опираясь",
            "основываясь", "исходя из", "учитывая", "в рамках", "не выходя за рамки",
            "принимая во внимание", "согласно", "в соответствии с"
    };

    private final ModelPort model;
    private final Duration timeout;
    private final int maxTokens;
    private final ExecutorService executor;

    public DialogueQuestionRestorer(ModelPort model, Duration timeout, int maxTokens) {
        if (model == null) {
            throw new IllegalArgumentException("Модель для восстановления вопроса обязательна");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException(
                    "Таймаут восстановления вопроса должен быть положительным");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException(
                    "Лимит токенов восстановления вопроса должен быть положительным: "
                            + maxTokens);
        }
        this.model = model;
        this.timeout = timeout;
        this.maxTokens = maxTokens;
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "rag-restore");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Восстанавливает вопрос по истории диалога.
     *
     * @param history     сообщения сессии; берутся последние user/assistant
     * @param memoryBlock текст блока памяти задачи или пустая строка
     * @param question    текущее сообщение пользователя
     * @return восстановленный вопрос; при ошибке — исходный вопрос и причина
     */
    public Restored restore(List<AgentMessage> history, String memoryBlock, String question) {
        if (question == null || question.isBlank()) {
            return new Restored(question == null ? "" : question, false, "Пустой вопрос");
        }
        List<String> lines = historyLines(history);
        if (lines.isEmpty()) {
            Cleaned cleaned = clean(question);
            if (cleaned.metaFound()) {
                if (cleaned.text().isEmpty() || !cleaned.text().contains("?")) {
                    return unchanged(question, "Вводная часть без вопроса");
                }
                boolean changed = !RagText.normalize(cleaned.text())
                        .equals(RagText.normalize(question));
                return new Restored(cleaned.text(), changed, null);
            }
            return new Restored(question, false, null);
        }
        ChatCommand command = new ChatCommand(
                List.of(
                        new AgentMessage("rag-restore-system", Role.SYSTEM, SYSTEM_PROMPT,
                                List.of(), null, null, null, Instant.now()),
                        new AgentMessage("rag-restore-user", Role.USER,
                                userMessage(memoryBlock, lines, question),
                                List.of(), null, null, null, Instant.now())
                ),
                List.of(), 0.0, maxTokens, false, List.of(), "rag-restore");
        Future<ChatResult> future = executor.submit(() -> model.chat(command));
        ChatResult result;
        try {
            result = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return unchanged(question, "Таймаут восстановления вопроса за "
                    + timeout.toMillis() + " мс");
        } catch (ExecutionException e) {
            return unchanged(question,
                    "Ошибка восстановления вопроса: " + causeMessage(e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unchanged(question, "Восстановление вопроса прервано");
        }
        if (result == null) {
            return unchanged(question, "Модель вернула пустой ответ");
        }
        Cleaned cleaned = clean(result.content());
        String restored = cleaned.text();
        if (restored.isEmpty()) {
            return unchanged(question, "Модель вернула пустой ответ");
        }
        if (cleaned.metaFound() && !restored.contains("?")) {
            return unchanged(question, "Вводная часть без вопроса");
        }
        if (startsWithMeta(restored)) {
            return unchanged(question, "Модель вернула вводную часть вместо вопроса");
        }
        boolean changed = !RagText.normalize(restored).equals(RagText.normalize(question));
        return new Restored(restored, changed, null);
    }

    private static Restored unchanged(String question, String error) {
        return new Restored(question, false, error);
    }

    /** Последние до 10 непустых реплик user/assistant в виде готовых строк. */
    private static List<String> historyLines(List<AgentMessage> history) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = new ArrayList<>();
        for (AgentMessage message : history) {
            if (message == null || message.role() == null) {
                continue;
            }
            if (message.role() != Role.USER && message.role() != Role.ASSISTANT) {
                continue;
            }
            String text = cleanMessage(message.content());
            if (text.isEmpty()) {
                continue;
            }
            String label = message.role() == Role.USER ? "Пользователь" : "Ассистент";
            cleaned.add(label + ": " + text);
        }
        int from = Math.max(0, cleaned.size() - MAX_HISTORY_MESSAGES);
        return List.copyOf(cleaned.subList(from, cleaned.size()));
    }

    private static String userMessage(String memoryBlock, List<String> lines, String question) {
        StringBuilder text = new StringBuilder();
        if (memoryBlock != null && !memoryBlock.isBlank()) {
            text.append("Память задачи:\n").append(memoryBlock.strip()).append("\n\n");
        }
        for (String line : lines) {
            text.append(line).append('\n');
        }
        text.append("\nТекущее сообщение: ").append(question.strip());
        return text.toString();
    }

    /** Одна строка истории: пробелы и переносы схлопнуты, лимит 600 символов. */
    private static String cleanMessage(String raw) {
        if (raw == null) {
            return "";
        }
        String value = WHITESPACE.matcher(raw).replaceAll(" ").strip();
        if (value.length() > MAX_HISTORY_MESSAGE_CHARS) {
            value = value.substring(0, MAX_HISTORY_MESSAGE_CHARS).strip();
        }
        return value;
    }

    /** Trim, кавычки/бэктики, первая строка, вводные фразы, лимит 300 символов. */
    private static Cleaned clean(String raw) {
        if (raw == null) {
            return new Cleaned("", false);
        }
        String value = stripQuotes(raw.strip());
        int lineBreak = firstLineBreak(value);
        if (lineBreak >= 0) {
            value = value.substring(0, lineBreak);
        }
        value = stripQuotes(value.strip());
        value = WHITESPACE.matcher(value).replaceAll(" ").strip();
        Cleaned cleaned = stripMeta(value);
        value = cleaned.text();
        if (value.length() > MAX_QUESTION_CHARS) {
            value = value.substring(0, MAX_QUESTION_CHARS).strip();
        }
        return new Cleaned(value, cleaned.metaFound());
    }

    /**
     * Снимает вводные фразы и клаузы-маркеры, затем оставляет последнее
     * предложение с вопросом. Признак {@code metaFound} позволяет вызывающему
     * коду отвергнуть текст, где после снятия вопроса не осталось.
     */
    private static Cleaned stripMeta(String value) {
        String text = value;
        for (int attempt = 0; attempt < 3; attempt++) {
            String next = PREAMBLE.matcher(text).replaceFirst("").strip();
            if (next.equals(text)) {
                break;
            }
            text = next;
        }
        boolean metaFound = META_CLAUSE.matcher(text).find();
        if (metaFound) {
            text = META_CLAUSE.matcher(text).replaceAll("");
            text = WHITESPACE.matcher(text).replaceAll(" ").strip();
        }
        return new Cleaned(questionSentence(text).strip(), metaFound);
    }

    /** Последнее предложение с вопросом: отбрасывает хвост после «?». */
    private static String questionSentence(String value) {
        int mark = value.lastIndexOf('?');
        if (mark < 0) {
            return value;
        }
        int start = 0;
        for (int index = mark - 1; index >= 0; index--) {
            char symbol = value.charAt(index);
            if ((symbol == '.' || symbol == '!' || symbol == ';' || symbol == '?')
                    && index + 1 < value.length()
                    && Character.isWhitespace(value.charAt(index + 1))) {
                start = index + 1;
                break;
            }
        }
        return value.substring(start, mark + 1).strip();
    }

    private static boolean startsWithMeta(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replace('ё', 'е').strip();
        for (String prefix : META_PREFIXES) {
            if (normalized.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static int firstLineBreak(String value) {
        int index = -1;
        for (char symbol : new char[]{'\n', '\r'}) {
            int found = value.indexOf(symbol);
            if (found >= 0 && (index < 0 || found < index)) {
                index = found;
            }
        }
        return index;
    }

    private static String stripQuotes(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && QUOTE_CHARS.indexOf(value.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && QUOTE_CHARS.indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(start, end);
    }

    private static String causeMessage(Throwable cause) {
        if (cause == null) {
            return "неизвестная причина";
        }
        String message = cause.getMessage();
        return message == null || message.isBlank()
                ? cause.getClass().getSimpleName()
                : message;
    }

    /**
     * Результат восстановления.
     *
     * @param question восстановленный вопрос (при ошибке — исходный)
     * @param changed  отличается ли вопрос от исходного после нормализации
     * @param error    причина отката к исходному вопросу или {@code null}
     */
    public record Restored(String question, boolean changed, String error) {
    }

    /** Очищенный текст и признак найденной мета-разметки. */
    private record Cleaned(String text, boolean metaFound) {
    }
}
