package ru.pyshkov.huginn.agent.index;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Детерминированный разбор исходного текста: границы блоков, предложений и секций.
 *
 * <p>Разбор не зависит от стратегии нарезки и используется и чанкерами, и метриками.
 * Для Markdown блоками считаются заголовки, абзацы, списки, таблицы и блоки кода.
 * Для Java отдельными блоками являются объявления типов и методов (сигнатура вместе
 * с телом), а также промежуточный текст между объявлениями.</p>
 */
final class DocumentStructure {

    private static final Pattern HEADING = Pattern.compile("^#{1,6}(\\s|$)");
    private static final Pattern LIST_ITEM = Pattern.compile("^(•|-\\s|\\*\\s|\\d+[.)]\\s).*", Pattern.DOTALL);
    private static final Pattern TYPE = Pattern.compile("\\b(class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern CONTROL = Pattern.compile(
            "^(if|for|while|switch|catch|else|do|try|synchronized\\s*\\()");
    private static final Pattern NAME_BEFORE_PAREN = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*$");

    private DocumentStructure() {
    }

    enum Kind {
        HEADING, PARAGRAPH, LIST, TABLE, CODE, JAVA_CLASS, JAVA_METHOD, JAVA_TEXT
    }

    enum Protection {
        NONE, LIST, TABLE, CODE
    }

    /**
     * Блок исходного текста.
     *
     * @param start           начало блока в исходном тексте, включительно
     * @param end             конец блока в исходном тексте, исключительно
     * @param kind            вид блока
     * @param section         секция документа, к которой относится блок
     * @param header          строка заголовка для вставки в чанк
     * @param naturalHeader   блок сам начинается с заголовка или сигнатуры
     * @param protectionStart начало защищённого блока или -1
     * @param protectionEnd   конец защищённого блока или -1
     * @param protection      вид защищённого блока
     */
    record Block(int start,
                 int end,
                 Kind kind,
                 String section,
                 String header,
                 boolean naturalHeader,
                 int protectionStart,
                 int protectionEnd,
                 Protection protection) {
    }

    record Sentence(int start, int end) {
    }

    /** Разрешение секции по смещению в исходном тексте. */
    interface SectionResolver {
        String sectionAt(int offset);
    }

    private static final class Decl {
        private final int start;
        private final int bodyStart;
        private int bodyEnd;
        private int end;
        private final String name;
        private final Kind kind;
        private final String signature;
        private final String signatureLine;
        private Decl parent;

        private Decl(int start, int bodyStart, String name, Kind kind,
                     String signature, String signatureLine) {
            this.start = start;
            this.bodyStart = bodyStart;
            this.bodyEnd = bodyStart;
            this.end = start;
            this.name = name;
            this.kind = kind;
            this.signature = signature;
            this.signatureLine = signatureLine;
        }
    }

    private static final class JavaAnalysis {
        private final List<Decl> decls;

        private JavaAnalysis(List<Decl> decls) {
            this.decls = decls;
        }
    }

    private record Line(int start, int end) {
    }

    static List<Block> blocks(CorpusDocument doc) {
        return doc.type() == DocumentType.MARKDOWN
                ? markdownBlocks(doc.text())
                : javaBlocks(doc.text());
    }

    static SectionResolver resolver(CorpusDocument doc) {
        if (doc.type() == DocumentType.MARKDOWN) {
            List<Line> lines = lines(doc.text());
            List<int[]> starts = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (Line line : lines) {
                String trimmed = doc.text().substring(line.start(), line.end()).strip();
                if (isHeading(trimmed)) {
                    starts.add(new int[]{line.start()});
                    names.add(trimmed);
                }
            }
            return offset -> {
                String result = "";
                for (int i = 0; i < starts.size(); i++) {
                    if (starts.get(i)[0] <= offset) {
                        result = names.get(i);
                    } else {
                        break;
                    }
                }
                return result;
            };
        }
        JavaAnalysis analysis = parseJava(doc.text());
        return offset -> javaSectionAt(analysis.decls, offset);
    }

    static List<Sentence> sentences(String text) {
        List<Sentence> result = new ArrayList<>();
        int start = firstNonWhitespace(text, 0);
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                int after = i + 1;
                if (after >= text.length() || Character.isWhitespace(text.charAt(after))) {
                    int next = after;
                    while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
                        next++;
                    }
                    boolean boundary = next >= text.length()
                            || Character.isUpperCase(text.charAt(next))
                            || Character.isDigit(text.charAt(next));
                    if (boundary) {
                        if (i + 1 > start) {
                            result.add(new Sentence(start, i + 1));
                        }
                        start = next;
                        i = next;
                        continue;
                    }
                }
            }
            i++;
        }
        return result;
    }

    static boolean hasHeadings(String text) {
        for (Line line : lines(text)) {
            if (isHeading(text.substring(line.start(), line.end()).strip())) {
                return true;
            }
        }
        return false;
    }

    static Set<String> methodNames(List<Block> blocks) {
        Set<String> names = new HashSet<>();
        for (Block block : blocks) {
            if (block.kind() == Kind.JAVA_METHOD && !block.section().isBlank()) {
                names.add(block.section());
            }
        }
        return names;
    }

    private static List<Block> markdownBlocks(String text) {
        List<Line> lines = lines(text);
        List<Block> blocks = new ArrayList<>();
        String section = "";
        int i = 0;
        while (i < lines.size()) {
            Line line = lines.get(i);
            String raw = text.substring(line.start(), line.end());
            String trimmed = raw.strip();
            if (trimmed.isEmpty()) {
                i++;
                continue;
            }
            if (isHeading(trimmed)) {
                section = trimmed;
                blocks.add(new Block(line.start(), line.end(), Kind.HEADING, section, section,
                        true, -1, -1, Protection.NONE));
                i++;
                continue;
            }
            if (trimmed.startsWith("```")) {
                int j = i + 1;
                while (j < lines.size()) {
                    String candidate = text.substring(lines.get(j).start(), lines.get(j).end()).strip();
                    if (candidate.startsWith("```")) {
                        break;
                    }
                    j++;
                }
                int end = (j < lines.size() ? lines.get(j).end() : line.end());
                if (j < lines.size() && j > i) {
                    end = lines.get(j).end();
                } else if (j >= lines.size()) {
                    end = lines.get(lines.size() - 1).end();
                }
                blocks.add(new Block(line.start(), end, Kind.CODE, section, section,
                        false, line.start(), end, Protection.CODE));
                i = Math.min(lines.size(), j + 1);
                continue;
            }
            if (trimmed.startsWith("|")) {
                int j = i;
                while (j + 1 < lines.size()) {
                    String next = text.substring(lines.get(j + 1).start(), lines.get(j + 1).end()).strip();
                    if (!next.startsWith("|")) {
                        break;
                    }
                    j++;
                }
                if (j > i) {
                    int end = lines.get(j).end();
                    blocks.add(new Block(line.start(), end, Kind.TABLE, section, section,
                            false, line.start(), end, Protection.TABLE));
                    i = j + 1;
                    continue;
                }
            }
            if (isListItem(trimmed)) {
                int j = i;
                while (j + 1 < lines.size()) {
                    String next = text.substring(lines.get(j + 1).start(), lines.get(j + 1).end()).strip();
                    if (!isListItem(next)) {
                        break;
                    }
                    j++;
                }
                if (j > i) {
                    int end = lines.get(j).end();
                    blocks.add(new Block(line.start(), end, Kind.LIST, section, section,
                            false, line.start(), end, Protection.LIST));
                    i = j + 1;
                    continue;
                }
            }
            int j = i;
            while (j + 1 < lines.size()) {
                Line nextLine = lines.get(j + 1);
                String next = text.substring(nextLine.start(), nextLine.end()).strip();
                if (next.isEmpty() || isHeading(next) || next.startsWith("```")
                        || next.startsWith("|") || isListItem(next)) {
                    break;
                }
                j++;
            }
            int end = lines.get(j).end();
            blocks.add(new Block(line.start(), end, Kind.PARAGRAPH, section, section,
                    false, -1, -1, Protection.NONE));
            i = j + 1;
        }
        return blocks;
    }

    private static List<Block> javaBlocks(String text) {
        JavaAnalysis analysis = parseJava(text);
        Map<Decl, List<Decl>> children = new HashMap<>();
        for (Decl decl : analysis.decls) {
            if (decl.parent != null) {
                children.computeIfAbsent(decl.parent, ignored -> new ArrayList<>()).add(decl);
            }
        }
        for (List<Decl> value : children.values()) {
            value.sort(Comparator.comparingInt(d -> d.start));
        }
        List<Decl> roots = new ArrayList<>();
        for (Decl decl : analysis.decls) {
            if (decl.parent == null) {
                roots.add(decl);
            }
        }
        roots.sort(Comparator.comparingInt(d -> d.start));

        List<Block> blocks = new ArrayList<>();
        int cursor = 0;
        for (Decl root : roots) {
            addJavaGap(text, cursor, root.start, "", "", blocks);
            emitJavaDecl(text, root, children, blocks);
            cursor = Math.max(cursor, root.end);
        }
        addJavaGap(text, cursor, text.length(), "", "", blocks);
        return blocks;
    }

    private static void emitJavaDecl(String text, Decl decl, Map<Decl, List<Decl>> children,
                                     List<Block> blocks) {
        String header = decl.kind == Kind.JAVA_CLASS
                ? "// class " + decl.name
                : "// " + decl.signatureLine;
        List<Decl> nested = children.getOrDefault(decl, List.of());
        if (nested.isEmpty()) {
            if (decl.kind == Kind.JAVA_METHOD) {
                blocks.add(new Block(decl.start, decl.end, Kind.JAVA_METHOD, decl.name, header,
                        true, decl.bodyStart, decl.bodyEnd, Protection.CODE));
            } else {
                blocks.add(new Block(decl.start, decl.end, Kind.JAVA_CLASS, decl.name, header,
                        true, -1, -1, Protection.NONE));
            }
            return;
        }
        int first = nested.get(0).start;
        blocks.add(new Block(decl.start, first, decl.kind, decl.name, header,
                true, -1, -1, Protection.NONE));
        int previous = first;
        for (Decl child : nested) {
            if (child.start > previous) {
                addJavaGap(text, previous, child.start, decl.name, header, blocks);
            }
            emitJavaDecl(text, child, children, blocks);
            previous = child.end;
        }
        if (previous < decl.end) {
            blocks.add(new Block(previous, decl.end, Kind.JAVA_TEXT, decl.name, header,
                    false, -1, -1, Protection.NONE));
        }
    }

    private static void addJavaGap(String text, int start, int end, String section, String header,
                                   List<Block> blocks) {
        if (start >= end) {
            return;
        }
        int lineStart = start;
        int groupStart = -1;
        int groupEnd = -1;
        while (lineStart < end) {
            int lineEnd = text.indexOf('\n', lineStart);
            if (lineEnd < 0 || lineEnd > end) {
                lineEnd = end;
            }
            String content = text.substring(lineStart, lineEnd).strip();
            if (content.isEmpty()) {
                if (groupStart >= 0) {
                    blocks.add(new Block(groupStart, groupEnd, Kind.JAVA_TEXT, section, header,
                            false, -1, -1, Protection.NONE));
                    groupStart = -1;
                }
            } else {
                if (groupStart < 0) {
                    groupStart = lineStart;
                }
                groupEnd = lineEnd;
            }
            lineStart = lineEnd + 1;
        }
        if (groupStart >= 0) {
            blocks.add(new Block(groupStart, groupEnd, Kind.JAVA_TEXT, section, header,
                    false, -1, -1, Protection.NONE));
        }
    }

    /**
     * Возвращает индекс открывающей скобки тела объявления, начиная с {@code start},
     * или {@code -1}. Пропускает строки, комментарии и содержимое круглых скобок
     * (например, аргументы аннотаций), чтобы не принять их за тело.
     */
    static int declarationBodyStart(String text, int start) {
        int index = Math.max(0, start);
        int parens = 0;
        while (index < text.length()) {
            char c = text.charAt(index);
            if (c == '"' || c == '\'') {
                index = skipLiteral(text, index);
                continue;
            }
            if (c == '/' && index + 1 < text.length() && text.charAt(index + 1) == '/') {
                index = skipLineComment(text, index);
                continue;
            }
            if (c == '/' && index + 1 < text.length() && text.charAt(index + 1) == '*') {
                index = skipBlockComment(text, index);
                continue;
            }
            if (c == '(') {
                parens++;
            } else if (c == ')') {
                if (parens > 0) {
                    parens--;
                }
            } else if (c == '{' && parens == 0) {
                return index;
            }
            index++;
        }
        return -1;
    }

    private static JavaAnalysis parseJava(String text) {
        List<Decl> decls = new ArrayList<>();
        List<Decl> stack = new ArrayList<>();
        int statementStart = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                i = skipLiteral(text, i);
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                i = skipLineComment(text, i);
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                i = skipBlockComment(text, i);
                continue;
            }
            if (c == '{') {
                int start = skipWhitespace(text, statementStart, i);
                String raw = start < i ? text.substring(start, i) : "";
                String compact = stripCommentsAndStrings(raw);
                Decl decl = detectDecl(compact, raw, start, i);
                stack.add(decl);
                if (decl != null) {
                    decls.add(decl);
                }
                statementStart = i + 1;
                i++;
                continue;
            }
            if (c == '}') {
                Decl decl = stack.isEmpty() ? null : stack.remove(stack.size() - 1);
                if (decl != null) {
                    decl.bodyEnd = i;
                    decl.end = i + 1;
                }
                statementStart = i + 1;
                i++;
                continue;
            }
            if (c == ';') {
                statementStart = i + 1;
            }
            i++;
        }
        for (Decl decl : decls) {
            if (decl.end <= decl.start) {
                decl.end = text.length();
            }
            if (decl.bodyEnd < decl.bodyStart) {
                decl.bodyEnd = text.length();
            }
        }
        for (Decl decl : decls) {
            Decl parent = null;
            for (Decl candidate : decls) {
                if (candidate == decl) {
                    continue;
                }
                if (candidate.start <= decl.start && candidate.end >= decl.end) {
                    if (parent == null || candidate.end - candidate.start < parent.end - parent.start) {
                        parent = candidate;
                    }
                }
            }
            decl.parent = parent;
        }
        return new JavaAnalysis(decls);
    }

    private static Decl detectDecl(String compact, String raw, int start, int bodyStart) {
        String trimmed = compact.stripLeading();
        if (trimmed.startsWith("new ") || compact.contains("->")) {
            return null;
        }
        if (CONTROL.matcher(trimmed).find()) {
            return null;
        }
        Matcher type = TYPE.matcher(compact);
        if (type.find()) {
            String signature = signatureText(raw);
            return new Decl(start, bodyStart, type.group(2), Kind.JAVA_CLASS,
                    signature, firstLine(signature));
        }
        int paren = compact.lastIndexOf('(');
        if (paren < 0) {
            return null;
        }
        Matcher name = NAME_BEFORE_PAREN.matcher(compact.substring(0, paren).stripTrailing());
        if (!name.find()) {
            return null;
        }
        String method = name.group(1);
        if (method.equals("if") || method.equals("for") || method.equals("while")
                || method.equals("switch") || method.equals("catch") || method.equals("return")
                || method.equals("new")) {
            return null;
        }
        String signature = signatureText(raw);
        if (signature.isBlank()) {
            return null;
        }
        return new Decl(start, bodyStart, method, Kind.JAVA_METHOD,
                signature, methodHeader(signature));
    }

    private static String javaSectionAt(List<Decl> decls, int offset) {
        Decl best = null;
        for (Decl decl : decls) {
            if (decl.start <= offset && offset < decl.end) {
                if (best == null
                        || (decl.kind == Kind.JAVA_METHOD && best.kind != Kind.JAVA_METHOD)
                        || (decl.kind == best.kind && decl.end - decl.start < best.end - best.start)) {
                    best = decl;
                }
            }
        }
        if (best != null) {
            return best.name;
        }
        Decl previous = null;
        for (Decl decl : decls) {
            if (decl.start <= offset && (previous == null || decl.start > previous.start)) {
                previous = decl;
            }
        }
        return previous == null ? "" : previous.name;
    }

    private static String signatureText(String raw) {
        String value = raw;
        while (true) {
            value = value.stripLeading();
            if (value.startsWith("//")) {
                int newline = value.indexOf('\n');
                if (newline < 0) {
                    return "";
                }
                value = value.substring(newline + 1);
                continue;
            }
            if (value.startsWith("/*")) {
                int close = value.indexOf("*/");
                if (close < 0) {
                    return "";
                }
                value = value.substring(close + 2);
                continue;
            }
            return value.strip();
        }
    }

    private static String methodHeader(String signature) {
        StringBuilder header = new StringBuilder();
        for (String line : signature.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("@")) {
                continue;
            }
            if (!header.isEmpty()) {
                header.append(' ');
            }
            header.append(trimmed);
        }
        return header.toString().replaceAll("\\s+", " ").strip();
    }

    private static String firstLine(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        int newline = value.indexOf('\n');
        return (newline < 0 ? value : value.substring(0, newline)).strip();
    }

    private static String stripCommentsAndStrings(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        int i = 0;
        while (i < raw.length()) {
            char c = raw.charAt(i);
            if (c == '/' && i + 1 < raw.length() && raw.charAt(i + 1) == '/') {
                while (i < raw.length() && raw.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < raw.length() && raw.charAt(i + 1) == '*') {
                int close = raw.indexOf("*/", i + 2);
                i = close < 0 ? raw.length() : close + 2;
                out.append(' ');
                continue;
            }
            if (c == '"' || c == '\'') {
                i = skipLiteral(raw, i);
                out.append(' ');
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int skipLiteral(String text, int start) {
        char quote = text.charAt(start);
        if (quote == '"' && start + 2 < text.length()
                && text.charAt(start + 1) == '"' && text.charAt(start + 2) == '"') {
            int close = text.indexOf("\"\"\"", start + 3);
            return close < 0 ? text.length() : close + 3;
        }
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            i++;
        }
        return text.length();
    }

    private static int skipLineComment(String text, int start) {
        int newline = text.indexOf('\n', start + 2);
        return newline < 0 ? text.length() : newline + 1;
    }

    private static int skipBlockComment(String text, int start) {
        int close = text.indexOf("*/", start + 2);
        return close < 0 ? text.length() : close + 2;
    }

    private static int skipWhitespace(String text, int start, int end) {
        int i = Math.max(0, start);
        while (i < end && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int firstNonWhitespace(String text, int from) {
        int i = Math.max(0, from);
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isHeading(String trimmed) {
        return HEADING.matcher(trimmed).find();
    }

    private static boolean isListItem(String trimmed) {
        return trimmed.startsWith("•") || LIST_ITEM.matcher(trimmed).matches();
    }

    private static List<Line> lines(String text) {
        List<Line> result = new ArrayList<>();
        int start = 0;
        int i = 0;
        while (i < text.length()) {
            if (text.charAt(i) == '\n') {
                result.add(new Line(start, i));
                start = i + 1;
            }
            i++;
        }
        result.add(new Line(start, text.length()));
        return result;
    }
}
