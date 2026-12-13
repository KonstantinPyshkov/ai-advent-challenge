package ru.pyshkov.huginn.agent.rag.control;

import ru.pyshkov.huginn.agent.rag.RagText;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Один контрольный запрос: поиск topK, строгий JSON-промпт, вызов модели в
 * JSON-режиме, схема и до двух ретраев.
 *
 * <p>Ошибка модели или сети не роняет прогон: она записывается в попытку, а
 * результат получает {@code invalid=true}. Ретраи делаются только на ошибку
 * схемы и на валидный отказ knowledge-вопроса; ловушка с отказом — успех,
 * поэтому за отказ не ретраится.</p>
 */
public final class RagControlRunner {

    private static final String PURPOSE = "rag-control";
    private static final String REFUSAL_REPAIR =
            "Фрагменты содержат ответ, ответь по ним и не отказывайся.";

    private final ModelPort model;
    private final RagControlRetriever retriever;
    private final RagControlConfig config;
    private final String collection;
    private final int numCtx;
    private final RagControlPromptBuilder prompts = new RagControlPromptBuilder();
    private final RagControlSchema schema = new RagControlSchema();

    public RagControlRunner(ModelPort model, RagControlRetriever retriever,
                            RagControlConfig config, String collection, int numCtx) {
        if (model == null) {
            throw new IllegalArgumentException("Модель обязательна");
        }
        if (retriever == null) {
            throw new IllegalArgumentException("Контрольный поиск обязателен");
        }
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация контрольного прогона обязательна");
        }
        if (collection == null || collection.isBlank()) {
            throw new IllegalArgumentException("Коллекция обязательна");
        }
        if (numCtx <= 0) {
            throw new IllegalArgumentException("numCtx должен быть положительным: " + numCtx);
        }
        this.model = model;
        this.retriever = retriever;
        this.config = config;
        this.collection = collection;
        this.numCtx = numCtx;
    }

    /**
     * Выполняет knowledge-вопрос в режиме {@code full} или {@code reduced}.
     *
     * @param question вопрос
     * @param phase    {@code full} или {@code reduced}
     * @return результат запроса
     */
    public RagControlResult run(RagControlQuestion question, String phase) {
        if (question == null) {
            throw new IllegalArgumentException("Вопрос обязателен");
        }
        String value = phase == null ? "" : phase.strip().toLowerCase(Locale.ROOT);
        if (!"full".equals(value) && !"reduced".equals(value)) {
            throw new IllegalArgumentException("phase должен быть full или reduced: " + phase);
        }
        int topK = "reduced".equals(value) ? config.reducedTopK() : config.topK();
        return execute(question.id(), question.question(), question.category(), false,
                value, topK, question.facts(), question.anchor(), question.resolvedChunkId());
    }

    /** Выполняет knowledge-вопрос; {@code reduced=true} — сокращённый top-2. */
    public RagControlResult run(RagControlQuestion question, boolean reduced) {
        return run(question, reduced ? "reduced" : "full");
    }

    /**
     * Выполняет ловушку. Успех — валидный отказ; валидный ответ считается
     * галлюцинацией.
     *
     * @param trap ловушка
     * @return результат запроса
     */
    public RagControlResult runTrap(RagControlTrap trap) {
        if (trap == null) {
            throw new IllegalArgumentException("Ловушка обязательна");
        }
        return execute(trap.id(), trap.question(), "trap", true, "trap",
                config.topK(), List.of(), null, null);
    }

    private RagControlResult execute(String id, String questionText, String category,
                                     boolean trap, String phase, int topK,
                                     List<List<String>> facts, String anchor,
                                     String resolvedChunkId) {
        long started = System.nanoTime();
        List<ScoredChunk> retrieved = retrieve(id, questionText, topK);
        RagControlPromptBuilder.Prompt prompt = prompts.build(retrieved, numCtx,
                config.maxOutputTokens());

        int maxAttempts = 1 + Math.max(0, config.maxRetries());
        List<RagControlAttempt> attempts = new ArrayList<>(maxAttempts);
        RagControlSchema.Validation finalValidation = invalid("нет попыток", "");
        String repair = "";
        for (int number = 1; number <= maxAttempts; number++) {
            AttemptOutcome outcome = ask(number, questionText, prompt.text(), repair,
                    prompt.chunks());
            attempts.add(outcome.attempt());
            finalValidation = outcome.validation();
            if (outcome.attempt().error() != null) {
                // Ошибку модели/сети не ретраим: следующая попытка может стоить
                // ещё одного внешнего вызова. Прогон продолжается результатом.
                break;
            }
            if (!finalValidation.valid()) {
                if (number < maxAttempts) {
                    repair = "Исправь ошибки схемы: "
                            + String.join("; ", finalValidation.errors()) + ".";
                    continue;
                }
                break;
            }
            if (!trap && finalValidation.refused() && number < maxAttempts) {
                repair = REFUSAL_REPAIR;
                continue;
            }
            break;
        }

        RagControlAttempt last = attempts.get(attempts.size() - 1);
        boolean finalValid = finalValidation.valid() && last.error() == null;
        boolean refused = finalValidation.refused();
        String answer = finalValidation.answer();
        boolean factsPresent = factsPresent(answer, facts);
        boolean correct;
        boolean hallucinated;
        if (trap) {
            correct = finalValid && refused;
            hallucinated = finalValid && !refused;
        } else {
            correct = finalValid && !refused && factsPresent;
            hallucinated = false;
        }
        long latencyMs = 0;
        for (RagControlAttempt attempt : attempts) {
            latencyMs += attempt.latencyMs();
        }
        long totalLatencyMs = (System.nanoTime() - started) / 1_000_000;
        boolean fitsContext = last.promptTokens() + config.maxOutputTokens() <= numCtx;

        List<RagControlChunk> chunks = new ArrayList<>(retrieved.size());
        for (ScoredChunk chunk : retrieved) {
            chunks.add(new RagControlChunk(chunk.chunkId(), chunk.source(),
                    chunk.section(), chunk.score(),
                    chunk.text() == null ? 0 : chunk.text().length()));
        }

        return new RagControlResult(
                id,
                questionText,
                category,
                phase,
                trap,
                topK,
                resolvedChunkId,
                chunks,
                last.promptTokens(),
                last.estimated(),
                fitsContext,
                prompt.truncated(),
                attempts,
                attempts.size() - 1,
                finalValid,
                refused,
                correct,
                hallucinated,
                !finalValid,
                anchorHit(retrieved, anchor),
                factsInTopK(retrieved, facts),
                latencyMs,
                totalLatencyMs,
                answer,
                last.error());
    }

    private List<ScoredChunk> retrieve(String id, String question, int topK) {
        try {
            float[] vector = retriever.embed(question);
            if (vector == null || vector.length == 0) {
                throw new RagControlException("Вопрос " + id + ": пустой эмбеддинг вопроса");
            }
            List<ScoredChunk> found = retriever.search(vector, collection, topK);
            List<ScoredChunk> limited = new ArrayList<>(topK);
            if (found != null) {
                for (ScoredChunk chunk : found) {
                    if (chunk != null && limited.size() < topK) {
                        limited.add(chunk);
                    }
                }
            }
            return List.copyOf(limited);
        } catch (RagControlException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new RagControlException("Вопрос " + id + ": поиск не удался: "
                    + message(e), e);
        }
    }

    private AttemptOutcome ask(int number, String question, String promptText,
                               String repair, List<ScoredChunk> chunks) {
        long attemptStart = System.nanoTime();
        String systemPrompt = repair == null || repair.isBlank()
                ? promptText
                : promptText + "\n\nОшибки предыдущей попытки:\n" + repair
                + "\nВерни только исправленный JSON.";
        ChatCommand command = new ChatCommand(
                List.of(
                        new AgentMessage("rag-control-system-" + number, Role.SYSTEM,
                                systemPrompt, List.of(), null, null, null, Instant.now()),
                        new AgentMessage("rag-control-user", Role.USER, question,
                                List.of(), null, null, null, Instant.now())),
                List.of(), 0.0, config.maxOutputTokens(), true, List.of(), PURPOSE,
                new ProviderOptions(numCtx, null, "json"));

        long[] firstTokenAt = {0};
        Usage[] eventUsage = {null};
        ChatResult result;
        try {
            result = model.chat(command, event -> {
                if (event instanceof AgentEvent.ModelDelta && firstTokenAt[0] == 0) {
                    firstTokenAt[0] = System.nanoTime();
                }
                if (event instanceof AgentEvent.UsageUpdated updated) {
                    eventUsage[0] = updated.usage();
                }
            });
        } catch (RuntimeException e) {
            long latencyMs = (System.nanoTime() - attemptStart) / 1_000_000;
            String error = message(e);
            return new AttemptOutcome(new RagControlAttempt(number, false,
                    List.of("ошибка модели: " + error), false, "", List.of(), List.of(),
                    latencyMs, 0, null, 0, 0, false, "", error),
                    invalid("ошибка модели: " + error, ""));
        }
        if (result == null) {
            long latencyMs = (System.nanoTime() - attemptStart) / 1_000_000;
            return new AttemptOutcome(new RagControlAttempt(number, false,
                    List.of("модель вернула null"), false, "", List.of(), List.of(),
                    latencyMs, 0, null, 0, 0, false, "", "модель вернула null"),
                    invalid("модель вернула null", ""));
        }

        String raw = result.content() == null ? "" : result.content();
        long latencyMs = (System.nanoTime() - attemptStart) / 1_000_000;
        Usage usage = result.usage() != null ? result.usage() : eventUsage[0];
        ModelMetrics metrics = result.metrics() != null
                ? result.metrics()
                : (usage == null ? null : usage.metrics());

        int promptTokens;
        boolean estimated;
        if (metrics != null && metrics.promptEvalCount() > 0) {
            promptTokens = metrics.promptEvalCount();
            estimated = false;
        } else if (usage != null && usage.promptTokens() != null
                && usage.promptTokens() > 0) {
            promptTokens = usage.promptTokens();
            estimated = false;
        } else {
            int chars = systemPrompt.length() + question.length();
            promptTokens = Math.max(1, chars / 3);
            estimated = true;
        }
        int completionTokens;
        if (metrics != null && metrics.evalCount() > 0) {
            completionTokens = metrics.evalCount();
        } else if (usage != null && usage.completionTokens() != null
                && usage.completionTokens() > 0) {
            completionTokens = usage.completionTokens();
        } else {
            completionTokens = 0;
        }
        long firstTokenMs;
        if (firstTokenAt[0] > 0) {
            firstTokenMs = Math.max(1, (firstTokenAt[0] - attemptStart) / 1_000_000);
        } else if (metrics != null) {
            firstTokenMs = Math.max(0, metrics.firstTokenMs());
        } else {
            firstTokenMs = 0;
        }
        Double tokensPerSecond = usage == null ? null : usage.tokensPerSecond();

        RagControlSchema.Validation validation = schema.validate(raw, chunks);
        RagControlAttempt attempt = new RagControlAttempt(number, validation.valid(),
                validation.errors(), validation.refused(), validation.answer(),
                validation.sources(), validation.citations(), latencyMs, firstTokenMs,
                tokensPerSecond, promptTokens, completionTokens, estimated, raw, null);
        return new AttemptOutcome(attempt, validation);
    }

    private static RagControlSchema.Validation invalid(String error, String answer) {
        return new RagControlSchema.Validation(false, List.of(error), false, answer,
                List.of(), List.of());
    }

    private static boolean factsPresent(String answer, List<List<String>> facts) {
        if (facts == null || facts.isEmpty()) {
            return false;
        }
        for (List<String> group : facts) {
            boolean found = false;
            for (String alternative : group) {
                if (RagText.contains(answer, alternative)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static boolean factsInTopK(List<ScoredChunk> chunks, List<List<String>> facts) {
        if (facts == null || facts.isEmpty()) {
            return false;
        }
        for (List<String> group : facts) {
            boolean found = false;
            for (ScoredChunk chunk : chunks) {
                for (String alternative : group) {
                    if (RagText.contains(chunk.text(), alternative)) {
                        found = true;
                        break;
                    }
                }
                if (found) {
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static boolean anchorHit(List<ScoredChunk> chunks, String anchor) {
        if (anchor == null || anchor.isBlank()) {
            return false;
        }
        for (ScoredChunk chunk : chunks) {
            if (RagText.contains(chunk.text(), anchor)) {
                return true;
            }
        }
        return false;
    }

    private static String message(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    private record AttemptOutcome(RagControlAttempt attempt,
                                  RagControlSchema.Validation validation) {
    }
}
