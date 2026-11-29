#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
MVN="${MVN:-}"
if [ -z "$MVN" ]; then
  if command -v mvn >/dev/null 2>&1; then MVN="mvn"; elif [ -x /opt/homebrew/bin/mvn ]; then MVN="/opt/homebrew/bin/mvn"; else echo "Maven не найден" >&2; exit 1; fi
fi
"$MVN" -q -Dmaven.repo.local="$ROOT/.m2repo" -pl huginn-agent,huginn-mcp -am test-compile
JACKSON_CP="$(find "$ROOT/.m2repo/com/fasterxml/jackson" -name '*.jar' | paste -sd: -)"
SQLITE_CP="$(find "$ROOT/.m2repo/org/xerial" -name '*.jar' | paste -sd: -)"
CP="huginn-core/target/classes:huginn-agent/target/classes:huginn-agent/target/test-classes:huginn-mcp/target/classes:huginn-mcp/target/test-classes:$JACKSON_CP:$SQLITE_CP"
java -cp "$CP" ru.pyshkov.huginn.agent.AgentRuntimeSelfTest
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
java -cp "$CP" ru.pyshkov.huginn.mcp.McpServersLoaderSelfTest
echo "HUGINN_TESTS_OK"
