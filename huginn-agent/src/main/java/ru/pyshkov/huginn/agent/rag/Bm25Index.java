package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Неизменяемый BM25-индекс по чанкам одной стратегии нарезки.
 *
 * <p>Классическая формула: {@code k1=1.5}, {@code b=0.75},
 * {@code IDF = ln(1 + (N - df + 0.5) / (df + 0.5))}. Поиск потокобезопасен:
 * после {@link #build(List)} состояние не меняется.</p>
 */
public final class Bm25Index {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private final List<IndexedChunk> chunks;
    private final List<Map<String, Integer>> termFrequencies;
    private final int[] lengths;
    private final double averageLength;
    private final Map<String, Integer> documentFrequencies;

    private Bm25Index(List<IndexedChunk> chunks,
                      List<Map<String, Integer>> termFrequencies,
                      int[] lengths,
                      double averageLength,
                      Map<String, Integer> documentFrequencies) {
        this.chunks = chunks;
        this.termFrequencies = termFrequencies;
        this.lengths = lengths;
        this.averageLength = averageLength;
        this.documentFrequencies = documentFrequencies;
    }

    /** Строит индекс; {@code null} в списке пропускается. */
    public static Bm25Index build(List<IndexedChunk> source) {
        List<IndexedChunk> chunks = new ArrayList<>();
        if (source != null) {
            for (IndexedChunk chunk : source) {
                if (chunk != null) {
                    chunks.add(chunk);
                }
            }
        }
        List<Map<String, Integer>> frequencies = new ArrayList<>(chunks.size());
        int[] lengths = new int[chunks.size()];
        Map<String, Integer> documentFrequencies = new HashMap<>();
        long totalLength = 0;
        for (int index = 0; index < chunks.size(); index++) {
            List<String> tokens = LexicalTokenizer.tokenize(chunks.get(index).text());
            Map<String, Integer> counts = new HashMap<>();
            for (String token : tokens) {
                counts.merge(token, 1, Integer::sum);
            }
            for (String term : counts.keySet()) {
                documentFrequencies.merge(term, 1, Integer::sum);
            }
            frequencies.add(Map.copyOf(counts));
            lengths[index] = tokens.size();
            totalLength += tokens.size();
        }
        double averageLength = chunks.isEmpty() ? 0.0 : (double) totalLength / chunks.size();
        return new Bm25Index(List.copyOf(chunks), List.copyOf(frequencies), lengths,
                averageLength, Map.copyOf(documentFrequencies));
    }

    /** Число чанков в индексе. */
    public int size() {
        return chunks.size();
    }

    /**
     * Ищет чанки по запросу без фильтра точных технических токенов.
     *
     * @param query текст запроса
     * @param limit максимум результатов; при {@code limit <= 0} результат пуст
     * @return совпадения со score больше нуля по убыванию score, затем по {@code chunkId}
     */
    public List<Hit> search(String query, int limit) {
        return search(query, limit, false);
    }

    /**
     * Ищет чанки по запросу.
     *
     * <p>При {@code technicalRareOnly=true} в выдачу попадают только чанки,
     * содержащие хотя бы один редкий технический термин запроса. Термин
     * считается техническим, если содержит латинскую букву или цифру и его
     * длина не меньше двух; редким — если document frequency не больше
     * {@code max(2, N / 100)}, где {@code N} — число чанков индекса. Такой
     * фильтр отсекает на книжных вопросах мусор от частых русских слов и
     * распространённых технических слов вроде {@code Ollama} или {@code Docker},
     * но сохраняет точные имена ({@code tool_calls}, {@code AgentEvent}) и
     * версии ({@code 0.1.11}).</p>
     *
     * @param query             текст запроса
     * @param limit             максимум результатов; при {@code limit <= 0} результат пуст
     * @param technicalRareOnly включать только совпадения по редким техническим терминам
     * @return совпадения по убыванию score, затем по {@code chunkId}
     */
    public List<Hit> search(String query, int limit, boolean technicalRareOnly) {
        if (limit <= 0 || chunks.isEmpty() || query == null || query.isBlank()) {
            return List.of();
        }
        Set<String> terms = new LinkedHashSet<>(LexicalTokenizer.tokenize(query));
        if (terms.isEmpty()) {
            return List.of();
        }
        int total = chunks.size();
        int rareDocumentFrequency = Math.max(2, total / 100);
        Set<String> rareTerms = new HashSet<>();
        if (technicalRareOnly) {
            for (String term : terms) {
                int documentFrequency = documentFrequencies.getOrDefault(term, 0);
                if (isTechnicalTerm(term) && documentFrequency > 0
                        && documentFrequency <= rareDocumentFrequency) {
                    rareTerms.add(term);
                }
            }
            if (rareTerms.isEmpty()) {
                return List.of();
            }
        }
        List<Hit> hits = new ArrayList<>();
        for (int document = 0; document < total; document++) {
            Map<String, Integer> counts = termFrequencies.get(document);
            double score = 0.0;
            boolean hasRareTerm = false;
            for (String term : terms) {
                Integer frequency = counts.get(term);
                if (frequency == null || frequency == 0) {
                    continue;
                }
                if (rareTerms.contains(term)) {
                    hasRareTerm = true;
                }
                int documentFrequency = documentFrequencies.getOrDefault(term, 0);
                double idf = Math.log(1.0 + (total - documentFrequency + 0.5)
                        / (documentFrequency + 0.5));
                double normalization = 1.0 - B + B * lengths[document] / averageLength;
                score += idf * (frequency * (K1 + 1.0))
                        / (frequency + K1 * normalization);
            }
            if (score > 0.0 && (!technicalRareOnly || hasRareTerm)) {
                hits.add(new Hit(chunks.get(document), score));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed()
                .thenComparing(hit -> hit.chunk().chunkId()));
        if (hits.size() > limit) {
            return List.copyOf(hits.subList(0, limit));
        }
        return List.copyOf(hits);
    }

    /** Термин содержит латинскую букву или цифру и не короче двух символов. */
    private static boolean isTechnicalTerm(String term) {
        if (term.length() < 2) {
            return false;
        }
        for (int index = 0; index < term.length(); index++) {
            char symbol = term.charAt(index);
            if ((symbol >= 'a' && symbol <= 'z') || (symbol >= 'A' && symbol <= 'Z')
                    || (symbol >= '0' && symbol <= '9')) {
                return true;
            }
        }
        return false;
    }

    /**
     * Совпадение лексического поиска.
     *
     * @param chunk чанк
     * @param score оценка BM25
     */
    public record Hit(IndexedChunk chunk, double score) {
    }
}
