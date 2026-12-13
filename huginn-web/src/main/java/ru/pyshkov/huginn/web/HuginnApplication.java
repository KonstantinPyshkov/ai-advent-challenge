package ru.pyshkov.huginn.web;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.OllamaEmbeddingPort;
import ru.pyshkov.huginn.agent.index.SqliteDocumentIndexStore;
import ru.pyshkov.huginn.agent.jobs.JobRegistry;
import ru.pyshkov.huginn.agent.jobs.QuoteMonitorJob;
import ru.pyshkov.huginn.agent.jobs.ScheduleConfig;
import ru.pyshkov.huginn.agent.jobs.ScheduleService;
import ru.pyshkov.huginn.agent.jobs.ScheduleStore;
import ru.pyshkov.huginn.agent.rag.DialogueQuestionRestorer;
import ru.pyshkov.huginn.agent.rag.LexicalIndexProvider;
import ru.pyshkov.huginn.agent.rag.QdrantVectorIndex;
import ru.pyshkov.huginn.agent.rag.QueryRewriter;
import ru.pyshkov.huginn.agent.rag.RagEvaluation;
import ru.pyshkov.huginn.agent.rag.RagSearchComparison;
import ru.pyshkov.huginn.agent.rag.RagSearchConfig;
import ru.pyshkov.huginn.agent.rag.RagSearchPipeline;
import ru.pyshkov.huginn.agent.rag.RagService;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.control.RagControlConfig;
import ru.pyshkov.huginn.agent.rag.control.RagControlConfigLoader;
import ru.pyshkov.huginn.agent.rag.control.RagControlException;
import ru.pyshkov.huginn.agent.rag.control.RagControlReportStore;
import ru.pyshkov.huginn.agent.rag.control.RagControlRetriever;
import ru.pyshkov.huginn.agent.rag.bench.Day29Config;
import ru.pyshkov.huginn.agent.rag.bench.Day29ConfigLoader;
import ru.pyshkov.huginn.agent.rag.bench.Day29MemoryProbe;
import ru.pyshkov.huginn.agent.rag.bench.Day29ModelSwitch;
import ru.pyshkov.huginn.agent.rag.bench.Day29ReportStore;
import ru.pyshkov.huginn.agent.store.SqliteConversationStore;
import ru.pyshkov.huginn.agent.store.SqliteInvariantStore;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.agent.store.SqliteProfileStore;
import ru.pyshkov.huginn.agent.store.SqliteScheduleStore;
import ru.pyshkov.huginn.agent.store.SqliteTaskStore;
import ru.pyshkov.huginn.agent.model.DelegatingModelPort;
import ru.pyshkov.huginn.agent.model.ModelPortFactory;
import ru.pyshkov.huginn.agent.model.ModelSwitchService;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.InvariantService;
import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryPolicyLoader;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.runtime.TaskLifecycleListener;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.agent.runtime.SummaryService;
import ru.pyshkov.huginn.agent.tool.CalculatorTool;
import ru.pyshkov.huginn.agent.tool.CityTimeTool;
import ru.pyshkov.huginn.agent.tool.CurrentTimeTool;
import ru.pyshkov.huginn.agent.tool.TaskPauseTool;
import ru.pyshkov.huginn.agent.tool.TaskPlanTool;
import ru.pyshkov.huginn.agent.tool.TaskResultTool;
import ru.pyshkov.huginn.agent.tool.TaskSurveyTool;
import ru.pyshkov.huginn.agent.tool.TaskTransitionTool;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.catalog.ToolInvoker;
import ru.pyshkov.huginn.agent.hybrid.CloudGateway;
import ru.pyshkov.huginn.agent.hybrid.HybridConfig;
import ru.pyshkov.huginn.agent.hybrid.HybridConfigLoader;
import ru.pyshkov.huginn.agent.hybrid.HybridQuestionLoader;
import ru.pyshkov.huginn.agent.hybrid.HybridReportStore;
import ru.pyshkov.huginn.agent.model.RecordingModelPort;
import ru.pyshkov.huginn.agent.pipeline.PipelineConfig;
import ru.pyshkov.huginn.agent.pipeline.PipelineDefinition;
import ru.pyshkov.huginn.mcp.McpServerConfig;
import ru.pyshkov.huginn.mcp.McpServerRegistry;
import ru.pyshkov.huginn.mcp.McpServersLoader;
import ru.pyshkov.huginn.agent.tool.ToolRegistry;
import ru.pyshkov.huginn.core.ToolPort;
import java.util.ArrayList;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.InvariantStore;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.TaskStore;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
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
    ToolRegistry toolRegistry(TaskService tasks) {
        return new ToolRegistry(List.of(
                new CurrentTimeTool(),
                new CalculatorTool(),
                new CityTimeTool(),
                new TaskSurveyTool(tasks),
                new TaskPlanTool(tasks),
                new TaskResultTool(tasks),
                new TaskPauseTool(tasks),
                new TaskTransitionTool(tasks)
        ));
    }

    /** Локальные инструменты, инструменты задачи и MCP-серверы. */
    @Bean
    ToolCatalog toolCatalog(ToolRegistry registry, McpServerRegistry mcp) {
        List<ToolBinding> bindings = new ArrayList<>();
        for (ToolPort tool : registry.ports()) {
            String name = tool.spec().name();
            bindings.add(name.startsWith("task_")
                    ? ToolBinding.task(tool)
                    : ToolBinding.local(tool));
        }
        for (McpServerRegistry.McpTool tool : mcp.tools()) {
            bindings.add(ToolBinding.mcp(tool.adapter(), tool.server()));
        }
        return new ToolCatalog(bindings, mcp::statusBlock, mcp::catalogBlock);
    }

    /** MCP-серверы поднимаются при старте и закрываются при остановке. */
    @Bean(destroyMethod = "close")
    McpServerRegistry mcpServerRegistry(
            @Value("${huginn.mcp-config:./config/mcp-servers.json}") String configPath) {
        List<McpServerConfig> configs = McpServersLoader.load(Path.of(configPath));
        McpServerRegistry registry = new McpServerRegistry(configs);
        registry.startAll();
        return registry;
    }

    @Bean
    ToolInvoker toolInvoker() {
        return new ToolInvoker();
    }

    @Bean
    ScheduleStore scheduleStore(@Value("${huginn.db-path:./data/huginn.db}") String dbPath) {
        return new SqliteScheduleStore(dbPath);
    }

    @Bean
    ScheduleConfig scheduleConfig(
            @Value("${huginn.schedule-config:./config/scheduler.json}") String configPath) {
        return ScheduleConfig.load(Path.of(configPath));
    }

    @Bean
    JobRegistry jobRegistry() {
        return new JobRegistry(List.of(new QuoteMonitorJob()));
    }

    /** Планировщик стартует вместе с приложением и останавливается при выходе. */
    @Bean(initMethod = "start", destroyMethod = "stop")
    ScheduleService scheduleService(ScheduleStore store, ScheduleConfig config,
                                    JobRegistry jobs, ToolCatalog catalog,
                                    ToolInvoker invoker) {
        return new ScheduleService(store, config, jobs, catalog, invoker,
                java.time.Clock.systemDefaultZone());
    }

    /** Фабрика портов: один экземпляр на старте, без сетевых вызовов. */
    @Bean
    ModelPortFactory modelPortFactory(
            @Value("${huginn.ollama-url:http://127.0.0.1:11434}") String ollamaUrl,
            @Value("${huginn.deepseek-url:https://api.deepseek.com}") String deepSeekUrl,
            @Value("${huginn.deepseek-key:}") String deepSeekKey,
            @Value("${huginn.requests-dir:data/requests}") String requestsDir,
            @Value("${huginn.reasoning-level:2}") int reasoningLevel,
            @Value("${huginn.deepseek-reasoning-effort:}") String deepSeekReasoning,
            @Value("${huginn.think:true}") boolean think,
            @Value("${huginn.context-limit:8192}") int contextLimit,
            @Value("${huginn.num-ctx:8192}") int numCtx) {
        // true — считать effort по уровню, если явная строка не задана:
        // прежнее поведение deepseek-порта сохранено.
        return new ModelPortFactory(ollamaUrl, deepSeekUrl, deepSeekKey,
                Duration.ofSeconds(300), think, contextLimit, numCtx, reasoningLevel,
                true, deepSeekReasoning, Path.of(requestsDir), 20);
    }

    /**
     * Делегат модели: стартовый порт создаётся фабрикой, сетевых запросов
     * нет; сервис переключения подменяет его при смене модели.
     */
    @Bean
    DelegatingModelPort delegatingModelPort(
            ModelPortFactory factory,
            @Value("${huginn.provider:ollama}") String provider,
            @Value("${huginn.model:qwen3.5:9b-mlx}") String model,
            @Value("${huginn.num-ctx:8192}") int numCtx,
            @Value("${huginn.model-keep-alive:30m}") String keepAlive) {
        return new DelegatingModelPort(
                factory.createDelegate(provider, model, numCtx, keepAlive));
    }

    /** Переключение локальных моделей; знает стартовую модель без сети. */
    @Bean
    ModelSwitchService modelSwitchService(
            @Value("${huginn.ollama-url:http://127.0.0.1:11434}") String ollamaUrl,
            ModelPortFactory factory, DelegatingModelPort delegatingModelPort,
            @Value("${huginn.model:qwen3.5:9b-mlx}") String model,
            @Value("${huginn.model-keep-alive:30m}") String keepAlive) {
        ModelSwitchService service = new ModelSwitchService(ollamaUrl, factory,
                delegatingModelPort, keepAlive);
        service.markInitial(model);
        return service;
    }

    /** Запись запросов поверх делегата: ToolsController ждёт именно этот тип. */
    @Bean
    @Primary
    RecordingModelPort modelPort(
            DelegatingModelPort delegatingModelPort,
            @Value("${huginn.requests-dir:data/requests}") String requestsDir) {
        return new RecordingModelPort(delegatingModelPort, Path.of(requestsDir), 20);
    }

    @Bean
    AgentSettings agentSettings(
            @Value("${huginn.max-steps:8}") int maxSteps,
            @Value("${huginn.max-tool-calls:8}") int maxToolCalls,
            @Value("${huginn.tool-timeout-seconds:10}") long toolTimeout,
            @Value("${huginn.request-timeout-seconds:120}") long requestTimeout,
            @Value("${huginn.temperature:0.2}") double temperature,
            @Value("${huginn.max-output-tokens:4096}") int maxOutputTokens,
            @Value("${huginn.window-size:8}") int windowSize) {
        return new AgentSettings(maxSteps, maxToolCalls,
                Duration.ofSeconds(toolTimeout), Duration.ofSeconds(requestTimeout),
                temperature, maxOutputTokens, windowSize);
    }

    @Bean
    ru.pyshkov.huginn.core.MemoryStore memoryStore(
            @Value("${huginn.db-path:./data/huginn.db}") String dbPath) {
        return new SqliteMemoryStore(dbPath);
    }

    @Bean
    MemoryPolicy memoryPolicy(
            @Value("${huginn.memory-policy-path:./config/memory-policy.json}") String path) {
        return MemoryPolicyLoader.load(Path.of(path));
    }

    @Bean
    MemoryService memoryService(ru.pyshkov.huginn.core.MemoryStore store,
                                MemoryPolicy policy) {
        return new MemoryService(store, policy, java.time.Clock.systemDefaultZone());
    }

    @Bean
    ru.pyshkov.huginn.core.ProfileStore profileStore(
            @Value("${huginn.db-path:./data/huginn.db}") String dbPath) {
        return new SqliteProfileStore(dbPath);
    }

    @Bean
    ProfileService profileService(ru.pyshkov.huginn.core.ProfileStore store) {
        return new ProfileService(store);
    }

    @Bean
    TaskStore taskStore(@Value("${huginn.db-path:./data/huginn.db}") String dbPath) {
        return new SqliteTaskStore(dbPath);
    }

    @Bean
    TaskService taskService(TaskStore store, MemoryService memory) {
        return new TaskService(store, new TaskLifecycleListener() {
            @Override
            public void started(String sessionId) {
                memory.taskStarted(sessionId);
            }

            @Override
            public void completed(String sessionId) {
                memory.taskCompleted(sessionId);
            }
        });
    }

    @Bean
    InvariantStore invariantStore(@Value("${huginn.db-path:./data/huginn.db}") String dbPath) {
        return new SqliteInvariantStore(dbPath);
    }

    @Bean
    InvariantService invariantService(
            InvariantStore store,
            @Value("${huginn.invariants-path:./config/invariants.json}") String invariantsPath,
            @Value("${huginn.session-invariants-dir:./config/sessions}") String sessionsDir) {
        return new InvariantService(invariantsPath, sessionsDir, store,
                java.time.Clock.systemDefaultZone());
    }

    @Bean
    PipelineConfig pipelineConfig(
            @Value("${huginn.pipeline-config:./config/pipelines.json}") String path) {
        return PipelineConfig.load(Path.of(path));
    }

    @Bean
    PipelineDefinition pipelineDefinition(PipelineConfig config) {
        return config.defaultProcess();
    }

    @Bean
    AgentRuntime agentRuntime(ModelPort model, ToolCatalog tools, AgentSettings settings,
                              MemoryService memory, ProfileService profile,
                              TaskService tasks, InvariantService invariants,
                              PipelineDefinition pipeline,
                              @Value("${huginn.max-answer-chars:500}") int maxAnswerChars,
                              @Value("${huginn.answer-style:short}") String answerStyle) {
        return new DefaultAgentRuntime(model, tools, java.time.Clock.systemDefaultZone(),
                DefaultAgentRuntime.systemPrompt(answerStyle), settings, memory, profile, tasks,
                invariants, maxAnswerChars, pipeline);
    }

    @Bean
    FactsService factsService(ModelPort model, MemoryPolicy policy) {
        return new FactsService(model, policy);
    }

    @Bean
    SummaryService summaryService(
            ModelPort model,
            @Value("${huginn.summary-keep-recent:6}") int keepRecent,
            @Value("${huginn.summary-every:10}") int summarizeEvery,
            @Value("${huginn.summary-after-user-messages:15}") int afterUserMessages) {
        return new SummaryService(model, keepRecent, summarizeEvery, afterUserMessages);
    }

    @Bean
    AgentService agentService(ConversationStore store, AgentRuntime runtime, ModelPort model,
                              SummaryService summaries, FactsService facts,
                              MemoryService memory, ProfileService profile) {
        return new AgentService(store, runtime, model, summaries, facts, memory, profile);
    }

    /** Конфиг RAG; битый или отсутствующий файл даёт выключенный RAG с причиной. */
    @Bean
    RagConfig ragConfig(@Value("${huginn.rag-config:config/rag.json}") String path) {
        try {
            return new RagConfigLoader().load(Path.of(path));
        } catch (RuntimeException e) {
            return RagConfig.disabled("Некорректный путь к конфигурации RAG: " + path);
        }
    }

    /** Клиент эмбеддингов RAG: модель и адрес из конфига, батч 1. */
    @Bean
    OllamaEmbeddingPort ragEmbeddingPort(RagConfig config) {
        return new OllamaEmbeddingPort(config.ollamaUrl(), config.embeddingModel(), 1,
                Duration.ofSeconds(120));
    }

    /** Клиент Qdrant для RAG; сетевых вызовов при создании нет. */
    @Bean
    QdrantVectorIndex ragVectorIndex(RagConfig config) {
        return new QdrantVectorIndex(config.qdrantUrl(), Duration.ofSeconds(10));
    }

    /** SQLite-индекс создаётся только при существующем файле. */
    @Bean
    @Conditional(RagIndexPresentCondition.class)
    SqliteDocumentIndexStore ragIndexStore(RagConfig config) {
        return new SqliteDocumentIndexStore(config.indexDb());
    }

    @Bean
    RagService ragService(RagConfig config, OllamaEmbeddingPort embeddings,
                          QdrantVectorIndex index) {
        return new RagService(embeddings, index, config.collection(), config.topK());
    }

    /** Прогон проверки нужен только при наличии индекса. */
    @Bean
    @Conditional(RagIndexPresentCondition.class)
    RagEvaluation ragEvaluation(RagConfig config, ModelPort model, RagService service,
                                SqliteDocumentIndexStore store) {
        return new RagEvaluation(model, service, store, config.strategy(), config.collection(),
                config.fixedCollection(), config.topK(), Path.of(config.evalResults()));
    }

    /** Параметры двухэтапного поиска из тех же полей конфига, что читает статус. */
    @Bean
    RagSearchConfig ragSearchConfig(RagConfig config) {
        return new RagSearchConfig(config.retrieveTopK(), config.topK(),
                config.scoreThreshold(), config.rrfK(), config.vectorWeight(),
                config.lexicalWeight(), config.rewriteTimeoutSeconds(),
                config.rewriteMaxTokens());
    }

    /** Лексический поиск читает чанки из локального индекса, поэтому нужен индекс. */
    @Bean
    @Conditional(RagIndexPresentCondition.class)
    LexicalIndexProvider lexicalIndexProvider(DocumentIndexStore store) {
        return new LexicalIndexProvider(store);
    }

    /** Переформулировка запроса моделью: таймаут и лимит токенов из конфига. */
    @Bean
    QueryRewriter ragQueryRewriter(ModelPort model, RagConfig config) {
        return new QueryRewriter(model, Duration.ofSeconds(config.rewriteTimeoutSeconds()),
                config.rewriteMaxTokens());
    }

    /**
     * Восстановление полного вопроса из истории для режима диалога: тот же
     * таймаут и лимит токенов, что у переформулировки. История — до 10 реплик,
     * лимит ответа 300 символов задан в самом компоненте.
     */
    @Bean
    DialogueQuestionRestorer dialogueQuestionRestorer(ModelPort model, RagConfig config) {
        return new DialogueQuestionRestorer(model,
                Duration.ofSeconds(config.rewriteTimeoutSeconds()),
                config.rewriteMaxTokens());
    }

    @Bean
    @Conditional(RagIndexPresentCondition.class)
    RagSearchPipeline ragSearchPipeline(RagService ragService, LexicalIndexProvider lexical,
                                        QueryRewriter ragQueryRewriter,
                                        RagSearchConfig ragSearchConfig) {
        return new RagSearchPipeline(ragService, lexical, ragQueryRewriter, ragSearchConfig);
    }

    /** Сравнение четырёх режимов на обеих нарезках; пишет отчёт в compareResults. */
    @Bean
    @Conditional(RagIndexPresentCondition.class)
    RagSearchComparison ragSearchComparison(RagSearchPipeline pipeline,
                                            DocumentIndexStore store,
                                            RagSearchConfig ragSearchConfig,
                                            RagConfig config) {
        return new RagSearchComparison(pipeline, store, ragSearchConfig, config.collection(),
                config.fixedCollection(), Path.of(config.compareResults()));
    }

    @Bean
    RagRuntime ragRuntime(RagConfig config, RagService service, QdrantVectorIndex index,
                          ObjectProvider<SqliteDocumentIndexStore> stores,
                          ObjectProvider<RagEvaluation> evaluations,
                          ObjectProvider<RagSearchPipeline> pipelines,
                          ObjectProvider<RagSearchComparison> comparisons) {
        return new RagRuntime(config, service, evaluations.getIfAvailable(),
                pipelines.getIfAvailable(), comparisons.getIfAvailable(),
                stores.getIfAvailable(), index);
    }

    /** Конфиг контрольного прогона; битый или отсутствующий файл его выключает. */
    @Bean
    RagControlConfig ragControlConfig(
            @Value("${huginn.rag-control-config:config/rag-control.json}") String path) {
        return new RagControlConfigLoader().load(Path.of(path));
    }

    /** Адаптер RagService под узкий порт с явным limit. */
    @Bean
    RagControlRetriever ragControlRetriever(RagRuntime runtime) {
        RagService service = runtime.service();
        return new RagControlRetriever() {
            @Override
            public float[] embed(String question) {
                if (service == null) {
                    throw new RagControlException("RAG-поиск недоступен");
                }
                return service.embed(question);
            }

            @Override
            public List<ScoredChunk> search(float[] vector, String collection, int limit) {
                if (service == null) {
                    throw new RagControlException("RAG-поиск недоступен");
                }
                return service.search(vector, collection, limit);
            }
        };
    }

    /** Атомарная запись отчётов local/cloud. */
    @Bean
    RagControlReportStore ragControlReportStore() {
        return new RagControlReportStore();
    }

    /** Один активный контрольный прогон; без сетевых вызовов при создании. */
    @Bean
    RagControlService ragControlService(
            RagControlConfig config, ModelPort model, RagRuntime runtime,
            @Value("${huginn.num-ctx:8192}") int numCtx,
            RagControlRetriever retriever, RagControlReportStore reportStore) {
        return new RagControlService(config, model, runtime, numCtx, retriever, reportStore);
    }

    /** Конфиг Дня 29; битый или отсутствующий файл выключает режим. */
    @Bean
    Day29Config day29Config(
            @Value("${huginn.rag-bench-config:config/day29/rag-bench.json}") String path) {
        return new Day29ConfigLoader().load(Path.of(path));
    }

    /** Узкий порт переключения моделей поверх общего ModelSwitchService. */
    @Bean
    Day29ModelSwitch day29ModelSwitch(ModelSwitchService service) {
        return new Day29ModelSwitchAdapter(service);
    }

    /** Замер RAM активной модели по данным ModelSwitchService. */
    @Bean
    Day29MemoryProbe day29MemoryProbe(Day29ModelSwitch models) {
        return new Day29MemoryProbe(models);
    }

    /** Атомарная запись отчётов и selected.json Дня 29. */
    @Bean
    Day29ReportStore day29ReportStore() {
        return new Day29ReportStore();
    }

    /** Один активный прогон Дня 29 в основном чате. */
    @Bean
    Day29Service day29Service(Day29Config config, RagRuntime runtime,
                              RagControlRetriever retriever, ModelPort model,
                              Day29ModelSwitch models, Day29MemoryProbe memory,
                              ConversationStore conversations, AgentService agentService,
                              Day29ReportStore reports,
                              @Value("${huginn.rag-bench-scenario:full}") String scenario) {
        return new Day29Service(config, runtime, retriever, model, models, memory,
                conversations, agentService, reports, scenario);
    }

    /** Конфиг гибридного режима Дня 30; битый файл выключает режим. */
    @Bean
    HybridConfig hybridConfig(
            @Value("${huginn.hybrid-config:config/day30/hybrid.json}") String path) {
        return new HybridConfigLoader().load(Path.of(path));
    }

    /** Загрузчик запросов Дня 30: 20 запросов и офлайн-блок. */
    @Bean
    HybridQuestionLoader hybridQuestionLoader() {
        return new HybridQuestionLoader();
    }

    /** Серверный шлюз облака: ключ не покидает сервер. */
    @Bean
    CloudGateway cloudGateway(
            HybridConfig config,
            @Value("${huginn.deepseek-url:https://api.deepseek.com}") String baseUrl,
            @Value("${huginn.deepseek-key:}") String deepSeekKey) {
        return new CloudGateway(baseUrl, config.cloudModel(), deepSeekKey,
                Duration.ofSeconds(config.cloudTimeoutSeconds()),
                config.offlineProbeUrl(), config.probeTimeoutMs(),
                config.probeCacheMs());
    }

    /** Проверка, что ключ не попал в клиентские ресурсы и JSON-ответы. */
    @Bean
    CloudKeyGuard cloudKeyGuard(@Value("${huginn.deepseek-key:}") String deepSeekKey) {
        return new CloudKeyGuard(deepSeekKey);
    }

    /** Атомарная запись отчёта Дня 30. */
    @Bean
    HybridReportStore hybridReportStore() {
        return new HybridReportStore();
    }

    /** Один активный гибридный прогон в основном чате. */
    @Bean
    HybridService hybridService(HybridConfig config, ModelPort model,
                                CloudGateway cloud, ConversationStore conversations,
                                AgentService agentService, HybridReportStore reports,
                                CloudKeyGuard guard,
                                @Value("${huginn.usd-rub:82.14}") double usdRub,
                                @Value("${huginn.hybrid-scenario:run}") String scenario) {
        return new HybridService(config, model, cloud, conversations,
                agentService::saveHybridTurn, reports, guard, usdRub, scenario);
    }

    /** Основной исполнитель ходов; @Primary, чтобы такт фаз не перетягивал его. */
    @Bean(destroyMethod = "shutdown")
    @Primary
    ExecutorService agentExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /** Такт фаз хода: небольшой пул на все одновременные генерации. */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService sseScheduler() {
        return Executors.newScheduledThreadPool(2);
    }

    /** Проверка загрузки локальной модели в память по /api/ps. */
    @Bean
    ModelPhaseProbe modelPhaseProbe(
            @Value("${huginn.ollama-url:http://127.0.0.1:11434}") String ollamaUrl) {
        return new OllamaPhaseProbe(ollamaUrl);
    }
}
