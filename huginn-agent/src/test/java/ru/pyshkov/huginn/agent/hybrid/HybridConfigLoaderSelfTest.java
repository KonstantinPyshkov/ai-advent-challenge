package ru.pyshkov.huginn.agent.hybrid;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Самотест загрузчика конфигурации и запросов Дня 30. */
public final class HybridConfigLoaderSelfTest {

    public static void main(String[] args) throws Exception {
        Path root = Path.of("config/day30");
        realConfig(root);
        brokenConfig();
        unknownScenarioIds(root);
        System.out.println("HybridConfigLoaderSelfTest OK");
    }

    private static void realConfig(Path root) {
        HybridConfig config = new HybridConfigLoader().load(root.resolve("hybrid.json"));
        require(config.configured(), "конфиг Дня 30: " + config.problem());
        require(config.usable(), "конфиг Дня 30 выключен");
        require(config.version() == HybridConfig.VERSION, "version: " + config.version());
        require(config.localNumCtx() == 8192, "localNumCtx: " + config.localNumCtx());
        require(config.localMaxOutputTokens() == 400,
                "localMaxOutputTokens: " + config.localMaxOutputTokens());
        require("deepseek-flash".equals(config.cloudModel()),
                "cloudModel: " + config.cloudModel());
        // Значение калибруется под длину облачных ответов: важна не цифра,
        // а то, что лимит задан и не меньше локального.
        require(config.cloudMaxOutputTokens() > 0,
                "cloudMaxOutputTokens: " + config.cloudMaxOutputTokens());
        require(config.cloudMaxOutputTokens() >= config.localMaxOutputTokens(),
                "cloudMaxOutputTokens " + config.cloudMaxOutputTokens()
                        + " меньше localMaxOutputTokens "
                        + config.localMaxOutputTokens());
        require(config.minAnswerChars() == 40,
                "minAnswerChars: " + config.minAnswerChars());
        require(config.budgetReserveTokens() == 400,
                "budgetReserveTokens: " + config.budgetReserveTokens());
        require("http://127.0.0.1:1".equals(config.offlineProbeUrl()),
                "offlineProbeUrl: " + config.offlineProbeUrl());

        HybridConfig.Scenario run = config.scenario(HybridConfig.SCENARIO_RUN);
        HybridConfig.Scenario smoke = config.scenario(HybridConfig.SCENARIO_SMOKE);
        require(run != null, "сценарий run");
        require(smoke != null, "сценарий smoke");
        require(run.allQueries(), "run должен брать все запросы");
        require(run.reportPath().endsWith("data/day30/hybrid-run.json"),
                "run.report: " + run.reportPath());
        require(smoke.reportPath().endsWith("data/day30/hybrid-smoke.json"),
                "smoke.report: " + smoke.reportPath());
        require(smoke.ids() != null && smoke.ids().size() == 6,
                "smoke.ids: " + smoke.ids());
        require(smoke.ids().equals(List.of("simple-1", "private-1", "complex-1",
                        "long-1", "strict-1", "complex-3")),
                "smoke.ids порядок: " + smoke.ids());

        HybridQuestionLoader loader = new HybridQuestionLoader();
        List<HybridQuery> queries = loader.load(root.resolve("queries.json"));
        require(queries.size() == HybridQuestionLoader.REQUIRED_QUERIES,
                "запросов: " + queries.size());
        Set<String> ids = new LinkedHashSet<>();
        int privateCount = 0;
        int longCount = 0;
        for (HybridQuery query : queries) {
            require(ids.add(query.id()), "повторяющийся id: " + query.id());
            if ("private".equals(query.category())) {
                privateCount++;
            }
            if (query.isLong()) {
                longCount++;
                require(query.text().length() >= HybridQuestionLoader.MIN_LONG_CHARS,
                        "длинный документ " + query.id() + " короче нормы: "
                                + query.text().length());
                require(query.text().contains("Вопрос: "),
                        "в длинном документе нет вопроса: " + query.id());
                require(query.text().contains("30 календарных дней"),
                        "в документе нет срока 30 дней: " + query.id());
                require(query.text().contains("45 календарных дней"),
                        "в документе нет срока 45 дней: " + query.id());
            }
        }
        require(privateCount == HybridQuestionLoader.REQUIRED_PRIVATE,
                "приватных запросов: " + privateCount);
        require(longCount == 2, "длинных запросов: " + longCount);
        List<HybridQuery> smokeQueries = loader.load(root.resolve("queries.json"),
                smoke.ids());
        require(smokeQueries.size() == 6, "smoke-запросов: " + smokeQueries.size());
        require("simple-1".equals(smokeQueries.get(0).id()), "smoke порядок");
        List<HybridQuery> offline = loader.offline(root.resolve("queries.json"));
        require(offline.size() == HybridQuestionLoader.OFFLINE_QUERIES,
                "офлайн-запросов: " + offline.size());

        HybridRouter router = new HybridRouter();
        for (HybridQuery query : queries) {
            if (query.isLong()) {
                HybridRouter.Decision decision = router.route(query.text(), true,
                        config.localNumCtx(), config.budgetReserveTokens());
                require(decision.route() == HybridRouter.Route.CLOUD,
                        "длинный " + query.id() + " должен уходить в облако: "
                                + decision);
            }
        }
    }

    private static void brokenConfig() throws Exception {
        Path broken = Files.createTempFile("day30-broken", ".json");
        try {
            Files.writeString(broken, "{", StandardCharsets.UTF_8);
            HybridConfig config = new HybridConfigLoader().load(broken);
            require(!config.configured(), "битый конфиг должен быть выключен");
            require(config.problem() != null && !config.problem().isBlank(),
                    "битый конфиг без причины");
            require(!config.usable(), "битый конфиг не должен запускаться");
            require(!config.enabled(), "битый конфиг не должен быть включён");
        } finally {
            Files.deleteIfExists(broken);
        }
        HybridConfig missing = new HybridConfigLoader()
                .load(Path.of("config/day30/нет-такого.json"));
        require(!missing.configured(), "отсутствующий конфиг должен быть выключен");
        require(missing.problem().contains("не найден"),
                "причина отсутствия: " + missing.problem());
    }

    private static void unknownScenarioIds(Path root) throws Exception {
        Path dir = Files.createTempDirectory("day30-config");
        try {
            Path queries = root.resolve("queries.json");
            Path configFile = dir.resolve("hybrid.json");
            String source = Files.readString(root.resolve("hybrid.json"),
                    StandardCharsets.UTF_8);
            String broken = source.replace("\"simple-1\"", "\"нет-такого\"");
            Files.writeString(configFile, broken, StandardCharsets.UTF_8);
            HybridConfig config = new HybridConfigLoader().load(configFile);
            require(!config.configured(),
                    "конфиг с неизвестным id сценария должен быть выключен");
            require(config.problem().contains("нет-такого")
                            || config.problem().contains("не найден"),
                    "причина неизвестного id: " + config.problem());
            require(Files.isRegularFile(queries), "файл запросов должен остаться");
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void deleteRecursively(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
