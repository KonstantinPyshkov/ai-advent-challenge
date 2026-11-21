package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryPolicyLoader;
import ru.pyshkov.huginn.core.MemoryKind;

import java.nio.file.Files;
import java.nio.file.Path;

public final class MemoryPolicySelfTest {

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("huginn-policy-");
        try {
            Path file = dir.resolve("memory-policy.json");
            Files.writeString(file, """
                    {
                      "version": 7,
                      "defaultKind": "SINGLE",
                      "facts": [
                        {"key": "срок", "kind": "SINGLE", "aliases": ["дедлайн"]},
                        {"key": "решения", "kind": "LIST", "aliases": ["принятые решения"]}
                      ]
                    }
                    """);
            MemoryPolicy policy = MemoryPolicyLoader.load(file);
            require(policy.source().equals(MemoryPolicy.SOURCE_FILE), "file source");
            require(policy.version() == 7, "version");
            require(policy.resolve("дедлайн").key().equals("срок"), "alias");
            require(policy.resolve("срок").kind() == MemoryKind.SINGLE, "single");
            require(policy.resolve("принятые решения").kind() == MemoryKind.LIST, "list");
            require(policy.resolve("неизвестный").kind() == MemoryKind.SINGLE,
                    "unknown defaults to single");

            MemoryPolicy missing = MemoryPolicyLoader.load(dir.resolve("missing.json"));
            require(missing.source().equals(MemoryPolicy.SOURCE_DEFAULT), "missing default");
            require(missing.rules().size() == 10, "default rules");

            Path broken = dir.resolve("broken.json");
            Files.writeString(broken, "{not json");
            require(MemoryPolicyLoader.load(broken).source().equals(MemoryPolicy.SOURCE_DEFAULT),
                    "broken default");

            Path duplicate = dir.resolve("duplicate.json");
            Files.writeString(duplicate, """
                    {"facts": [
                      {"key": "срок", "kind": "SINGLE", "aliases": ["дедлайн"]},
                      {"key": "статус", "kind": "SINGLE", "aliases": ["дедлайн"]}
                    ]}
                    """);
            require(MemoryPolicyLoader.load(duplicate).source()
                    .equals(MemoryPolicy.SOURCE_DEFAULT), "duplicate alias default");

            System.out.println("MemoryPolicySelfTest OK");
        } finally {
            try (var stream = Files.walk(dir)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                        // best effort
                    }
                });
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
