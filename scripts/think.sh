#!/usr/bin/env bash
# The thinking CLI - this project's src/thinking.ts - by one of two roads.
#
#   docker  the think container of this stack: docker/think mounted at /app, its dependencies in a
#           named volume, the stack's Elasticsearch and this machine's Ollama. The default
#           whenever docker and docker/docker-compose.yml are here.
#   local   this machine directly: npx tsx docker/think/src/thinking.ts, with the dependencies
#           installed there once. Needs node and npm on the host.
#
#   scripts/think.sh --help
#   scripts/think.sh --think --stream
#   scripts/think.sh --prompt "what is 2 * 3" --think
#   scripts/think.sh --local --prompt "what is 2 * 3" --think     # this machine, no container
#   scripts/think.sh --docker --help                              # the stack, even here
#   scripts/think.sh --where                                      # which road, then exit
#   scripts/think.sh --file /app/prompts.json --save ocean
#   scripts/think.sh --interactive                                # a session at the terminal
#
# Every other argument is passed through unchanged, so the CLI's own --help is the reference. The two
# addresses are filled in only when a run leaves them out, and each road defaults them where it runs:
# the stack's cluster and this machine's Ollama in the container, localhost for both on the host.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$HERE"

COMPOSE_FILE="docker/docker-compose.yml"
PROJECT_DIR="$HERE/docker/think"
MODE="${THINK_MODE:-auto}"
WHERE_ONLY=0
ARGS=()
for arg in "$@"; do
  case "$arg" in
    --local) MODE=local ;;
    --docker) MODE=docker ;;
    --where) WHERE_ONLY=1 ;;
    *) ARGS+=("$arg") ;;
  esac
done

# The docker road needs docker, compose and the stack file; anything else is the local road.
has_docker() { command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1 && [ -f "$COMPOSE_FILE" ]; }

if [ "$MODE" = auto ]; then
  if has_docker; then MODE=docker; else MODE=local; fi
fi
case "$MODE" in
  docker|local) ;;
  *) echo "think: THINK_MODE has to be auto, docker or local (got $MODE)" >&2; exit 2 ;;
esac

if [ "$WHERE_ONLY" = 1 ]; then
  printf '%s\n' "$MODE"
  exit 0
fi

# What the run names itself decides what is filled in for it.
has_file=0
has_es=0
has_ollama=0
wants_prompts=1
for arg in ${ARGS[@]+"${ARGS[@]}"}; do
  case "$arg" in
    -F|--file|--file=*) has_file=1 ;;
    --es-url|--es-url=*) has_es=1 ;;
    -o|--ollama-url|--ollama-url=*) has_ollama=1 ;;
    -l|--load|--load=*|--interactive|-h|--help) wants_prompts=0 ;;
  esac
done

if [ "$MODE" = docker ]; then
  ES_DEFAULT="${ES_URL:-http://elasticsearch:9200}"
  OLLAMA_DEFAULT="${OLLAMA_URL:-http://host.docker.internal:11434}"
  FILE_ARG="${THINK_FILE:-/app/prompts.json}"
else
  ES_DEFAULT="${ES_URL:-http://localhost:9200}"
  OLLAMA_DEFAULT="${OLLAMA_URL:-http://127.0.0.1:11434}"
  FILE_ARG="${THINK_FILE:-$PROJECT_DIR/prompts.json}"
fi

if [ "$has_es" -eq 0 ]; then ARGS+=(--es-url "$ES_DEFAULT"); fi
if [ "$has_ollama" -eq 0 ]; then ARGS+=(--ollama-url "$OLLAMA_DEFAULT"); fi

# A batch run with no file would fall back to the built-in defaults, which are empty; the project's
# prompt file is the useful default. Whether it is there is asked of the host copy, since in the
# container the same file is mounted at /app. A resumed or interactive session takes its prompts
# from the session instead, so the file is not forced on it.
if [ "$has_file" -eq 0 ] && [ "$wants_prompts" -eq 1 ] && [ -f "$PROJECT_DIR/prompts.json" ]; then
  ARGS+=(--file "$FILE_ARG")
fi

if [ "$MODE" = docker ]; then
  # The compose files are in docker/, so every call names the file - and a .env at the project root
  # is passed explicitly, because compose would look for it in that folder instead.
  ENV_FILE=""
  [ -f "$HERE/.env" ] && ENV_FILE="--env-file .env"
  COMPOSE=(docker compose -f "$COMPOSE_FILE" $ENV_FILE)

  if ! "${COMPOSE[@]}" --profile cli ps --status running --services think | grep -qx think; then
    "${COMPOSE[@]}" --profile cli up -d think >&2
  fi

  # The first start installs the dependencies, which takes a moment; the healthcheck turns healthy
  # once src/thinking.ts and node_modules are both in place.
  for _ in $(seq 1 180); do
    health="$("${COMPOSE[@]}" ps --format '{{.Health}}' think 2>/dev/null || true)"
    case "$health" in
      healthy|unhealthy|"") break ;;
    esac
    sleep 1
  done

  exec "${COMPOSE[@]}" exec think think "${ARGS[@]+"${ARGS[@]}"}"
fi

# ---- local ----
# The program lives in docker/think, mounted into the container; on this machine it runs where it is.
command -v node >/dev/null 2>&1 || {
  echo "think: the local road needs node on this machine (or run it with --docker)" >&2; exit 1; }
command -v npx >/dev/null 2>&1 || {
  echo "think: the local road needs npx on this machine (or run it with --docker)" >&2; exit 1; }
if [ ! -f "$PROJECT_DIR/src/thinking.ts" ]; then
  echo "think: no src/thinking.ts in $PROJECT_DIR - the program belongs there" >&2
  exit 1
fi

STAMP="$PROJECT_DIR/node_modules/.think-installed"
WANT="$(md5sum "$PROJECT_DIR/package.json" | cut -d' ' -f1)"
HAVE="$(cat "$STAMP" 2>/dev/null || true)"
if [ "$WANT" != "$HAVE" ]; then
  echo "think: installing dependencies in $PROJECT_DIR" >&2
  ( cd "$PROJECT_DIR" && npm install --no-audit --no-fund >&2 )
  printf '%s\n' "$WANT" > "$STAMP"
fi

cd "$PROJECT_DIR"
exec npx tsx src/thinking.ts "${ARGS[@]+"${ARGS[@]}"}"
