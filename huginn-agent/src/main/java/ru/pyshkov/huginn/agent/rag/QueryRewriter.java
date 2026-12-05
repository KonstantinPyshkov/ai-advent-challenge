package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Переформулировка вопроса в короткий поисковый запрос одним вызовом модели.
 *
 * <p>Любая проблема — таймаут, исключение модели или пустой ответ — не роняет
 * поиск: возвращается исходный вопрос с понятной причиной в
 * {@link Rewritten#error()}. Исполнитель один на экземпляр, его поток —
 * daemon, поэтому JVM может завершиться без ожидания.</p>
 */
public final class QueryRewriter {

    private static final String SYSTEM_PROMPT = "Перепиши вопрос пользователя в "
            + "короткий поисковый запрос по локальной технической базе. Сохрани точные имена, "
            + "версии и коды. Верни только запрос одной строкой, без пояснений.";
    private static final int MAX_QUERY_CHARS = 200;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    /** Точные технические токены: латинский идентификатор от 3 символов или версия. */
    private static final Pattern EXACT_TOKEN = Pattern.compile(
            "\\d+(?:\\.\\d+)+|[A-Za-z_][A-Za-z0-9_]{2,}");
    private static final String QUOTE_CHARS = "\"'`«»“”„";

    private final ModelPort model;
    private final Duration timeout;
    private final int maxTokens;
    private final ExecutorService executor;

    public QueryRewriter(ModelPort model, Duration timeout, int maxTokens) {
        if (model == null) {
            throw new IllegalArgumentException("Модель для переформулировки обязательна");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Таймаут переформулировки должен быть положительным");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException(
                    "Лимит токенов переформулировки должен быть положительным: " + maxTokens);
        }
        this.model = model;
        this.timeout = timeout;
        this.maxTokens = maxTokens;
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "rag-rewrite");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Переформулирует вопрос.
     *
     * @param question исходный вопрос
     * @return запрос для поиска; при ошибке — исходный вопрос и причина
     */
    public Rewritten rewrite(String question) {
        if (question == null || question.isBlank()) {
            return new Rewritten(question == null ? "" : question, false, "Пустой вопрос");
        }
        ChatCommand command = new ChatCommand(
                List.of(
                        new AgentMessage("rag-rewrite-system", Role.SYSTEM, SYSTEM_PROMPT,
                                List.of(), null, null, null, Instant.now()),
                        new AgentMessage("rag-rewrite-user", Role.USER, question,
                                List.of(), null, null, null, Instant.now())
                ),
                List.of(), 0.0, maxTokens, false, List.of(), "rag-rewrite");
        Future<ChatResult> future = executor.submit(() -> model.chat(command));
        ChatResult result;
        try {
            result = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return unchanged(question, "Таймаут переформулировки за "
                    + timeout.toMillis() + " мс");
        } catch (ExecutionException e) {
            return unchanged(question, "Ошибка переформулировки: " + causeMessage(e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unchanged(question, "Переформулировка прервана");
        }
        if (result == null) {
            return unchanged(question, "Модель вернула пустой ответ");
        }
        String query = clean(result.content());
        if (query.isEmpty()) {
            return unchanged(question, "Модель вернула пустой ответ");
        }
        boolean changed = !RagText.normalize(query).equals(RagText.normalize(question));
        return new Rewritten(query, changed, null);
    }

    private static Rewritten unchanged(String question, String error) {
        return new Rewritten(question, false, error);
    }

    /**
     * Сохраняет в переформулированном запросе точные токены исходного вопроса.
     *
     * <p>Точный токен — латинский идентификатор от трёх символов
     * ({@code tool_calls}, {@code AgentEvent}) или версия ({@code 0.1.11}).
     * Сравнение регистронезависимое и пословное: токен добавляется в конец
     * запроса через пробел, только если его ещё нет; порядок — как в исходном
     * вопросе. Обычные русские слова не добавляются. Пустая переформулировка
     * не дополняется, чтобы не получить запрос из одних токенов. Итог
     * обрезается до 200 символов, как и результат модели.</p>
     *
     * @param original  исходный вопрос
     * @param rewritten переформулированный запрос или исходный вопрос при откате
     * @return запрос, дополненный отсутствующими точными токенами
     */
    static String preserveExactTokens(String original, String rewritten) {
        if (original == null || original.isBlank() || rewritten == null || rewritten.isBlank()) {
            return rewritten;
        }
        Set<String> present = new HashSet<>();
        for (String token : exactTokens(rewritten)) {
            present.add(token.toLowerCase(Locale.ROOT));
        }
        List<String> missing = new ArrayList<>();
        for (String token : exactTokens(original)) {
            if (present.add(token.toLowerCase(Locale.ROOT))) {
                missing.add(token);
            }
        }
        if (missing.isEmpty()) {
            return rewritten;
        }
        String result = rewritten + " " + String.join(" ", missing);
        if (result.length() > MAX_QUERY_CHARS) {
            result = result.substring(0, MAX_QUERY_CHARS).strip();
        }
        return result;
    }

    private static List<String> exactTokens(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = EXACT_TOKEN.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    /** Trim, кавычки/бэктики, первая строка, схлопывание пробелов, лимит 200 символов. */
    private static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String value = stripQuotes(raw.strip());
        int lineBreak = firstLineBreak(value);
        if (lineBreak >= 0) {
            value = value.substring(0, lineBreak);
        }
        value = stripQuotes(value.strip());
        value = WHITESPACE.matcher(value).replaceAll(" ").strip();
        if (value.length() > MAX_QUERY_CHARS) {
            value = value.substring(0, MAX_QUERY_CHARS).strip();
        }
        return value;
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
     * Результат переформулировки.
     *
     * @param query   запрос для поиска (при ошибке — исходный вопрос)
     * @param changed отличается ли запрос от вопроса после нормализации
     * @param error   причина отката к исходному вопросу или {@code null}
     */
    public record Rewritten(String query, boolean changed, String error) {
    }
}
