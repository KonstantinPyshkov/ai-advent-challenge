package ru.pyshkov.huginn.agent.rag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Превращает сырой ответ модели в {@link RagAnswer}: чистит текст, сопоставляет
 * источники с найденными чанками и сверяет каждую цитату дословно.
 *
 * <p>Процессор не выбрасывает исключения: при сбое возвращает исходный текст
 * с заполненным {@link RagAnswer#parseError()}.</p>
 */
public final class RagAnswerProcessor {

    private static final String NO_ANSWER = "no-answer";
    private static final String SOURCE_NOT_FOUND = "источник не найден";

    private final RagCitationVerifier verifier;

    public RagAnswerProcessor() {
        this(new RagCitationVerifier());
    }

    RagAnswerProcessor(RagCitationVerifier verifier) {
        this.verifier = verifier == null ? new RagCitationVerifier() : verifier;
    }

    /**
     * Разбирает ответ и сверяет цитаты по полным текстам переданных чанков.
     *
     * @param raw     сырой ответ модели
     * @param context полные найденные чанки в порядке нумерации {@code [N]}
     * @return разобранный ответ; никогда не {@code null}
     */
    public RagAnswer process(String raw, List<ScoredChunk> context) {
        try {
            List<ScoredChunk> chunks = chunks(context);
            RagCitationParser.Parsed parsed = RagCitationParser.parse(raw);
            String answer = parsed.answer().isBlank() ? fallback(raw) : parsed.answer();
            if (parsed.refusal()) {
                return new RagAnswer(
                        answer.isBlank() ? RagPromptBuilder.CITATIONS_REFUSAL : answer,
                        true, NO_ANSWER, List.of(), List.of(), 0, 0,
                        false, false, parsed.error());
            }

            Map<String, ScoredChunk> byId = new LinkedHashMap<>();
            for (ScoredChunk chunk : chunks) {
                if (chunk.chunkId() != null && !chunk.chunkId().isBlank()) {
                    byId.putIfAbsent(chunk.chunkId(), chunk);
                }
            }

            Map<Integer, RagSource> sources = new LinkedHashMap<>();
            List<RagSource> sourceList = new ArrayList<>();
            for (RagCitationParser.ParsedSource parsedSource : parsed.sources()) {
                if (parsedSource.memory()) {
                    RagSource source = new RagSource(
                            parsedSource.index(), "память задачи", parsedSource.section(),
                            "", 0.0, RagSource.ORIGIN_MEMORY);
                    sourceList.add(source);
                    sources.putIfAbsent(source.index(), source);
                    continue;
                }
                ScoredChunk chunk = chunkFor(parsedSource, chunks, byId);
                RagSource source = new RagSource(
                        parsedSource.index(),
                        firstNonBlank(parsedSource.source(), chunk == null ? "" : chunk.source()),
                        firstNonBlank(parsedSource.section(), chunk == null ? "" : chunk.section()),
                        firstNonBlank(parsedSource.chunkId(), chunk == null ? "" : chunk.chunkId()),
                        chunk == null ? 0.0 : chunk.score(),
                        "" /* ScoredChunk не хранит происхождение: заполнит вызывающий код. */);
                sourceList.add(source);
                sources.putIfAbsent(source.index(), source);
            }

            List<RagQuote> quotes = new ArrayList<>();
            int verified = 0;
            for (RagCitationParser.ParsedQuote parsedQuote : parsed.quotes()) {
                RagSource source = sources.get(parsedQuote.sourceIndex());
                ScoredChunk chunk = chunkFor(source, chunks, byId);
                if (chunk == null && inRange(parsedQuote.sourceIndex(), chunks.size())) {
                    chunk = chunks.get(parsedQuote.sourceIndex() - 1);
                }
                String quoteSource = source != null && !source.source().isBlank()
                        ? source.source()
                        : chunk == null ? "" : chunk.source();
                String quoteSection = source != null && !source.section().isBlank()
                        ? source.section()
                        : chunk == null ? "" : chunk.section();
                String quoteChunkId = source != null && !source.chunkId().isBlank()
                        ? source.chunkId()
                        : chunk == null ? "" : chunk.chunkId();

                RagCitationVerifier.Verification verification = chunk == null
                        ? new RagCitationVerifier.Verification(false, SOURCE_NOT_FOUND)
                        : verifier.verify(parsedQuote.text(), chunk.text());
                if (verification.verified()) {
                    verified++;
                }
                quotes.add(new RagQuote(
                        parsedQuote.index(), parsedQuote.text(), parsedQuote.sourceIndex(),
                        quoteSource, quoteSection, quoteChunkId,
                        verification.verified(), verification.reason()));
            }

            return new RagAnswer(answer, false, "", sourceList, quotes,
                    verified, quotes.size() - verified,
                    !sourceList.isEmpty(), !quotes.isEmpty(), parsed.error());
        } catch (RuntimeException e) {
            return new RagAnswer(fallback(raw), false, "", List.of(), List.of(),
                    0, 0, false, false, "Не удалось разобрать ответ: " + message(e));
        }
    }

    private static List<ScoredChunk> chunks(List<ScoredChunk> context) {
        List<ScoredChunk> chunks = new ArrayList<>();
        if (context == null) {
            return chunks;
        }
        for (ScoredChunk chunk : context) {
            if (chunk != null) {
                chunks.add(chunk);
            }
        }
        return chunks;
    }

    private static ScoredChunk chunkFor(RagCitationParser.ParsedSource source,
                                        List<ScoredChunk> chunks,
                                        Map<String, ScoredChunk> byId) {
        if (source == null) {
            return null;
        }
        if (source.chunkId() != null && !source.chunkId().isBlank()) {
            ScoredChunk chunk = byId.get(source.chunkId());
            if (chunk != null) {
                return chunk;
            }
        }
        return inRange(source.index(), chunks.size()) ? chunks.get(source.index() - 1) : null;
    }

    private static ScoredChunk chunkFor(RagSource source, List<ScoredChunk> chunks,
                                        Map<String, ScoredChunk> byId) {
        if (source == null) {
            return null;
        }
        if (!source.chunkId().isBlank()) {
            ScoredChunk chunk = byId.get(source.chunkId());
            if (chunk != null) {
                return chunk;
            }
        }
        return inRange(source.index(), chunks.size()) ? chunks.get(source.index() - 1) : null;
    }

    private static boolean inRange(int index, int size) {
        return index >= 1 && index <= size;
    }

    private static String fallback(String raw) {
        return raw == null ? "" : raw.strip();
    }

    private static String firstNonBlank(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? (fallback == null ? "" : fallback) : preferred;
    }

    private static String message(RuntimeException e) {
        String value = e.getMessage();
        return value == null || value.isBlank() ? e.getClass().getSimpleName() : value;
    }
}
