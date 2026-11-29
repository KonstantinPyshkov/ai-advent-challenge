package ru.pyshkov.huginn.mcp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class McpServersLoaderSelfTest {

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("mcp-config-test");
        Path file = dir.resolve("servers.json");
        Files.writeString(file, """
                {"servers": [
                  {"name": "cbr", "runner": "docker", "image": "huginn/mcp-cbr:0.1.11",
                   "env": {"MCP_CBR_LOG_LEVEL": "ERROR"}, "timeoutSeconds": 15,
                   "excludeTools": ["greet"],
                   "volumes": ["huginn-mcp-monitor:/data"]},
                  {"name": "local", "runner": "stdio", "command": "python",
                   "args": ["-m", "server"], "enabled": false}
                ]}
                """);

        List<McpServerConfig> configs = McpServersLoader.load(file);
        require(configs.size() == 2, "ожидалось 2 сервера, получено " + configs.size());
        McpServerConfig cbr = configs.get(0);
        require("docker".equals(cbr.runner()), "runner: " + cbr.runner());
        require(cbr.timeoutSeconds() == 15, "timeout: " + cbr.timeoutSeconds());
        require(cbr.excludes("greet"), "excludeTools не прочитан");
        require("ERROR".equals(cbr.env().get("MCP_CBR_LOG_LEVEL")), "env не прочитан");
        require(List.of("huginn-mcp-monitor:/data").equals(cbr.volumes()),
                "volumes не прочитан: " + cbr.volumes());
        require(configs.get(1).volumes().isEmpty(),
                "у stdio volumes должен быть пустым");
        require(!configs.get(1).enabled(), "disabled-флаг потерян");

        Path badVolume = dir.resolve("bad-volume.json");
        Files.writeString(badVolume, """
                {"servers": [
                  {"name": "bad", "runner": "docker", "image": "img",
                   "volumes": ["/Users/me/data:/data"]}
                ]}
                """);
        boolean volumeRejected = false;
        try {
            McpServersLoader.load(badVolume);
        } catch (IllegalArgumentException e) {
            volumeRejected = true;
        }
        require(volumeRejected, "путь хоста в volumes должен отклоняться");
        for (String bad : List.of("~/data:/data", "./data:/data", "/tmp/data:/data")) {
            Path badFile = dir.resolve("bad-" + Math.abs(bad.hashCode()) + ".json");
            Files.writeString(badFile, "{\"servers\":[{\"name\":\"bad\",\"runner\":\"docker\","
                    + "\"image\":\"img\",\"volumes\":[\"" + bad + "\"]}]}");
            boolean rejected = false;
            try {
                McpServersLoader.load(badFile);
            } catch (IllegalArgumentException e) {
                rejected = true;
            }
            require(rejected, "volume должен отклоняться: " + bad);
        }

        require(McpServersLoader.load(dir.resolve("missing.json")).isEmpty(),
                "отсутствующий файл должен давать пустой список");

        Path broken = dir.resolve("broken.json");
        Files.writeString(broken, "{ not json");
        boolean rejected = false;
        try {
            McpServersLoader.load(broken);
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        require(rejected, "битый конфиг должен отклоняться");
        System.out.println("McpServersLoaderSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
