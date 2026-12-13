#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
MVN="${MVN:-}"
if [ -z "$MVN" ]; then
  if command -v mvn >/dev/null 2>&1; then MVN="mvn"; elif [ -x /opt/homebrew/bin/mvn ]; then MVN="/opt/homebrew/bin/mvn"; else echo "Maven не найден" >&2; exit 1; fi
fi
"$MVN" -q -Dmaven.repo.local="$ROOT/.m2repo" -pl huginn-agent,huginn-mcp,mcp/weather,mcp/monitor,mcp/travel,mcp/pipeline,huginn-web -am test-compile
JACKSON_CP="$(find "$ROOT/.m2repo/com/fasterxml/jackson" -name '*.jar' | paste -sd: -)"
SQLITE_CP="$(find "$ROOT/.m2repo/org/xerial" -name '*.jar' | paste -sd: -)"
# Веб-самотесты Дня 27 используют SseEmitter и ResponseEntity из Spring.
SPRING_CP="$(find "$ROOT/.m2repo/org/springframework" -name '*.jar' | paste -sd: -)"
MCP_CP="$ROOT/.m2repo/io/modelcontextprotocol/sdk/mcp-core/2.0.0/mcp-core-2.0.0.jar"
MCP_CP="$MCP_CP:$ROOT/.m2repo/io/projectreactor/reactor-core/3.7.5/reactor-core-3.7.5.jar"
MCP_CP="$MCP_CP:$ROOT/.m2repo/org/reactivestreams/reactive-streams/1.0.4/reactive-streams-1.0.4.jar"
MCP_CP="$MCP_CP:$ROOT/.m2repo/org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar"
CP="huginn-core/target/classes:huginn-agent/target/classes:huginn-agent/target/test-classes:huginn-mcp/target/classes:huginn-mcp/target/test-classes:mcp/weather/target/classes:mcp/weather/target/test-classes:mcp/monitor/target/classes:mcp/monitor/target/test-classes:mcp/travel/target/classes:mcp/travel/target/test-classes:mcp/pipeline/target/classes:mcp/pipeline/target/test-classes:huginn-web/target/classes:huginn-web/target/test-classes:$JACKSON_CP:$SQLITE_CP:$MCP_CP:$SPRING_CP"
java -cp "$CP" ru.pyshkov.huginn.agent.AgentRuntimeSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.DefaultAgentRuntimeRagSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.SqliteStoreSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.TokenStatsSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.ContextOverflowSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.SummaryServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.FactsServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.MemoryServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.MemoryPolicySelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.MemoryConflictSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.MemoryMigrationSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.FactsMemorySelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.TaskMemoryCleanupSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.ProfileServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.TaskServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.TaskChatToolsSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.TaskPersistenceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.InvariantServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.runtime.InvariantGuardSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.InvariantRuntimeSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.InvariantLifecycleSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.catalog.ToolCatalogSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.catalog.ToolInvokerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.tool.CalculatorToolSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.ShortAnswerMarkupSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.McpCatalogAnswerSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.McpServersLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.McpServerRegistrySelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.weather.WeatherToolSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.weather.OpenMeteoClientSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.weather.WeatherMcpSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.pipeline.PipelineGuardSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.jobs.SqliteScheduleStoreSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.jobs.ScheduleServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.monitor.KrakenClientSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.monitor.MonitorToolsSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.monitor.MonitorMcpSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.travel.TravelServerSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.travel.TravelMcpSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.pipeline.PipelineServerSelfTest
java -cp "$CP" ru.pyshkov.huginn.mcp.pipeline.PipelineMcpSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.index.ChunkingSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.index.IndexRunnerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.index.IndexMetricsSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.index.EmbeddingPortSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.index.SqliteIndexStoreSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.model.OllamaModelPortMetricsSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.model.ModelErrorMappingSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.model.ModelSwitchServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.model.ModelSwitchGuardSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.model.UsageMetricsJsonSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.QdrantVectorIndexSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.QdrantIndexLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagPromptBuilderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagEvalLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagEvalValidatorSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagEvaluatorSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.LexicalTokenizerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.Bm25IndexSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.LexicalIndexProviderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.QueryRewriterSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagSearchPipelineSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagExactLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagSearchComparisonSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.DialogueQuestionRestorerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.TaskMemoryQuestionSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.TaskMemoryAnswerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagCitationPromptSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagCitationParserSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagCitationVerifierSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.RagAnswerProcessorSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.AgentServiceRagSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.control.RagControlConfigLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.control.RagControlQuestionLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.control.RagControlPromptBuilderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.control.RagControlSchemaSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.control.RagControlRunnerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.control.RagControlReportSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.bench.Day29ConfigLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.bench.Day29QuestionLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.bench.Day29PromptBuilderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.bench.Day29ScorerSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.bench.Day29RecommenderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.rag.bench.Day29ReportStoreSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.Day29ServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.model.ProviderJsonModeSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.runtime.PreserveFormatSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.RagControlServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.StreamCancelSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.BusyGuardSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.PhaseEventSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.InterruptedSaveSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.EmitterGoneSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridConfigLoaderSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridPrivacySelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridRouterSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridValidatorSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridCostSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridEngineSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.HybridReportStoreSelfTest
java -cp "$CP" ru.pyshkov.huginn.agent.hybrid.CloudGatewaySelfTest
java -cp "$CP" ru.pyshkov.huginn.web.HybridServiceSelfTest
java -cp "$CP" ru.pyshkov.huginn.web.CloudKeyGuardSelfTest
echo "HUGINN_TESTS_OK"
