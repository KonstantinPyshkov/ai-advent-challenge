package ru.pyshkov.huginn.agent.index;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Метрики сравнения стратегий нарезки. Не зависит от хранилища.
 *
 * <p>Размеры считаются по полю {@link IndexedChunk#chars()}, то есть по тексту,
 * который реально уходит на эмбеддинг (включая добавленный заголовок секции).
 * p50 и p95 — nearest-rank по отсортированному списку размеров:
 * ранг {@code ceil(p/100 * n)}, индекс {@code ранг - 1}.</p>
 *
 * <p>Разрывы определяются по исходному тексту детерминированно. Начало чанка
 * восстанавливается поиском текста чанка в документе (при добавленном заголовке
 * заголовок отбрасывается). Разрыв предложения — начало чанка строго внутри
 * спана предложения; предложения строятся {@link DocumentStructure#sentences(String)}:
 * текст до {@code [.!?…]}, после которого пробел/конец строки/конца документа, а
 * следующая непробельная буква заглавная или цифра. Разрывы списка, таблицы и кода
 * считаются по числу защищённых блоков, внутрь которых попало начало хотя бы одного
 * чанка (для Java защищённый блок — тело метода).</p>
 *
 * <p>Чанк без контекста: для Markdown — чанк без строки заголовка, если в документе
 * заголовки есть; для Java — чанк, в котором нет ни ключевого слова объявления типа
 * или пакета ({@code package}, {@code class}, {@code interface}, {@code record},
 * {@code enum}) как отдельного слова, ни строки сигнатуры метода.</p>
 */
public final class IndexMetrics {

    private static final Pattern HEADING_LINE = Pattern.compile("(?m)^#{1,6}(\\s|$)");
    private static final Pattern JAVA_CONTEXT =
            Pattern.compile("\\b(package|class|interface|record|enum)\\b");
    private static final int MAX_PREFIX_LINES = 5;

    private IndexMetrics() {
    }

    /** Статистика размеров чанков в знаках. */
    public record CharStats(int min, int p50, int avg, int p95, int max) {
    }

    /** Гистограмма размеров чанков. */
    public record Histogram(int lt300, int from300to599, int from600to899,
                            int from900to1199, int from1200to1499, int ge1500) {

        /** Сумма всех корзин. */
        public int sum() {
            return lt300 + from300to599 + from600to899
                    + from900to1199 + from1200to1499 + ge1500;
        }
    }

    /** Число разрывов по видам. */
    public record BreakStats(int sentence, int list, int table, int code) {
    }

    /** Считает минимум, p50, среднее, p95 и максимум по размерам чанков. */
    public static CharStats chars(List<IndexedChunk> chunks) {
        if (chunks.isEmpty()) {
            return new CharStats(0, 0, 0, 0, 0);
        }
        int[] sizes = sizes(chunks);
        Arrays.sort(sizes);
        long sum = 0;
        for (int size : sizes) {
            sum += size;
        }
        return new CharStats(sizes[0], nearestRank(sizes, 50),
                (int) Math.round(sum / (double) sizes.length), nearestRank(sizes, 95),
                sizes[sizes.length - 1]);
    }

    /** Считает гистограмму размеров. */
    public static Histogram histogram(List<IndexedChunk> chunks) {
        int lt300 = 0;
        int from300to599 = 0;
        int from600to899 = 0;
        int from900to1199 = 0;
        int from1200to1499 = 0;
        int ge1500 = 0;
        for (IndexedChunk chunk : chunks) {
            int size = chunk.chars();
            if (size < 300) {
                lt300++;
            } else if (size < 600) {
                from300to599++;
            } else if (size < 900) {
                from600to899++;
            } else if (size < 1200) {
                from900to1199++;
            } else if (size < 1500) {
                from1200to1499++;
            } else {
                ge1500++;
            }
        }
        return new Histogram(lt300, from300to599, from600to899,
                from900to1199, from1200to1499, ge1500);
    }

    /**
     * Число чанков, начало которых не удалось восстановить в исходном тексте.
     * Такие чанки не участвуют в {@link #breaks(CorpusDocument, List)}.
     */
    public static int unresolvedStarts(CorpusDocument doc, List<IndexedChunk> chunks) {
        return resolveStarts(doc, chunks).unresolved();
    }

    /** Считает разрывы предложений и защищённых блоков документа. */
    public static BreakStats breaks(CorpusDocument doc, List<IndexedChunk> chunks) {
        if (chunks.isEmpty()) {
            return new BreakStats(0, 0, 0, 0);
        }
        ResolvedStarts resolved = resolveStarts(doc, chunks);
        if (resolved.unresolved() > 0) {
            System.err.println("IndexMetrics: не удалось восстановить начало "
                    + resolved.unresolved() + " чанков документа " + doc.source()
                    + "; разрывы для них не учтены");
        }
        List<Integer> starts = resolved.starts();
        List<DocumentStructure.Sentence> sentences = DocumentStructure.sentences(doc.text());
        List<DocumentStructure.Block> blocks = DocumentStructure.blocks(doc);
        int sentence = 0;
        for (int start : starts) {
            if (start < 0) {
                continue;
            }
            for (DocumentStructure.Sentence span : sentences) {
                if (start > span.start() && start < span.end()) {
                    sentence++;
                    break;
                }
            }
        }
        int list = 0;
        int table = 0;
        int code = 0;
        for (DocumentStructure.Block block : blocks) {
            if (block.protection() == DocumentStructure.Protection.NONE
                    || block.protectionStart() < 0
                    || block.protectionEnd() <= block.protectionStart()) {
                continue;
            }
            boolean cut = false;
            for (int start : starts) {
                if (start > block.protectionStart() && start < block.protectionEnd()) {
                    cut = true;
                    break;
                }
            }
            if (!cut) {
                continue;
            }
            switch (block.protection()) {
                case LIST -> list++;
                case TABLE -> table++;
                case CODE -> code++;
                default -> {
                }
            }
        }
        return new BreakStats(sentence, list, table, code);
    }

    /** Считает чанки без контекста по правилам из javadoc класса. */
    public static int withoutContext(CorpusDocument doc, List<IndexedChunk> chunks) {
        if (chunks.isEmpty()) {
            return 0;
        }
        if (doc.type() == DocumentType.MARKDOWN) {
            if (!DocumentStructure.hasHeadings(doc.text())) {
                return 0;
            }
            int count = 0;
            for (IndexedChunk chunk : chunks) {
                if (!HEADING_LINE.matcher(chunk.text()).find()) {
                    count++;
                }
            }
            return count;
        }
        List<String> signatures = methodSignatures(DocumentStructure.blocks(doc));
        int count = 0;
        for (IndexedChunk chunk : chunks) {
            String text = chunk.text();
            String normalized = text.replaceAll("\\s+", " ");
            boolean hasTypeContext = JAVA_CONTEXT.matcher(text).find();
            boolean hasSignature = false;
            for (String signature : signatures) {
                if (normalized.contains(signature.replaceAll("\\s+", " "))) {
                    hasSignature = true;
                    break;
                }
            }
            if (!hasTypeContext && !hasSignature) {
                count++;
            }
        }
        return count;
    }

    private static List<String> methodSignatures(List<DocumentStructure.Block> blocks) {
        List<String> signatures = new ArrayList<>();
        for (DocumentStructure.Block block : blocks) {
            if (block.kind() == DocumentStructure.Kind.JAVA_METHOD && !block.header().isBlank()) {
                String header = block.header();
                signatures.add(header.startsWith("// ") ? header.substring(3) : header);
            }
        }
        return signatures;
    }

    private static int[] sizes(List<IndexedChunk> chunks) {
        int[] sizes = new int[chunks.size()];
        for (int index = 0; index < chunks.size(); index++) {
            sizes[index] = chunks.get(index).chars();
        }
        return sizes;
    }

    private static int nearestRank(int[] sorted, int percentile) {
        int rank = (int) Math.ceil(percentile / 100.0 * sorted.length);
        int index = Math.max(0, Math.min(sorted.length - 1, rank - 1));
        return sorted[index];
    }

    private record ResolvedStarts(List<Integer> starts, int unresolved) {
    }

    /**
     * Восстанавливает начала чанков в исходном тексте.
     *
     * <p>Чанк ищется в документе начиная с предыдущего найденного начала. Если
     * добавленный заголовок или многострочная сигнатура мешают точному совпадению,
     * ведущие строки префикса отбрасываются по одной (не более
     * {@value #MAX_PREFIX_LINES}); пустая строка совпадением не считается.
     * Ненайденный чанк помечается {@code -1} и учитывается в
     * {@link ResolvedStarts#unresolved()}.</p>
     */
    private static ResolvedStarts resolveStarts(CorpusDocument doc, List<IndexedChunk> chunks) {
        String text = doc.text();
        List<Integer> starts = new ArrayList<>(chunks.size());
        int cursor = 0;
        int unresolved = 0;
        for (IndexedChunk chunk : chunks) {
            int start = -1;
            String chunkText = chunk.text();
            if (!chunkText.isEmpty()) {
                int bodyStart = 0;
                for (int attempt = 0; attempt <= MAX_PREFIX_LINES
                        && bodyStart < chunkText.length(); attempt++) {
                    String candidate = chunkText.substring(bodyStart);
                    if (!candidate.isBlank()) {
                        start = text.indexOf(candidate, cursor);
                        if (start >= 0) {
                            break;
                        }
                    }
                    int lineEnd = chunkText.indexOf('\n', bodyStart);
                    if (lineEnd < 0) {
                        break;
                    }
                    bodyStart = lineEnd + 1;
                    while (bodyStart < chunkText.length()
                            && (chunkText.charAt(bodyStart) == '\n'
                            || chunkText.charAt(bodyStart) == '\r')) {
                        bodyStart++;
                    }
                }
            }
            starts.add(start);
            if (start >= 0) {
                cursor = start + 1;
            } else {
                unresolved++;
            }
        }
        return new ResolvedStarts(starts, unresolved);
    }
}
