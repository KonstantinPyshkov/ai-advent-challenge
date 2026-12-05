package ru.pyshkov.huginn.agent.index;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Структурная нарезка: блоки документа упаковываются жадно до целевого размера.
 *
 * <p>Блоки определяются {@link DocumentStructure}: заголовки, абзацы, списки, таблицы,
 * блоки кода, а для Java — объявления классов и методов. Блок целиком переносится
 * в следующий чанк, если не помещается; разрезается только блок больше целевого
 * размера (по строкам, а слишком длинная строка — по границе предложения или пробела).
 * Заголовок секции добавляется в начало каждого чанка, если чанк сам не начинается
 * с заголовка/сигнатуры. Добавленный заголовок входит в текст и в {@code chars}.</p>
 */
public final class StructuralChunker implements ChunkingStrategy {

    private static final int DEFAULT_TARGET = 1000;
    private static final String SENTENCE_END = ".!?…";
    private static final Pattern JAVA_DECLARATION =
            Pattern.compile("\\b(package|class|interface|record|enum)\\b");

    private final int target;

    /** Создаёт чанкер с целевым размером 1000 знаков. */
    public StructuralChunker() {
        this(DEFAULT_TARGET);
    }

    /**
     * Создаёт чанкер с заданным целевым размером.
     *
     * @param target положительный целевой размер чанка в знаках
     */
    public StructuralChunker(int target) {
        if (target <= 0) {
            throw new IllegalArgumentException("Целевой размер должен быть положительным: " + target);
        }
        this.target = target;
    }

    @Override
    public String name() {
        return "structural";
    }

    @Override
    public List<RawChunk> chunk(CorpusDocument doc) {
        String text = doc.text();
        if (text.isEmpty()) {
            return List.of();
        }
        boolean java = doc.type() == DocumentType.JAVA;
        List<DocumentStructure.Block> blocks = DocumentStructure.blocks(doc);
        List<Piece> pieces = toPieces(text, blocks);
        List<RawChunk> chunks = new ArrayList<>();
        List<Piece> current = new ArrayList<>();
        String section = "";
        String prefix = "";
        for (Piece piece : pieces) {
            boolean sectionBreak = !current.isEmpty()
                    && !piece.block().section().equals(section);
            boolean headingBreak = !current.isEmpty()
                    && piece.block().kind() == DocumentStructure.Kind.HEADING;
            boolean onlyHeadings = onlyHeadings(current);
            boolean fits = !current.isEmpty()
                    && prefix.length() + (piece.end() - current.get(0).start()) <= target;
            // Чанк из одних заголовков не закрываем сами по себе: он обязан забрать
            // следующий блок (или его первый piece), иначе заголовок оторвётся от текста.
            boolean closeHeadingOnly = headingBreak && !onlyHeadings;
            boolean overflow = !fits && !onlyHeadings;
            // Java-фрагмент без объявления не оставляем отдельным чанком: либо текущий
            // чанк ещё не содержит объявления, либо следующий piece — такой фрагмент
            // (импорт, закрывающая скобка). Присоединяем его, чтобы не терять контекст.
            boolean currentDeclared = hasDeclaration(current, prefix, text);
            boolean nextDeclared = hasDeclaration(piece, text);
            boolean keepJavaFragment = java && (!currentDeclared || !nextDeclared);
            if (!current.isEmpty() && !keepJavaFragment
                    && (sectionBreak || closeHeadingOnly || overflow)) {
                chunks.add(toChunk(text, current, prefix, section, chunks.size()));
                current = new ArrayList<>();
            }
            if (current.isEmpty()) {
                section = piece.block().section();
                prefix = prefixFor(doc, piece, text);
            } else if (java && !currentDeclared && nextDeclared) {
                section = piece.block().section();
            }
            current.add(piece);
        }
        if (!current.isEmpty()) {
            chunks.add(toChunk(text, current, prefix, section, chunks.size()));
        }
        return chunks;
    }

    private static boolean onlyHeadings(List<Piece> pieces) {
        if (pieces.isEmpty()) {
            return false;
        }
        for (Piece piece : pieces) {
            if (piece.block().kind() != DocumentStructure.Kind.HEADING) {
                return false;
            }
        }
        return true;
    }

    private static RawChunk toChunk(String text, List<Piece> pieces, String prefix,
                                     String section, int ordinal) {
        Piece first = pieces.get(0);
        Piece last = pieces.get(pieces.size() - 1);
        String body = text.substring(first.start(), last.end());
        return new RawChunk(prefix + body, section, ordinal);
    }

    private static String prefixFor(CorpusDocument doc, Piece piece, String text) {
        if (piece.natural()) {
            return "";
        }
        DocumentStructure.Block block = piece.block();
        if (doc.type() == DocumentType.MARKDOWN) {
            return block.header().isBlank() ? "" : block.header() + "\n\n";
        }
        if (block.kind() == DocumentStructure.Kind.JAVA_METHOD) {
            return declaration(text, block.start(), block.protectionStart());
        }
        if (block.kind() == DocumentStructure.Kind.JAVA_CLASS) {
            return declaration(text, block.start(),
                    DocumentStructure.declarationBodyStart(text, block.start()));
        }
        return "";
    }

    private static String declaration(String text, int start, int bodyStart) {
        if (bodyStart <= start || bodyStart > text.length()) {
            return "";
        }
        String declaration = text.substring(start, bodyStart).stripTrailing();
        return declaration.isBlank() ? "" : declaration + "\n";
    }

    private static boolean hasDeclaration(List<Piece> pieces, String prefix, String text) {
        if (!prefix.isBlank()) {
            return true;
        }
        for (Piece piece : pieces) {
            if (hasDeclaration(piece, text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDeclaration(Piece piece, String text) {
        DocumentStructure.Kind kind = piece.block().kind();
        if (kind == DocumentStructure.Kind.JAVA_CLASS
                || kind == DocumentStructure.Kind.JAVA_METHOD) {
            return true;
        }
        return JAVA_DECLARATION.matcher(text.substring(piece.start(), piece.end())).find();
    }

    private List<Piece> toPieces(String text, List<DocumentStructure.Block> blocks) {
        List<Piece> pieces = new ArrayList<>();
        for (DocumentStructure.Block block : blocks) {
            if (block.end() - block.start() <= target) {
                pieces.add(new Piece(block, block.start(), block.end(), block.naturalHeader()));
            } else {
                splitBlock(text, block, pieces);
            }
        }
        return pieces;
    }

    private void splitBlock(String text, DocumentStructure.Block block, List<Piece> pieces) {
        int currentStart = -1;
        int currentEnd = -1;
        for (int[] line : lines(text, block.start(), block.end())) {
            int lineStart = line[0];
            int lineEnd = line[1];
            if (lineEnd - lineStart > target) {
                if (currentStart >= 0) {
                    pieces.add(piece(block, currentStart, currentEnd));
                    currentStart = -1;
                }
                splitLine(text, block, lineStart, lineEnd, pieces);
                continue;
            }
            if (currentStart >= 0 && lineEnd - currentStart <= target) {
                currentEnd = lineEnd;
            } else {
                if (currentStart >= 0) {
                    pieces.add(piece(block, currentStart, currentEnd));
                }
                currentStart = lineStart;
                currentEnd = lineEnd;
            }
        }
        if (currentStart >= 0) {
            pieces.add(piece(block, currentStart, currentEnd));
        }
    }

    private static Piece piece(DocumentStructure.Block block, int start, int end) {
        return new Piece(block, start, end, block.naturalHeader() && start == block.start());
    }

    private void splitLine(String text, DocumentStructure.Block block, int start, int end,
                           List<Piece> pieces) {
        int cursor = start;
        while (end - cursor > target) {
            int cut = findCut(text, cursor, end);
            if (cut <= cursor) {
                cut = Math.min(end, cursor + target);
            }
            pieces.add(piece(block, cursor, cut));
            cursor = cut;
        }
        if (cursor < end) {
            pieces.add(piece(block, cursor, end));
        }
    }

    private int findCut(String text, int start, int end) {
        int limit = Math.min(end, start + target);
        int sentence = -1;
        int space = -1;
        for (int i = start; i < limit; i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                space = i + 1;
                if (i > start && SENTENCE_END.indexOf(text.charAt(i - 1)) >= 0) {
                    sentence = i + 1;
                }
            }
        }
        int cut = sentence >= 0 ? sentence : (space >= 0 ? space : limit);
        if (cut <= start) {
            cut = limit;
        }
        if (cut < end && cut > start
                && Character.isHighSurrogate(text.charAt(cut - 1))
                && Character.isLowSurrogate(text.charAt(cut))) {
            cut++;
        }
        return Math.min(cut, end);
    }

    private static List<int[]> lines(String text, int start, int end) {
        List<int[]> result = new ArrayList<>();
        int cursor = start;
        while (cursor < end) {
            int newline = text.indexOf('\n', cursor);
            int lineEnd = newline < 0 || newline >= end ? end : newline + 1;
            result.add(new int[]{cursor, lineEnd});
            cursor = lineEnd;
        }
        return result;
    }

    private record Piece(DocumentStructure.Block block, int start, int end, boolean natural) {
    }
}
