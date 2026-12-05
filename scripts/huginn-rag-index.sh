#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
MVN="${MVN:-}"
if [ -z "$MVN" ]; then
  if command -v mvn >/dev/null 2>&1; then MVN="mvn"; elif [ -x /opt/homebrew/bin/mvn ]; then MVN="/opt/homebrew/bin/mvn"; else echo "Maven не найден" >&2; exit 1; fi
fi
"$MVN" -q -Dmaven.repo.local="$ROOT/.m2repo" -pl huginn-agent -am compile
JACKSON_CP="$(find "$ROOT/.m2repo/com/fasterxml/jackson" -name '*.jar' | paste -sd: -)"
SQLITE_CP="$(find "$ROOT/.m2repo/org/xerial" -name '*.jar' | paste -sd: -)"
CP="huginn-core/target/classes:huginn-agent/target/classes:$JACKSON_CP:$SQLITE_CP"
if [ ! -f "huginn-agent/target/classes/ru/pyshkov/huginn/agent/index/DocumentIndexCli.class" ]; then
  echo "Классы индексации недоступны: huginn-agent/target/classes не собран" >&2
  exit 1
fi

DEFAULT_DB="data/day22-index.db"
DEFAULT_QDRANT_URL="http://127.0.0.1:6333"
ARGS=()
DB_SET=0
QDRANT_SET=0
for arg in "$@"; do
  case "$arg" in
    --db|--db=*) DB_SET=1 ;;
    --qdrant-url|--qdrant-url=*) QDRANT_SET=1 ;;
  esac
  ARGS+=("$arg")
done
if [ "$DB_SET" -eq 0 ]; then
  ARGS+=(--db "$DEFAULT_DB")
fi
if [ "$QDRANT_SET" -eq 0 ]; then
  ARGS+=(--qdrant-url "$DEFAULT_QDRANT_URL")
fi
java -cp "$CP" ru.pyshkov.huginn.agent.index.DocumentIndexCli "${ARGS[@]}"
