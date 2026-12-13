package ru.pyshkov.huginn.core;

/**
 * Необязательные параметры провайдера для конкретного запроса.
 * Поля nullable: null означает «взять значение по умолчанию у порта».
 *
 * <p>{@code responseFormat} задаёт JSON-режим провайдера. Сейчас поддерживается
 * только значение {@code "json"}: Ollama получает {@code "format":"json"},
 * DeepSeek — {@code "response_format":{"type":"json_object"}}. Любое другое
 * значение и null JSON-режим не включают.</p>
 */
public record ProviderOptions(
        Integer numCtx,
        String keepAlive,
        String responseFormat
) {
    /** Параметры не заданы. */
    public static final ProviderOptions NONE = new ProviderOptions(null, null, null);

    /** Прежняя сигнатура: JSON-режим не задан. */
    public ProviderOptions(Integer numCtx, String keepAlive) {
        this(numCtx, keepAlive, null);
    }

    /** Включён ли строгий JSON-режим провайдера. */
    public boolean json() {
        return "json".equalsIgnoreCase(responseFormat);
    }
}
