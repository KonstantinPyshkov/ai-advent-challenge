package ru.pyshkov.huginn.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.store.SqliteConversationStore;
import ru.pyshkov.huginn.agent.model.OllamaModelPort;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.tool.CalculatorTool;
import ru.pyshkov.huginn.agent.tool.CityTimeTool;
import ru.pyshkov.huginn.agent.tool.CurrentTimeTool;
import ru.pyshkov.huginn.agent.tool.ToolRegistry;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.ModelPort;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SpringBootApplication(scanBasePackages = "ru.pyshkov.huginn")
public class HuginnApplication {

    public static void main(String[] args) {
        SpringApplication.run(HuginnApplication.class, args);
    }

    @Bean
    ConversationStore conversationStore(
            @Value("${huginn.store:sqlite}") String storeType,
            @Value("${huginn.db-path:./data/huginn.db}") String dbPath) {
        if ("memory".equalsIgnoreCase(storeType)) {
            return new InMemoryConversationStore();
        }
        return new SqliteConversationStore(dbPath);
    }

    @Bean
    ToolRegistry toolRegistry() {
        return new ToolRegistry(List.of(
                new CurrentTimeTool(),
                new CalculatorTool(),
                new CityTimeTool()
        ));
    }

    @Bean
    ModelPort modelPort(
            @Value("${huginn.ollama-url:http://127.0.0.1:11434}") String url,
            @Value("${huginn.model:qwen3.5:9b-mlx}") String model,
            @Value("${huginn.think:true}") boolean think) {
        return new OllamaModelPort(url, model, Duration.ofSeconds(300), think);
    }

    @Bean
    AgentRuntime agentRuntime(ModelPort model, ToolRegistry tools) {
        return new DefaultAgentRuntime(model, tools);
    }

    @Bean
    AgentService agentService(ConversationStore store, AgentRuntime runtime) {
        return new AgentService(store, runtime);
    }

    @Bean(destroyMethod = "shutdown")
    ExecutorService agentExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
