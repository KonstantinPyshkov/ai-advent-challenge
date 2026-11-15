#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

OLLAMA_URL="${OLLAMA_URL:-http://127.0.0.1:11434}"
JAR="$ROOT/huginn-web/target/huginn-web-1.0.0.jar"
PID_FILE="$ROOT/.huginn.pid"
OLLAMA_PID=""
APP_PID=""

MVN="${MVN:-}"
if [ -z "$MVN" ]; then
  if command -v mvn >/dev/null 2>&1; then
    MVN="mvn"
  elif [ -x /opt/homebrew/bin/mvn ]; then
    MVN="/opt/homebrew/bin/mvn"
  else
    echo "Maven не найден." >&2
    exit 1
  fi
fi

cleanup() {
  if [ -n "${APP_PID:-}" ]; then
    kill "$APP_PID" 2>/dev/null || true
  fi
  if [ -n "${OLLAMA_PID:-}" ]; then
    kill "$OLLAMA_PID" 2>/dev/null || true
  fi
  rm -f "$PID_FILE" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

if ! curl -fsS --max-time 2 "$OLLAMA_URL/api/tags" >/dev/null 2>&1; then
  if command -v ollama >/dev/null 2>&1; then
    echo "Ollama не запущена. Запускаю..."
    ollama serve >/tmp/huginn-ollama.log 2>&1 &
    OLLAMA_PID=$!
    for _ in $(seq 1 40); do
      if curl -fsS --max-time 1 "$OLLAMA_URL/api/tags" >/dev/null 2>&1; then
        break
      fi
      sleep 0.5
    done
  fi
fi

if ! curl -fsS --max-time 2 "$OLLAMA_URL/api/tags" >/dev/null 2>&1; then
  echo "Ollama недоступна: $OLLAMA_URL" >&2
  exit 1
fi

MODELS=()
while IFS= read -r line; do
  [ -n "$line" ] && MODELS+=("$line")
done < <(curl -fsS "$OLLAMA_URL/api/tags" | python3 -c '
import json,sys
models=[m for m in json.load(sys.stdin).get("models", []) if m.get("name","").startswith("qwen")]
models.sort(key=lambda m: (m.get("size", 0), m.get("name", "")))
for m in models:
    print(m.get("name",""))
')
if [ "${#MODELS[@]}" -eq 0 ]; then
  echo "Нет скачанных qwen-моделей. Загрузите модель в Ollama вручную." >&2
  exit 1
fi

MODEL="${1:-}"
if [ -z "$MODEL" ]; then
  echo "Доступные локальные модели:"
  for i in "${!MODELS[@]}"; do
    printf "  %d) %s\n" "$((i+1))" "${MODELS[$i]}"
  done
  printf "Выберите модель: "
  read -r choice
  if ! [[ "$choice" =~ ^[0-9]+$ ]] || [ "$choice" -lt 1 ] || [ "$choice" -gt "${#MODELS[@]}" ]; then
    echo "Выберите модель из списка." >&2
    exit 2
  fi
  MODEL="${MODELS[$((choice-1))]}"
fi

if [[ ! " ${MODELS[*]} " == *" $MODEL "* ]]; then
  echo "Модель не найдена в Ollama: $MODEL" >&2
  exit 2
fi

echo "Модель: $MODEL"

if curl -fsS --max-time 1 http://127.0.0.1:8080/api/health >/dev/null 2>&1; then
  echo "Порт 8080 уже занят старым экземпляром Huginn." >&2
  echo "Остановите его через Ctrl+C в его терминале и запустите скрипт снова." >&2
  exit 1
fi

echo "Собираю Huginn..."
"$MVN" -q -Dmaven.repo.local="$ROOT/.m2repo" -pl huginn-web -am package -DskipTests

echo "Запускаю Huginn..."
java -jar "$JAR" --huginn.model="$MODEL" --huginn.ollama-url="$OLLAMA_URL" \
  >/tmp/huginn-app.log 2>&1 &
APP_PID=$!
echo "$APP_PID" > "$PID_FILE"

for _ in $(seq 1 80); do
  if curl -fsS --max-time 1 http://127.0.0.1:8080/api/health >/dev/null 2>&1; then
    break
  fi
  if ! kill -0 "$APP_PID" 2>/dev/null; then
    echo "Huginn не запустился:" >&2
    tail -50 /tmp/huginn-app.log >&2 || true
    exit 1
  fi
  sleep 0.5
done

if ! curl -fsS --max-time 2 http://127.0.0.1:8080/api/health >/dev/null 2>&1; then
  echo "Huginn не ответил на health check." >&2
  tail -50 /tmp/huginn-app.log >&2 || true
  kill "$APP_PID" 2>/dev/null || true
  exit 1
fi

echo "Huginn: http://localhost:8080"
if command -v open >/dev/null 2>&1; then
  open http://localhost:8080
fi

wait "$APP_PID"
