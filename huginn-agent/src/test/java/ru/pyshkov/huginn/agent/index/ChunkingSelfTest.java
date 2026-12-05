package ru.pyshkov.huginn.agent.index;

import java.util.List;
import java.util.regex.Pattern;

/** Самотест стратегий нарезки: fixed и structural. */
public final class ChunkingSelfTest {

    private static final Pattern HEADING = Pattern.compile("^#{1,6}(\\s|$)");

    public static void main(String[] args) {
        fixedKeepsTextAndCount();
        fixedSectionFollowsHeading();
        structuralKeepsBlocksWhole();
        structuralHeadingKeepsFollowingText();
        structuralSplitsLongLineBySpaces();
        structuralJavaKeepsMethodBodyAndSignature();
        structuralJavaNeverLeavesUndeclaredFragments();
        emptyDocumentGivesNoChunks();
        System.out.println("ChunkingSelfTest OK");
    }

    private static void fixedKeepsTextAndCount() {
        String text = "абвгдеёжзийклмнопрстуфхцч";
        CorpusDocument doc = markdown("fixed.md", text);
        List<RawChunk> chunks = new FixedSizeChunker(10).chunk(doc);
        require(chunks.size() == 3, "fixed: чанков " + chunks.size() + " вместо 3");
        StringBuilder joined = new StringBuilder();
        for (int index = 0; index < chunks.size(); index++) {
            RawChunk chunk = chunks.get(index);
            require(chunk.ordinal() == index, "fixed: ordinal " + chunk.ordinal());
            require(chunk.text().length() <= 10, "fixed: чанк длиннее окна");
            joined.append(chunk.text());
        }
        require(joined.toString().equals(text), "fixed: склейка не совпала с текстом");

        String big = "я".repeat(2500);
        List<RawChunk> defaultChunks = new FixedSizeChunker().chunk(markdown("big.md", big));
        require(defaultChunks.size() == 3, "fixed: 2500 знаков дали "
                + defaultChunks.size() + " чанков");
        require(defaultChunks.get(0).text().length() == 1000, "fixed: окно не 1000");
        require(defaultChunks.get(2).text().length() == 500, "fixed: хвост не 500");
    }

    private static void fixedSectionFollowsHeading() {
        String text = "## Раздел\n\n" + "х".repeat(20);
        CorpusDocument doc = markdown("section.md", text);
        List<RawChunk> chunks = new FixedSizeChunker(10).chunk(doc);
        require(chunks.size() == 4, "fixed section: чанков " + chunks.size());
        require("## Раздел".equals(chunks.get(0).section()), "fixed section: " + chunks.get(0).section());
        require("## Раздел".equals(chunks.get(1).section()), "fixed section: " + chunks.get(1).section());
    }

    private static void structuralKeepsBlocksWhole() {
        String md = String.join("\n",
                "## Раздел",
                "",
                "Короткий абзац целиком.",
                "",
                "• пункт один",
                "• пункт два",
                "",
                "| a | b |",
                "| c | d |",
                "",
                "```",
                "код",
                "```",
                "");
        List<RawChunk> chunks = new StructuralChunker(40).chunk(markdown("blocks.md", md));
        require(!chunks.isEmpty(), "structural: нет чанков");
        for (RawChunk chunk : chunks) {
            require(chunk.text().contains("## Раздел"),
                    "structural: нет заголовка в чанке: " + chunk.text());
        }
        require(oneChunkContaining(chunks, "Короткий абзац").contains("Короткий абзац целиком."),
                "structural: абзац разрезан");
        String list = oneChunkContaining(chunks, "• пункт один");
        require(list.contains("• пункт два"), "structural: список разрезан");
        String table = oneChunkContaining(chunks, "| a | b |");
        require(table.contains("| c | d |"), "structural: таблица разрезана");
        String code = oneChunkContaining(chunks, "код");
        require(count(code, "```") == 2, "structural: fence разрезан: " + code);
    }

    private static void structuralHeadingKeepsFollowingText() {
        StringBuilder paragraph = new StringBuilder("НачалоАбзаца");
        for (int index = 0; index < 400; index++) {
            paragraph.append(" слово").append(String.format("%03d", index));
        }
        require(paragraph.length() > 2000, "фикстура: абзац короче 2000 знаков");
        String md = "## Длинный раздел\n\n" + paragraph;
        List<RawChunk> chunks = new StructuralChunker(1000).chunk(markdown("heading.md", md));
        require(chunks.size() > 1, "structural: длинный абзац не разрезан");
        RawChunk first = chunks.get(0);
        require(first.text().startsWith("## Длинный раздел"),
                "structural: первый чанк не начинается с заголовка: " + first.text());
        require(first.text().contains("НачалоАбзаца"),
                "structural: заголовок оторван от начала абзаца");
        for (RawChunk chunk : chunks) {
            require(!onlyHeadingLines(chunk.text()),
                    "structural: чанк состоит только из заголовков: " + chunk.text());
        }
    }

    private static void structuralSplitsLongLineBySpaces() {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < 40; index++) {
            if (index > 0) {
                text.append(' ');
            }
            text.append(String.format("слово%03d", index));
        }
        List<RawChunk> chunks = new StructuralChunker(100).chunk(markdown("long.md", text.toString()));
        require(chunks.size() > 1, "structural: длинный абзац не разрезан");
        for (int index = 0; index < 40; index++) {
            String token = String.format("слово%03d", index);
            int found = 0;
            for (RawChunk chunk : chunks) {
                if (chunk.text().contains(token)) {
                    found++;
                }
            }
            require(found == 1, "structural: токен " + token + " найден " + found + " раз");
        }
        for (RawChunk chunk : chunks) {
            require(chunk.text().length() <= 100,
                    "structural: чанк длиннее цели: " + chunk.text().length());
        }
    }

    private static void structuralJavaKeepsMethodBodyAndSignature() {
        String java = String.join("\n",
                "package ru.test;",
                "",
                "final class Sample {",
                "    void run() {",
                "        int a = 1;",
                "        int b = 2;",
                "        System.out.println(a + b);",
                "    }",
                "}");
        List<RawChunk> chunks = new StructuralChunker(1000).chunk(javaDoc("Sample.java", java));
        require(!chunks.isEmpty(), "structural java: нет чанков");
        String method = oneChunkContaining(chunks, "System.out.println");
        require(method.contains("void run()"), "structural java: сигнатура потеряна");
        require(count(method, "int a = 1;") == 1, "structural java: тело метода разрезано");
        require(count(method, "int b = 2;") == 1, "structural java: тело метода разрезано");
        boolean section = chunks.stream().anyMatch(chunk -> "run".equals(chunk.section()));
        require(section, "structural java: секция метода не найдена");
    }

    private static void structuralJavaNeverLeavesUndeclaredFragments() {
        StringBuilder body = new StringBuilder();
        for (int index = 0; index < 200; index++) {
            body.append("        int value").append(index).append(" = ").append(index).append(";\n");
        }
        String java = "import java.util.List;\n\nfinal class LongSample {\n"
                + "    void big() {\n" + body + "    }\n}\n";
        List<RawChunk> chunks = new StructuralChunker(200)
                .chunk(javaDoc("LongSample.java", java));
        require(chunks.size() > 2, "structural java: слишком мало чанков: " + chunks.size());
        require(chunks.get(0).text().contains("import java.util.List")
                        && chunks.get(0).text().contains("class LongSample"),
                "structural java: импорт оторван от объявления типа");
        int withSignature = 0;
        for (RawChunk chunk : chunks) {
            String text = chunk.text();
            boolean type = text.contains("package ru.test") || text.contains("class LongSample");
            boolean signature = text.contains("void big()");
            require(type || signature, "structural java: чанк без объявления: [" + text + "]");
            require(!text.strip().matches("[}]+"),
                    "structural java: чанк только из закрывающих скобок");
            if (signature) {
                withSignature++;
            }
        }
        require(withSignature > 1, "structural java: фрагменты метода без сигнатуры");
    }

    private static void emptyDocumentGivesNoChunks() {
        CorpusDocument empty = new CorpusDocument("x.md", "x.md", "", DocumentType.MARKDOWN);
        require(new FixedSizeChunker().chunk(empty).isEmpty(), "fixed: пустой документ дал чанки");
        require(new StructuralChunker().chunk(empty).isEmpty(), "structural: пустой документ дал чанки");
    }

    private static String oneChunkContaining(List<RawChunk> chunks, String needle) {
        String result = null;
        for (RawChunk chunk : chunks) {
            if (chunk.text().contains(needle)) {
                require(result == null, "фрагмент " + needle + " встречается в нескольких чанках");
                result = chunk.text();
            }
        }
        require(result != null, "фрагмент не найден: " + needle);
        return result;
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }

    private static boolean onlyHeadingLines(String text) {
        boolean hasHeading = false;
        for (String line : text.split("\\R", -1)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (!HEADING.matcher(trimmed).find()) {
                return false;
            }
            hasHeading = true;
        }
        return hasHeading;
    }

    private static CorpusDocument markdown(String fileName, String text) {
        return new CorpusDocument("data/documents/" + fileName, fileName, text, DocumentType.MARKDOWN);
    }

    private static CorpusDocument javaDoc(String fileName, String text) {
        return new CorpusDocument("data/documents/" + fileName, fileName, text, DocumentType.JAVA);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
