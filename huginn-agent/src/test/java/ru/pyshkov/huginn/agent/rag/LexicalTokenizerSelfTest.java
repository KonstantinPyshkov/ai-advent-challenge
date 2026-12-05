package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/** Самотест {@link LexicalTokenizer}: идентификаторы, camelCase, словоформы, короткие токены. */
public final class LexicalTokenizerSelfTest {

    public static void main(String[] args) {
        camelCaseKeepsWholeIdentifierAndParts();
        russianWordFormsShareStem();
        surnameFormsShareStem();
        shortTokensAreDropped();
        versionsStayWhole();
        yoAndCaseAreNormalized();
        System.out.println("LexicalTokenizerSelfTest OK");
    }

    private static void camelCaseKeepsWholeIdentifierAndParts() {
        List<String> tokens = LexicalTokenizer.tokenize(
                "Вызови collectToolCalls из адаптера Ollama.");
        require(tokens.contains("collecttoolcalls"),
                "целый идентификатор потерян: " + tokens);
        require(tokens.contains("collect"), "нет части collect: " + tokens);
        require(tokens.contains("tool"), "нет части tool: " + tokens);
        require(tokens.contains("calls"), "нет части calls: " + tokens);
        require(tokens.contains("ollama"), "нет обычного идентификатора: " + tokens);
        require(!tokens.contains("collecttool"), "лишняя часть collecttool: " + tokens);
    }

    private static void russianWordFormsShareStem() {
        List<String> first = LexicalTokenizer.tokenize("крепости");
        List<String> second = LexicalTokenizer.tokenize("крепость");
        require(first.size() == 1, "крепости: " + first);
        require(second.size() == 1, "крепость: " + second);
        require(first.get(0).equals(second.get(0)),
                "стемы не совпали: " + first.get(0) + " vs " + second.get(0));
        require(first.get(0).length() >= 4, "стем слишком короткий: " + first.get(0));
    }

    private static void surnameFormsShareStem() {
        List<String> first = LexicalTokenizer.tokenize("Морозова");
        List<String> second = LexicalTokenizer.tokenize("Морозов");
        require(first.size() == 1 && second.size() == 1,
                "лишние токены: " + first + " / " + second);
        require(first.get(0).equals(second.get(0)),
                "стемы фамилии не совпали: " + first.get(0) + " vs " + second.get(0));
    }

    private static void shortTokensAreDropped() {
        require(LexicalTokenizer.tokenize("я и a 5").isEmpty(),
                "короткие токены не отброшены: " + LexicalTokenizer.tokenize("я и a 5"));
        require(LexicalTokenizer.tokenize("a b c").isEmpty(), "латинские буквы не отброшены");
        require(LexicalTokenizer.tokenize("").isEmpty(), "пустая строка не пуст");
    }

    private static void versionsStayWhole() {
        List<String> tokens = LexicalTokenizer.tokenize("образ huginn/mcp-cbr:0.1.11 и 42");
        require(tokens.contains("0.1.11"), "версия потеряна: " + tokens);
        require(tokens.contains("42"), "число потеряно: " + tokens);
        require(!tokens.contains("0") && !tokens.contains("11"),
                "версия разбита: " + tokens);
        require(tokens.contains("mcp") && tokens.contains("cbr"),
                "идентификаторы с дефисом разобраны неверно: " + tokens);
    }

    private static void yoAndCaseAreNormalized() {
        List<String> tokens = LexicalTokenizer.tokenize("Ёлка");
        require(tokens.equals(List.of("елка")), "ё/регистр: " + tokens);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
