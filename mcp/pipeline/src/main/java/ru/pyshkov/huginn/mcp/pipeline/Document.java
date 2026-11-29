package ru.pyshkov.huginn.mcp.pipeline;

import java.util.List;

/** Документ корпуса: идентификатор, заголовок, теги и текст. */
public record Document(String id, String title, List<String> tags, String text) {

    public Document {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public int chars() {
        return text == null ? 0 : text.length();
    }
}
