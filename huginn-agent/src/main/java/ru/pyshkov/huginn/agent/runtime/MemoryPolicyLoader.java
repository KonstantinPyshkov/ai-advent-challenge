package ru.pyshkov.huginn.agent.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.MemoryKind;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Загружает {@code config/memory-policy.json}. Любая ошибка формата означает
 * встроенный набор правил: приложение не должно падать из-за конфига.
 */
public final class MemoryPolicyLoader {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_RULES = 64;
    private static final int MAX_KEY_LENGTH = 60;

    private MemoryPolicyLoader() {
    }

    public static MemoryPolicy load(String path) {
        return load(path == null || path.isBlank() ? null : Path.of(path));
    }

    public static MemoryPolicy load(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return MemoryPolicy.defaults();
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            MemoryPolicy policy = parse(text);
            return policy == null ? invalid(path, "некорректная структура") : policy;
        } catch (Exception e) {
            return invalid(path, e.getMessage());
        }
    }

    private static MemoryPolicy parse(String text) throws Exception {
        JsonNode root = JSON.readTree(text);
        if (root == null || !root.isObject()) {
            return null;
        }
        int version = root.path("version").asInt(0);
        MemoryKind defaultKind = kind(root.path("defaultKind").asText("SINGLE"));
        if (defaultKind == null) {
            return null;
        }
        JsonNode facts = root.get("facts");
        if (facts == null || !facts.isArray() || facts.size() > MAX_RULES) {
            return null;
        }
        List<MemoryRule> rules = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        Set<String> aliases = new HashSet<>();
        for (JsonNode node : facts) {
            if (!node.isObject()) {
                return null;
            }
            String key = MemoryRuleKey.of(node.path("key").asText(""));
            if (key == null || !keys.add(key)) {
                return null;
            }
            MemoryKind kind = kind(node.path("kind").asText(""));
            if (kind == null) {
                return null;
            }
            String title = node.path("title").asText("").strip();
            if (title.isEmpty()) {
                title = key;
            }
            List<String> ruleAliases = new ArrayList<>();
            JsonNode aliasNode = node.get("aliases");
            if (aliasNode != null) {
                if (!aliasNode.isArray()) {
                    return null;
                }
                for (JsonNode alias : aliasNode) {
                    String value = MemoryRuleKey.of(alias.asText(""));
                    if (value == null || !aliases.add(value)) {
                        return null;
                    }
                    ruleAliases.add(value);
                }
            }
            rules.add(new MemoryRule(key, title, kind, ruleAliases));
        }
        for (MemoryRule rule : rules) {
            for (String alias : rule.aliases()) {
                if (keys.contains(alias)) {
                    return null;
                }
            }
        }
        return new MemoryPolicy(version, MemoryPolicy.SOURCE_FILE, defaultKind, rules);
    }

    private static MemoryKind kind(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return MemoryKind.valueOf(value.strip().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static MemoryPolicy invalid(Path path, String reason) {
        System.err.println("Huginn memory policy: " + path + " — " + reason
                + "; используется встроенный набор");
        return MemoryPolicy.defaults();
    }

    private static final class MemoryRuleKey {
        private static String of(String raw) {
            String value = MemoryPolicy.normalize(raw);
            if (value.isEmpty() || value.length() > MAX_KEY_LENGTH) {
                return null;
            }
            return value;
        }
    }
}
