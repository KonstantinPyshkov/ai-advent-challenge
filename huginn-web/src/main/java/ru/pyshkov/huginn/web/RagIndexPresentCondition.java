package ru.pyshkov.huginn.web;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Создаёт SQLite-индекс и прогон проверки только когда RAG включён и файл
 * индекса существует.
 *
 * <p>Проверка идёт по тому же {@code config/rag.json}, что читает приложение,
 * и не создаёт файл индекса: без индекса бин просто не регистрируется.</p>
 */
public final class RagIndexPresentCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        try {
            String configPath = context.getEnvironment()
                    .getProperty("huginn.rag-config", "config/rag.json");
            RagConfig config = new RagConfigLoader().load(Path.of(configPath));
            return config.usable() && Files.isRegularFile(Path.of(config.indexDb()));
        } catch (RuntimeException e) {
            return false;
        }
    }
}
