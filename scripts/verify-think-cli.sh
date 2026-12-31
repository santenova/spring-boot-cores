#!/usr/bin/env bash
# scripts/verify-think-cli.sh - the thinking CLI, checked on both roads it can take: inside the think
# container of this stack, and on this machine directly. Same program, same arguments, two places to
# run it - so whichever one a machine uses is proven before a prompt is trusted to it.
#
#   scripts/verify-think-cli.sh                    # the road the wrapper takes: docker when it can
#   scripts/verify-think-cli.sh --docker           # only the container road
#   scripts/verify-think-cli.sh --local            # only this machine, no container
#   scripts/verify-think-cli.sh --both             # both roads, one after the other
#   scripts/verify-think-cli.sh --local http://localhost:8091   # also the HTTP wrapper
#
# THINK_VERIFY_MODEL=qwen3:0.6b    the model a prompt run asks for
# THINK_VERIFY_TIMEOUT=1800        the bound on one run, 900s by default
# THINK_SKIP_PROMPT=1              every check except the model call
# THINK_URL=http://localhost:8091  the HTTP wrapper; skipped with a note when nothing answers
# THINK_NO_WRAPPER=1               the CLI only, without the wrapper section
# VERIFY_COLOR=0                   no colour, for a log or a CI annotation
# VERIFY_FAST=2 VERIFY_SLOW=20     what counts as fast and slow, 1s and 5s by default
#
# Each road proves the program without a model first (--help), then sends one real prompt, then
# checks what that road needs: the container up with the program and its dependencies mounted, or
# node, npx, src/thinking.ts, its dependencies and an Ollama that answers.
#
# The exit code is the number of checks that did not answer as expected: 0 means every one did.
set -uo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$HERE"

COMPOSE_FILE="${THINK_COMPOSE_FILE:-docker/docker-compose.yml}"
CONTAINER="${THINK_CONTAINER:-think}"
SERVICE="${THINK_SERVICE:-think-http}"
PROJECT="${THINK_PROJECT:-}"
MODEL="${THINK_VERIFY_MODEL:-}"
ASK_TIMEOUT="${THINK_VERIFY_TIMEOUT:-900}"
BASE="${THINK_URL:-http://localhost:8091}"
ROAD="auto"

usage() {
  sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
}

for arg in "$@"; do
  case "$arg" in
    --docker|--local|--both) ROAD="${arg#--}" ;;
    --auto) ROAD=auto ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "verify-think-cli: unknown option $arg" >&2; exit 2 ;;
    *) BASE="$arg" ;;
  esac
done

set -uo pipefail

WRAPPER="$HERE/scripts/think.sh"
MODE_VAR="THINK_MODE"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

pass=0
fail=0
STARTED="$(date +%s)"
FAILED=""
ASK_CODE=""
ASK_SECS=""

# ---- colour -----------------------------------------------------------------------------------
# On a terminal every line says its verdict at a glance: PASS green, FAIL red, SKIP yellow, and each
# timing by its own speed - green at or under VERIFY_FAST seconds, red at or over VERIFY_SLOW,
# yellow between the two. Piped or redirected it prints plain, so a log stays readable; VERIFY_COLOR=1
# forces it on, VERIFY_COLOR=0 off, and NO_COLOR is honoured either way.
VERIFY_FAST="${VERIFY_FAST:-1}"
VERIFY_SLOW="${VERIFY_SLOW:-5}"
COLOR=0
case "${VERIFY_COLOR:-auto}" in
  1|yes|always) COLOR=1 ;;
  0|no|never) COLOR=0 ;;
  *) if [ -t 1 ] && [ -z "${NO_COLOR:-}" ] && [ "${TERM:-}" != "dumb" ]; then COLOR=1; fi ;;
esac
if [ "$COLOR" = 1 ]; then
  ESC=$(printf '\033')
  BOLD="$ESC[1m"; DIM="$ESC[2m"; RESET="$ESC[0m"
  GREEN="$ESC[32m"; RED="$ESC[31m"; YELLOW="$ESC[33m"; CYAN="$ESC[36m"
else
  BOLD=""; DIM=""; RESET=""; GREEN=""; RED=""; YELLOW=""; CYAN=""
fi

# A time, painted by how long it took, so the slow runs stand out from the fast ones.
paint_time() { # paint_time <seconds, with or without the trailing s>
  local value="${1%s}" whole
  case "$value" in
    ''|*[!0-9.]*) printf '%s' "$1"; return 0 ;;
  esac
  whole="${value%%.*}"
  [ -n "$whole" ] || whole=0
  if [ "$whole" -lt "$VERIFY_FAST" ]; then printf '%s%s%s' "$GREEN" "$1" "$RESET"
  elif [ "$whole" -ge "$VERIFY_SLOW" ]; then printf '%s%s%s' "$RED" "$1" "$RESET"
  else printf '%s%s%s' "$YELLOW" "$1" "$RESET"
  fi
}

# The configuration this run uses, printed once before the first check, so a run aimed at the wrong
# road, index or wrapper says so on its first lines instead of in a failed check later.
config() { # config <name> <value> ... - the values this run uses, one dim label each
  local name value
  printf '%s== configuration ==%s\n' "$BOLD$CYAN" "$RESET"
  while [ "$#" -gt 1 ]; do
    name="$1"; value="$2"; shift 2
    printf '  %s%-9s%s %s\n' "$DIM" "$name" "$RESET" "$value"
  done
  printf '  %s%-9s%s %s - fast <= %ss green, slow >= %ss red, VERIFY_COLOR=0 for plain\n' \
    "$DIM" "colour" "$RESET" "$( [ "$COLOR" = 1 ] && printf 'on' || printf 'off' )" \
    "$VERIFY_FAST" "$VERIFY_SLOW"
}

ok() { pass=$((pass + 1)); printf '  %sPASS%s  %-24s %s\n' "$GREEN" "$RESET" "$1" "$2"; }
no() { fail=$((fail + 1)); FAILED="$FAILED $1"; printf '  %sFAIL%s  %-24s %s\n' "$RED" "$RESET" "$1" "$2"; }
skip() { printf '  %sSKIP%s  %-24s %s\n' "$YELLOW" "$RESET" "$1" "$2"; }
say() { printf '\n%s%s%s\n' "$BOLD$CYAN" "$1" "$RESET"; }
have() { command -v "$1" >/dev/null 2>&1; }

# run_cli <label> <needle|-> <args...> - one run of the CLI through its wrapper, on the road in
# RUN_MODE. The label passes when the wrapper exits zero and its output carries the needle (or, for
# "-", anything at all); a non-zero exit names its last lines, so a broken road reads as its reason.
run_cli() {
  local label="$1" needle="$2"
  shift 2
  local start=$SECONDS code=0
  env "$MODE_VAR=$RUN_MODE" "$WRAPPER" "$@" >"$TMP/cli.out" 2>"$TMP/cli.err" || code=$?
  local took=$((SECONDS - start))
  if [ "$code" -ne 0 ]; then
    no "$label" "exit $code: $(tail -n 2 "$TMP/cli.err" | tr '\n' ' ' | cut -c1-140)"
    return
  fi
  if [ ! -s "$TMP/cli.out" ]; then
    no "$label" "the run printed nothing"
    return
  fi
  if [ "$needle" = "-" ] || grep -qF -- "$needle" "$TMP/cli.out"; then
    ok "$label" "exit 0 in $(paint_time "${took}s")"
  else
    no "$label" "the output does not carry '$needle': $(tr -d '\n' < "$TMP/cli.out" | cut -c1-120)"
  fi
}

# ask runs one request against the HTTP wrapper and leaves its body in $TMP/answer.out, with the
# status and the time in this shell as ASK_CODE and ASK_SECS - so the assertions right after it read
# the answer it just took.
ask() { # ask <label> <method> <path> [json]
  local method="$2" path="$3" body="${4:-}" out
  if [ -n "$body" ]; then
    out="$(curl -sS --max-time "$ASK_TIMEOUT" -o "$TMP/answer.out" -w '%{http_code} %{time_total}' \
      -X "$method" "$BASE$path" -H 'Content-Type: application/json' -d "$body" 2>"$TMP/answer.err")"
  else
    out="$(curl -sS --max-time "$ASK_TIMEOUT" -o "$TMP/answer.out" -w '%{http_code} %{time_total}' \
      -X "$method" "$BASE$path" 2>"$TMP/answer.err")"
  fi
  ASK_CODE="${out%% *}"
  ASK_SECS="${out##* }"
  # A dot, whatever the machine's locale writes for a decimal: curl follows the locale, and every
  # printf and comparison after this expects one form.
  ASK_SECS="${ASK_SECS//,/.}"
}

holds() { grep -qF -- "$1" "$TMP/answer.out" 2>/dev/null; }
lacks() { ! grep -qF -- "$1" "$TMP/answer.out" 2>/dev/null; }
digest() { tr -d '\n' < "$TMP/answer.out" 2>/dev/null | cut -c1-160; }

# expect <label> <code> <needle|-> <what> - one assertion on the answer ask just took
expect() {
  local label="$1" want="$2" needle="$3" what="$4"
  if [ "$ASK_CODE" != "$want" ]; then
    no "$label" "$what - expected HTTP $want, got $ASK_CODE"
    return
  fi
  if [ "$needle" = "-" ] || holds "$needle"; then
    # LC_ALL=C on the format itself: under a locale that writes 7,81 the C-locale printf would
    # refuse the dot bash already holds, and the line would print an error instead of a time.
    ok "$label" "$what ($(paint_time "$(LC_ALL=C printf '%.2f' "$ASK_SECS")s"))"
  else
    no "$label" "$what - the answer does not carry $needle: $(digest)"
  fi
}

case "$ROAD" in
  auto) MODES="$("$WRAPPER" --where)" ;;
  both) MODES="docker local" ;;
  *) MODES="$ROAD" ;;
esac

config roads "$MODES" wrapper "$BASE/health" \
  model "${MODEL:-not named, the CLI decides}" \
  compose "$COMPOSE_FILE (container $CONTAINER)" timeout "${ASK_TIMEOUT}s per run"

for RUN_MODE in $MODES; do
  say "== $RUN_MODE road =="

  READY=1
  if [ "$RUN_MODE" = docker ]; then
    if have docker && docker compose version >/dev/null 2>&1; then
      ok docker "docker and compose are here"
    else
      no docker "the docker road needs docker with the compose plugin"; READY=0
    fi
    if [ -f "$COMPOSE_FILE" ]; then
      ok stack-file "$COMPOSE_FILE is here"
    else
      no stack-file "$COMPOSE_FILE is missing, so no container can be started"; READY=0
    fi
  else
    if have node; then ok node "node is here ($(node --version 2>/dev/null))"; else
      no node "the local road needs node on this machine"; READY=0; fi
    if have npx; then ok npx "npx is here"; else
      no npx "the local road needs npx on this machine"; READY=0; fi
    if [ -f "$HERE/docker/think/src/thinking.ts" ]; then
      ok program "src/thinking.ts is in docker/think"
    else
      no program "docker/think/src/thinking.ts is missing"; READY=0
    fi
  fi

  if [ "$READY" = 0 ]; then
    skip "cli" "the $RUN_MODE road cannot run without its prerequisites"
    continue
  fi

  GOT="$(env "THINK_MODE=$RUN_MODE" "$WRAPPER" --where 2>/dev/null || true)"
  if [ "$GOT" = "$RUN_MODE" ]; then
    ok road "scripts/think.sh takes the $RUN_MODE road"
  else
    no road "scripts/think.sh reported '$GOT' instead of $RUN_MODE"
  fi

  # --help prints the program's own usage and exits, so it proves the road without spending a model call
  run_cli help - --help

  if [ "${THINK_SKIP_PROMPT:-0}" = "1" ]; then
    skip prompt "THINK_SKIP_PROMPT=1"
  elif [ -n "$MODEL" ]; then
    run_cli prompt - --prompt "Answer with the single word: ready" --think -m "$MODEL"
  else
    run_cli prompt - --prompt "Answer with the single word: ready" --think
  fi

  if [ "$RUN_MODE" = docker ]; then
    COMPOSE=(docker compose -f "$COMPOSE_FILE")
    [ -n "$PROJECT" ] && COMPOSE=(docker compose -p "$PROJECT" -f "$COMPOSE_FILE")
    if "${COMPOSE[@]}" ps --status running --services 2>/dev/null | grep -qx "$CONTAINER"; then
      ok running "the $CONTAINER container is up"
      # The program is mounted, not baked into the image, so the mount is the thing worth checking
      if "${COMPOSE[@]}" exec -T "$CONTAINER" test -f /app/src/thinking.ts >/dev/null 2>&1; then
        ok mount "src/thinking.ts is mounted at /app"
      else
        no mount "src/thinking.ts is not at /app - is docker/think mounted?"
      fi
      if "${COMPOSE[@]}" exec -T "$CONTAINER" test -d /app/node_modules >/dev/null 2>&1; then
        ok dependencies "its dependencies are installed in the volume"
      else
        no dependencies "node_modules is empty - the entrypoint never finished installing"
      fi
      if "${COMPOSE[@]}" exec -T "$CONTAINER" test -f /app/prompts.json >/dev/null 2>&1; then
        ok prompts "the prompt file a batch run reads is there"
      else
        skip prompts "no prompts.json in the mounted folder"
      fi
    else
      skip running "the $CONTAINER container is not up under $COMPOSE_FILE"
    fi
  else
    if [ -d "$HERE/docker/think/node_modules" ]; then
      ok dependencies "its dependencies are installed in docker/think"
    else
      no dependencies "no node_modules in docker/think - the first run installs them"
    fi
    if [ -f "$HERE/docker/think/prompts.json" ]; then
      ok prompts "the prompt file a batch run reads is there"
    else
      skip prompts "no prompts.json in docker/think"
    fi
    OLLAMA_URL="${OLLAMA_URL:-http://127.0.0.1:11434}"
    if curl -sS -m 5 -o /dev/null "$OLLAMA_URL/api/tags" 2>/dev/null; then
      ok ollama "the Ollama at $OLLAMA_URL answers"
    else
      no ollama "nothing answers at $OLLAMA_URL - start ollama, or set OLLAMA_URL"
    fi
  fi
done

# The HTTP wrapper is a container of its own, and only a stack has one: it is checked when it
# answers and skipped with a note otherwise, so a laptop run stays green without it.
say "== the HTTP wrapper =="
if [ "${THINK_NO_WRAPPER:-0}" = "1" ]; then
  skip wrapper "THINK_NO_WRAPPER=1"
elif ! curl -sS -m 5 -o /dev/null "$BASE/health" 2>/dev/null; then
  skip wrapper "nothing answers at $BASE - docker compose -f $COMPOSE_FILE --profile cli up -d $SERVICE"
else
  ask health GET /health
  expect health 200 '"service":"think-http"' "it names itself"
  expect limits 200 '"timeoutMs"' "it reports the bound on one run"
  expect refused-list 200 '"refused"' "it names the flags it will not run"
  # The two addresses are the container's own environment, which is what makes the same image usable
  # on another host: a run must never be pointed elsewhere by the caller instead.
  expect ollama 200 '"ollama":"http' "it reports the Ollama it thinks with"
  expect cluster 200 '"es":"http' "it reports the Elasticsearch it reads"
  ask notfound GET /run
  expect notfound 404 '"ok":false' "a GET on /run is refused"
  ask empty POST /run '{}'
  expect empty 400 'Pass the CLI arguments' "no arguments is refused, with the shape to send"
  ask junk POST /run 'not json'
  expect junk 400 'has to be JSON' "a body that is not JSON is refused"
  ask help POST /run '{"args":["--help"]}'
  expect help-ok 200 '"ok":true' "the CLI started and exited zero"
  expect help-exit 200 '"exitCode":0' "its exit code is zero"
  expect help-output 200 '"output"' "its usage is in the answer"
  if [ "${THINK_SKIP_PROMPT:-0}" = "1" ]; then
    skip prompt-http "THINK_SKIP_PROMPT=1"
  else
    ask prompt POST /run '{"args":["--prompt","Answer with the single word: ready","--think"]}'
    expect prompt-ok 200 '"ok":true' "the same prompt as an argument array"
  fi
  # A session flag needs a person at a terminal; the two addresses would take the run off this stack.
  ask interactive POST /run '{"args":["--interactive"]}'
  expect interactive 400 'not offered here' "--interactive is refused before anything starts"
  ask save POST /run '{"args":["--save","verify"]}'
  expect save 400 'not offered here' "--save is refused, since it writes a session a person owns"
  ask es-url POST /run '{"args":["--es-url","http://elsewhere:9200"]}'
  expect es-url 400 'not offered here' "--es-url is refused, so a run stays on this stack"
fi

say "== Result =="
printf '  %s checks, %s%s passed%s, %s%s failed%s, %s\n' "$((pass + fail))" \
  "$GREEN" "$pass" "$RESET" \
  "$( [ "$fail" -eq 0 ] && printf '%s' "$GREEN" || printf '%s' "$RED" )" "$fail" "$RESET" \
  "$(paint_time "$(( $(date +%s) - STARTED ))s")"
if [ "$fail" -eq 0 ]; then
  printf '  %sPASS%s - the thinking CLI answered every check\n' "$BOLD$GREEN" "$RESET"
else
  printf '  %sFAIL%s -%s\n' "$BOLD$RED" "$RESET" "$FAILED"
fi
[ "$fail" -gt 125 ] && fail=125
exit "$fail"
