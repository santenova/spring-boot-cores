#!/usr/bin/env bash
# The schema-aware Elasticsearch CLI, by one of two roads.
#
#   docker  the es-cli container of this stack - nothing to install on the host. The default
#           whenever docker and docker/docker-compose.yml are here.
#   local   this machine directly: the repository checked out once under .es-cli and run with
#           npx tsx, which is how the image runs it too. Needs node, npm and git on the host.
#
#   scripts/es-cli.sh -i _all --list-fields
#   scripts/es-cli.sh -i _all -q "ocean" -F role=assistant --dry-run
#   scripts/es-cli.sh -i knowledge_core_verify -q microplastics -F min:year=2020 --overview
#   scripts/es-cli.sh --local -i _all --list-fields     # this machine, no container
#   scripts/es-cli.sh --docker -i _all --list-fields    # the stack, even with a checkout here
#   scripts/es-cli.sh --where                           # which road, then exit
#   ES_CLI_MODE=local scripts/es-cli.sh --help
#
# Every other argument is passed through unchanged, so the CLI's own --help is the reference.
# ES_CLI_DIR names a checkout to use instead of .es-cli; ES_URL is the cluster, and defaults to
# localhost:9200 on this machine and to the stack's elasticsearch in the container.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$HERE"

COMPOSE_FILE="docker/docker-compose.yml"
MODE="${ES_CLI_MODE:-auto}"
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
  *) echo "es-cli: ES_CLI_MODE has to be auto, docker or local (got $MODE)" >&2; exit 2 ;;
esac

if [ "$WHERE_ONLY" = 1 ]; then
  printf '%s\n' "$MODE"
  exit 0
fi

if [ "$MODE" = docker ]; then
  # The compose files are in docker/, so every call names the file - and a .env at the project root
  # is passed explicitly, because compose would look for it in that folder instead.
  ENV_FILE=""
  [ -f "$HERE/.env" ] && ENV_FILE="--env-file .env"
  COMPOSE=(docker compose -f "$COMPOSE_FILE" $ENV_FILE)

  # The container is started once and kept up, so each command is an exec into it - a fraction of a
  # second - instead of a container of its own. For a shell inside it:
  # docker compose -f docker/docker-compose.yml exec -it es-cli sh
  if ! "${COMPOSE[@]}" --profile cli ps --status running --services es-cli | grep -qx es-cli; then
    "${COMPOSE[@]}" --profile cli up -d es-cli >&2
  fi

  exec "${COMPOSE[@]}" exec -T es-cli es-cli "${ARGS[@]+"${ARGS[@]}"}"
fi

# ---- local ----
# The image clones the repository at build time; here it is checked out once, beside the project, and
# run the way the image runs it: npx tsx <entry>. A checkout you already have is used as it is when
# ES_CLI_DIR names it.
command -v node >/dev/null 2>&1 || {
  echo "es-cli: the local road needs node on this machine (or run it with --docker)" >&2; exit 1; }
command -v npx >/dev/null 2>&1 || {
  echo "es-cli: the local road needs npx on this machine (or run it with --docker)" >&2; exit 1; }

DIR="${ES_CLI_DIR:-$HERE/.es-cli}"
REPO="${ES_CLI_REPO:-https://github.com/santenova/schema-aware-elasticsearch-cli.git}"
REF="${ES_CLI_REF:-main}"

if [ ! -f "$DIR/package.json" ]; then
  command -v git >/dev/null 2>&1 || {
    echo "es-cli: git is needed to check the CLI out into $DIR once" >&2; exit 1; }
  echo "es-cli: checking $REPO ($REF) out into $DIR" >&2
  rm -rf "$DIR"
  git clone --depth 1 --branch "$REF" "$REPO" "$DIR" >&2
fi

# Dependencies once per package.json, the same rule the thinking CLI uses: a second run does not pay
# for them again, an edit to the manifest does.
STAMP="$DIR/node_modules/.es-cli-installed"
WANT="$(md5sum "$DIR/package.json" | cut -d' ' -f1)"
HAVE="$(cat "$STAMP" 2>/dev/null || true)"
if [ "$WANT" != "$HAVE" ]; then
  echo "es-cli: installing dependencies in $DIR" >&2
  ( cd "$DIR" && npm install --no-audit --no-fund >&2 )
  printf '%s\n' "$WANT" > "$STAMP"
fi

# The same entry discovery the image's wrapper does: source first, then a build, at the root or
# under app/ - a fork may nest the project either way.
PKG="$DIR"
ENTRY=""
for candidate in src/index.ts app/src/index.ts search.ts app/search.ts build/index.js app/build/index.js dist/index.js app/dist/index.js; do
  if [ -f "$DIR/$candidate" ]; then ENTRY="$candidate"; break; fi
done
if [ -z "$ENTRY" ]; then
  echo "es-cli: no entry point in $DIR - expected src/index.ts, build/index.js or dist/index.js, at" >&2
  echo "the root or under app/. Set ES_CLI_DIR to another checkout, or run it with --docker." >&2
  exit 1
fi

# The package the entry belongs to, so tsx resolves the checkout's own dependencies and tsconfig.
case "$ENTRY" in
  app/*) if [ -f "$DIR/app/package.json" ]; then PKG="$DIR/app"; ENTRY="${ENTRY#app/}"; fi ;;
esac

ES_URL="${ES_URL:-http://localhost:9200}"
export ES_URL

cd "$PKG"
exec npx tsx "$ENTRY" "${ARGS[@]+"${ARGS[@]}"}"
