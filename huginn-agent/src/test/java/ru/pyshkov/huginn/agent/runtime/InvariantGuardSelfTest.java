package ru.pyshkov.huginn.agent.runtime;

/**
 * Проверка матчинга терминов без поднятия сервиса.
 *
 * <p>Секретные префиксы вроде {@code sk-} не должны ловить обычные слова
 * {@code risk-based} и {@code task-based}, но обязаны ловить реальное начало
 * токена.</p>
 */
public final class InvariantGuardSelfTest {

    public static void main(String[] args) {
        require(InvariantGuard.containsTerm("используем postgresql", "postgresql"),
                "whole word matched");
        require(!InvariantGuard.containsTerm("postgresqlish", "postgresql"),
                "whole word must not match inside a word");
        require(!InvariantGuard.containsTerm("risk-based подход", "sk-"),
                "sk- must not match inside risk-based");
        require(!InvariantGuard.containsTerm("task-based подход", "sk-"),
                "sk- must not match inside task-based");
        require(InvariantGuard.containsTerm("ключ sk-abc123", "sk-"),
                "sk- must match a real token");
        require(InvariantGuard.containsTerm("sk-abc123", "sk-"),
                "sk- must match at the start");
        require(!InvariantGuard.containsTerm("sk-", "sk-"),
                "bare prefix is not a secret");
        require(InvariantGuard.containsTerm("ghp_abcdef", "ghp_"),
                "ghp_ prefix matched");
        require(InvariantGuard.containsTerm("mypassword=1", "password="),
                "symbol term is a substring");
        require(InvariantGuard.containsTerm("Сделаем rm -rf /tmp", "rm -rf"),
                "phrase with symbols is a substring");
        require(InvariantGuard.containsTerm("консультант по микросервисам",
                        "микросервисам"), "Russian plural form matched");
        require(InvariantGuard.containsTerm("я — ollama", "ollama"),
                "model name matched case-insensitively");
        System.out.println("InvariantGuardSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
