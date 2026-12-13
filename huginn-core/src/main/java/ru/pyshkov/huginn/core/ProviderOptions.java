package ru.pyshkov.huginn.core;

/**
 * Необязательные параметры провайдера для конкретного запроса.
 * Оба поля nullable: null означает «взять значение по умолчанию у порта».
 */
public record ProviderOptions(
        Integer numCtx,
        String keepAlive
) {
    /** Параметры не заданы. */
    public static final ProviderOptions NONE = new ProviderOptions(null, null);
}
