#!/usr/bin/env bash
# The stack, started with whichever overlays this session needs: one command instead of a long
# docker compose -f ... line, and the same file order every time.
#
# The compose files are in docker/, next to the Dockerfile they build and the nginx and npm folders
# they use. Compose resolves every path in them against that folder, so the one thing to remember
# from here is the -f: this script passes it for every command, and so does anything else that wants
# a plain compose call.
#
#   ./start.sh                  the development stack: gateway off, Ollama on 127.0.0.1:11434
#   ./start.sh --auth           the session gateway on, so every call needs a Keycloak login
#   ./start.sh --gpu            the NVIDIA card handed to the Ollama container (Linux, WSL2)
#   ./start.sh --lan            Ollama on 0.0.0.0:11434, for another device on the network
#   ./start.sh --prod           the production shape: nothing published for Ollama, gateway on
#   ./start.sh --auth --gpu     any of them together, applied in the order gpu, auth, lan, prod
#
#   ./start.sh --build          rebuild the images first
#   ./start.sh --stop           docker compose down, the volumes (indices, models, realm) kept
#   ./start.sh --logs app       follow one service, or all of them
#   ./start.sh --ps             what is running
#
# A .env file next to this script is the one that is read - compose would look for it in docker/,
# so it is passed explicitly - and SESSION_MODE, OLLAMA_CHAT_MODEL, KEYCLOAK_* and the rest are set
# there rather than on this line. --lan and --prod both change the Ollama port mapping and
# contradict each other: whichever is named last wins, and that is prod.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE"

# The compose files, all in docker/ so their paths stay relative to that one folder. Every command
# below starts with these flags.
ENV_FILE=""
[ -f "$HERE/.env" ] && ENV_FILE="--env-file .env"

usage() {
  cat <<'EOF'
start.sh - the stack with whichever overlays this session needs

  ./start.sh                  the development stack: gateway off, Ollama on 127.0.0.1:11434
  ./start.sh --auth           the session gateway on: a Keycloak login on every call
  ./start.sh --gpu            the NVIDIA card handed to the Ollama container (Linux, WSL2)
  ./start.sh --lan            Ollama on 0.0.0.0:11434, for another device on the network
  ./start.sh --prod           the production shape: nothing published for Ollama, gateway on

  ./start.sh --build          rebuild the images first
  ./start.sh --stop           docker compose down, the volumes (indices, models, realm) kept
  ./start.sh --logs app       follow one service, or all of them
  ./start.sh --ps             what is running
EOF
}

FILES=(-f docker/docker-compose.yml)
ACTION="up"
BUILD=""
SERVICE=""

for arg in "$@"; do
  case "$arg" in
    --auth) FILES+=(-f docker/docker-compose.auth.yml) ;;
    --gpu) FILES+=(-f docker/docker-compose.gpu.yml) ;;
    --lan) FILES+=(-f docker/docker-compose.lan.yml) ;;
    --prod) FILES+=(-f docker/docker-compose.prod.yml) ;;
    --build) BUILD="--build" ;;
    --stop) ACTION="down" ;;
    --logs) ACTION="logs" ;;
    --ps) ACTION="ps" ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "start.sh: unknown option $arg (try --help)" >&2; exit 1 ;;
    *) SERVICE="$arg" ;;
  esac
done

case "$ACTION" in
  up) exec docker compose $ENV_FILE "${FILES[@]}" up -d $BUILD $SERVICE ;;
  down) exec docker compose $ENV_FILE "${FILES[@]}" down ;;
  logs) exec docker compose $ENV_FILE "${FILES[@]}" logs -f $SERVICE ;;
  ps) exec docker compose $ENV_FILE "${FILES[@]}" ps ;;
esac
