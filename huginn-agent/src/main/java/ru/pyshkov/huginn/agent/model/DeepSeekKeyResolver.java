package ru.pyshkov.huginn.agent.model;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class DeepSeekKeyResolver {

    private DeepSeekKeyResolver() {
    }

    public static String resolve(String configured) {
        if (configured != null && !configured.isBlank()) {
            return configured.strip();
        }
        String env = System.getenv("DEEPSEEK_API_KEY");
        if (env != null && !env.isBlank()) {
            return env.strip();
        }
        String keychain = keychain();
        if (keychain != null && !keychain.isBlank()) {
            return keychain.strip();
        }
        throw new IllegalStateException(
                "Не задан ключ DeepSeek: DEEPSEEK_API_KEY или Keychain deepseek-api-key");
    }

    private static String keychain() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("mac")) {
            return null;
        }
        String user = System.getenv("USER");
        if (user == null || user.isBlank()) {
            user = System.getProperty("user.name", "");
        }
        try {
            Process process = new ProcessBuilder(
                    "security", "find-generic-password",
                    "-a", user, "-s", "deepseek-api-key", "-w")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            return new String(process.getInputStream().readAllBytes()).strip();
        } catch (Exception e) {
            return null;
        }
    }
}
