#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
MVN="${MVN:-}"
if [ -z "$MVN" ]; then
  if command -v mvn >/dev/null 2>&1; then MVN="mvn"; elif [ -x /opt/homebrew/bin/mvn ]; then MVN="/opt/homebrew/bin/mvn"; else echo "Maven не найден" >&2; exit 1; fi
fi
"$MVN" -q -Dmaven.repo.local="$ROOT/.m2repo" -pl huginn-agent -am test-compile
JACKSON_CP="$(find "$ROOT/.m2repo/com/fasterxml/jackson" -name '*.jar' | paste -sd: -)"
java -cp "huginn-core/target/classes:huginn-agent/target/classes:huginn-agent/target/test-classes:$JACKSON_CP" \
  ru.pyshkov.huginn.agent.AgentRuntimeSelfTest
echo "HUGINN_TESTS_OK"
