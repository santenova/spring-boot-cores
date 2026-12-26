#!/usr/bin/env bash
# The thinking CLI through the compose stack: the program in docker/think, the stack's own Ollama and
# Elasticsearch. Nothing has to be installed on the host - no Node, no tsx, no checkout.
#
#   scripts/think.sh --help
#   scripts/think.sh --think --stream
#   scripts/think.sh --prompt "what is 2 * 3" --think
#   scripts/think.sh --file /app/prompts.json --save ocean
#   scripts/think.sh --interactive                 # a session at the terminal
#
# Every argument is passed through unchanged, so the CLI's own --help is the reference. The wrapper
# starts the container once and waits until its dependencies are installed, then execs into it.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$HERE"

# The compose files are in docker/, so every call names the file - and a .env at the project root is
# passed explicitly, because compose would look for it in that folder instead.
ENV_FILE=""
[ -f "$HERE/.env" ] && ENV_FILE="--env-file .env"
COMPOSE=(docker compose -f docker/docker-compose.yml $ENV_FILE)

if ! "${COMPOSE[@]}" --profile cli ps --status running --services think | grep -qx think; then
  "${COMPOSE[@]}" --profile cli up -d think >&2
fi

# The first start installs the dependencies, which takes a moment; the healthcheck turns healthy
# once src/thinking.ts and node_modules are both in place.
for _ in $(seq 1 180); do
  health="$("${COMPOSE[@]}" ps --format '{{.Health}}' think 2>/dev/null || true)"
  case "$health" in
    healthy|"") break ;;
  esac
  sleep 1
done

exec "${COMPOSE[@]}" exec think think "$@"
