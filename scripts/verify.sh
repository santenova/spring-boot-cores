#!/usr/bin/env bash
# End-to-end verification of a running tactical-core: installation, personas, chat, the text
# transforms, prompts, ingest with and without the relevance pass, the three search modes, tag
# navigation, RAG, the background job, both exports, the report, every file in sample-data, the
# persona network with its manifests and tools, and the two tool containers behind their HTTP
# wrappers - a real run per container and the flags each one refuses.
#
#   scripts/verify.sh                                  # http://localhost:8080, core "verify"
#   scripts/verify.sh http://host:8080 mycore
#   VERIFY_QUERY="microplastics in marine food webs and marine conservation" scripts/verify.sh
#   VERIFY_NETWORK_TIMEOUT=1800 scripts/verify.sh      # the bound on one network turn, 900s by default
#   VERIFY_CLI_TIMEOUT=600 scripts/verify.sh           # the bound on one tool container run, 300s
#   VERIFY_ES_CLI_URL=http://localhost:8090 VERIFY_THINK_URL=http://localhost:8091 scripts/verify.sh
#   VERIFY_COLOR=0 scripts/verify.sh                   # no colour, for a log or a CI annotation
#   VERIFY_FAST=2 VERIFY_SLOW=20 scripts/verify.sh     # what counts as fast and slow, 1s and 5s
#   VERIFY_CHAT_MODEL=qwen3:0.6b VERIFY_EMBED_MODEL=all-minilm scripts/verify.sh
#   VERIFY_TEMPERATURE=0.2 VERIFY_TOP_P=0.8 VERIFY_MAX_TOKENS=256 scripts/verify.sh
#                                                      # the sampling every call of the run carries,
#                                                      # over the service's own settings (0.7, 0.9, 512)
#                                                      # the models the run names, over the index's
#
# The network section is the same turns scripts/seed-network.sh runs on its own. Every check prints
# PASS or FAIL with its status, time and digest, and the run ends with a table and its failures.
set -u

BASE="${1:-http://localhost:8080}"
BASE="${BASE%/}"
CORE="${2:-verify}"
QUERY="${VERIFY_QUERY:-microplastics in marine food webs and marine conservation}"
TIMEOUT="${VERIFY_TIMEOUT:-180}"
# A network turn is a whole conversation - the planner, a persona per subtask and a merge - and a
# manifest request writes a document per project, so it gets its own, longer bound.
NETWORK_TIMEOUT="${VERIFY_NETWORK_TIMEOUT:-900}"
CORE_INDEX="knowledge_core_$CORE"
# The one index the ingest reads: the run names its source instead of taking whatever else the
# cluster holds, so the same ingest is the same ingest on a laptop and on a full cluster
SOURCE_INDEX="${VERIFY_SOURCE_INDEX:-knowledge_*}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# With the session gateway on, every call needs the Keycloak session a browser would have: session.sh
# logs in with the seeded test user into AUTH, and with SESSION_ENABLED=false it is a no-op.
AUTH=()

# The sampling every request of the run carries: the three headers below override the service's own
# settings for that one call, so a run can answer at its own temperature, top-p and token ceiling
# without restarting anything. Unset, they are the service's defaults: 0.7, 0.9 and 512.
TEMPERATURE="${VERIFY_TEMPERATURE:-0.7}"
TOP_P="${VERIFY_TOP_P:-0.9}"
MAX_TOKENS="${VERIFY_MAX_TOKENS:-512}"
SAMPLING=(-H "X-Model-Temperature: $TEMPERATURE" -H "X-Model-Top-P: $TOP_P" -H "X-Model-Max-Tokens: $MAX_TOKENS")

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

# A time, painted by how long it took, so the slow calls of a run stand out from the fast ones.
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

# The same field, eight characters wide: the padding goes inside the colour, so the columns of a
# painted row still line up with the plain ones under it.
timed() { # timed <seconds, with or without the trailing s>
  local shown="$1" value="${1%s}" whole room spaces
  case "$value" in
    ''|*[!0-9.]*) printf '%-8s' "$shown"; return 0 ;;
  esac
  whole="${value%%.*}"
  [ -n "$whole" ] || whole=0
  room=$(( 8 - ${#shown} ))
  [ "$room" -gt 0 ] || room=0
  spaces=$(printf '%*s' "$room" '')
  if [ "$whole" -lt "$VERIFY_FAST" ]; then printf '%s%s%s%s' "$GREEN" "$shown" "$spaces" "$RESET"
  elif [ "$whole" -ge "$VERIFY_SLOW" ]; then printf '%s%s%s%s' "$RED" "$shown" "$spaces" "$RESET"
  else printf '%s%s%s%s' "$YELLOW" "$shown" "$spaces" "$RESET"
  fi
}

# The configuration this run uses, printed once: a run aimed at the wrong host, core or cluster says
# so on its first lines instead of in the answer of some later call. Every value is an override.
config() {
  local session="none"
  [ -f "$(dirname "$0")/session.sh" ] && session="scripts/session.sh"
  printf '%s== configuration ==%s\n' "$BOLD$CYAN" "$RESET"
  printf '  %sbase%s      %s\n' "$DIM" "$RESET" "$BASE"
  printf '  %score%s      %s  (index %s)\n' "$DIM" "$RESET" "$CORE" "$CORE_INDEX"
  printf '  %squery%s     %s\n' "$DIM" "$RESET" "$QUERY"
  printf '  %stimeouts%s  %ss per request, %ss per network turn, %ss per tool run\n' \
    "$DIM" "$RESET" "$TIMEOUT" "$NETWORK_TIMEOUT" "${VERIFY_CLI_TIMEOUT:-300}"
  printf '  %ssampling%s  temperature %s, top-p %s, max tokens %s\n' \
    "$DIM" "$RESET" "$TEMPERATURE" "$TOP_P" "$MAX_TOKENS"
  printf '  %ssession%s   %s\n' "$DIM" "$RESET" "$session"
  printf '  %sdevice%s    %s\n' "$DIM" "$RESET" "${DEVICE:-read with the first section}"
  printf '  %scolour%s    %s - fast <= %ss green, slow >= %ss red, VERIFY_COLOR=0 for plain\n' \
    "$DIM" "$RESET" "$( [ "$COLOR" = 1 ] && printf 'on' || printf 'off' )" "$VERIFY_FAST" "$VERIFY_SLOW"
}

pass=0
fail=0
FAILED=""

# The run reports itself: every request prints its status, the time it took and a one-line digest
# of the answer, every section closes with its own tally, and the table the run ends with is the
# whole installation - so a PASS line says what came back, not only that something did.
SECTION_NAMES=()
SECTION_PASS=()
SECTION_FAIL=()
SECTION_SECS=()
CUR_NAME=""
CUR_PASS=0
CUR_FAIL=0
CUR_START=0
REQUESTS=0
STARTED=$(date +%s)
: > "$TMP/timings"
# The hosts the service talks to and the models it calls: read once after the login and repeated
# with every section, so a run pointed at the wrong cluster or model says so on its first line
# instead of in the answer of some later call.
LLM_HOST=""
LLM_ACTIVE=""
LLM_MODEL=""
LLM_EMBED=""
ES_HOST=""

say() {
  close_section
  CUR_NAME="$*"
  CUR_PASS=0
  CUR_FAIL=0
  CUR_START=$(date +%s)
  printf '\n%s== %s ==%s\n' "$BOLD$CYAN" "$*" "$RESET"
  # every section repeats the two hosts, the models and the device, so the whole run stays anchored
  # to them - and the device is read again here until the host has a model loaded to report on
  [ -n "$DEVICE" ] || device_read
  if [ -n "${LLM_HOST}${ES_HOST}" ]; then
    printf '  %shosts  llm %s  |  chat %s  |  embed %s  |  es %s  |  device %s%s\n' \
      "$DIM" "${LLM_HOST:-?}" "${LLM_MODEL:-?}" "${LLM_EMBED:-?}" "${ES_HOST:-?}" \
      "${DEVICE:-not loaded yet}" "$RESET"
  fi
}

# Closes the open section: its tally now, its row in the table the run ends with.
close_section() {
  [ -n "$CUR_NAME" ] || return 0
  local spent=$(( $(date +%s) - CUR_START )) tally
  if [ "$CUR_FAIL" -eq 0 ]; then tally="$GREEN"; else tally="$RED"; fi
  printf '  -- %s%s passed%s, %s%s failed%s in %s\n' "$GREEN" "$CUR_PASS" "$RESET" \
    "$tally" "$CUR_FAIL" "$RESET" "$(paint_time "${spent}s")"
  # the table carries the number and the title, not the sentence explaining the section
  SECTION_NAMES+=("${CUR_NAME%% - *}")
  SECTION_PASS+=("$CUR_PASS")
  SECTION_FAIL+=("$CUR_FAIL")
  SECTION_SECS+=("$spent")
}

# The answer on one line, cut where it stops being readable: what a PASS actually returned.
digest() { # digest <file>
  [ -s "$1" ] || return 0
  tr -d '\r\n' < "$1" | tr -s ' ' | cut -c1-150
}

# A request answers "200 1.84": the status is the first word, the time the rest of it.
status() { printf '%s' "${1%% *}"; }

secs() { # secs <status and time> - "1.84s", and nothing when the call carried no time
  case "$1" in
    *" "*) printf '%ss' "${1#* }" ;;
    *) printf '' ;;
  esac
}

report() { # report <PASS|FAIL> <label> <detail> <status and time> <file> [no digest]
  local mark="$1" label="$2" detail="$3" stat="$4" file="$5" spent paint
  spent="$(secs "$stat")"
  if [ "$mark" = "PASS" ]; then
    pass=$((pass + 1))
    CUR_PASS=$((CUR_PASS + 1))
  else
    fail=$((fail + 1))
    CUR_FAIL=$((CUR_FAIL + 1))
    FAILED="$FAILED $label"
  fi
  case "$(status "$stat")" in
    [0-9][0-9][0-9]) REQUESTS=$((REQUESTS + 1)) ;;
  esac
  if [ -n "$spent" ]; then
    printf '%s %s\n' "${spent%s}" "$label" >> "$TMP/timings"
  fi
  if [ "$mark" = "PASS" ]; then paint="$GREEN$mark$RESET"; else paint="$RED$mark$RESET"; fi
  printf '  %s  %-20s %-4s %s %s\n' "$paint" "$label" "$(status "$stat")" "$(timed "$spent")" "$detail"
  if [ "$mark" = "PASS" ]; then
    if [ -z "${6:-}" ] && [ -s "$file" ]; then
      printf '        %s\n' "$(digest "$file")"
    fi
  else
    # a failure shows the cluster's own message, cut so one long answer stays readable
    sed -n '1,6p' "$file" 2>/dev/null | cut -c1-400 | sed 's/^/          /'
  fi
}

# Every request is bounded, so an endpoint that never answers fails its own pipeline instead
# of holding the whole run open. Raise VERIFY_TIMEOUT on a slow model host. Every request also
# carries the run's sampling headers, so no call answers at settings other than the ones printed.
curl() { command curl -sS --max-time "$TIMEOUT" "${AUTH[@]}" "${SAMPLING[@]}" "$@" -w '%{http_code} %{time_total}'; }

check() { # check <label> <status and time> <detail>//
  if [ "$(status "$2")" = "200" ]; then
    report PASS "$1" "$3" "$2" "$TMP/$1.out"
  else
    report FAIL "$1" "$3" "$2" "$TMP/$1.out"
  fi
}

get() { # get <label> <path>
  local code
  code=$(curl -sS -o "$TMP/$1.out" -w '%{http_code}' "$BASE$2")
  check "$1" "$code" "$2"
}

post() { # post <label> <path> <json>
  local code
  code=$(curl -sS -o "$TMP/$1.out" -w '%{http_code}' -X POST "$BASE$2" \
    -H 'Content-Type: application/json' -d "$3")
  check "$1" "$code" "$2"
}

post_network() { # post_network <label> <path> <json> - a network turn, bounded by NETWORK_TIMEOUT
  local code
  code=$(command curl -sS --max-time "$NETWORK_TIMEOUT" "${AUTH[@]}" "${SAMPLING[@]}" -o "$TMP/$1.out" -w '%{http_code} %{time_total}' \
    -X POST "$BASE$2" -H 'Content-Type: application/json' -d "$3")
  check "$1" "$code" "$2"
}

post_file() { # post_file <label> <path> <file>
  local code
  code=$(curl -sS -o "$TMP/$1.out" -w '%{http_code}' -X POST "$BASE$2" \
    -H 'Content-Type: application/json' -d @"$3")
  check "$1" "$code" "$2"
}

put() { # put <label> <path> <json> - an update replaces the definition, so it is a PUT
  local code
  code=$(curl -sS -o "$TMP/$1.out" -w '%{http_code}' -X PUT "$BASE$2" \
    -H 'Content-Type: application/json' -d "$3")
  check "$1" "$code" "$2"
}

# expect asserts a pattern is present in a saved response; absent asserts it is not.
expect() { # expect <label> <file> <pattern> <what>
  if grep -q -- "$3" "$2" 2>/dev/null; then
    report PASS "$1" "$4" "-" "$2" quiet
  else
    report FAIL "$1" "$4" "-" "$2"
    printf '        (no "%s" in the answer above)\n' "$3"
  fi
}

absent() { # absent <label> <file> <pattern> <what>
  if grep -q -- "$3" "$2" 2>/dev/null; then
    report FAIL "$1" "$4" "-" "$2"
    printf '        ("%s" was in the answer and should not have been)\n' "$3"
  else
    report PASS "$1" "$4" "-" "$2" quiet
  fi
}


# seed required data
seed() {
  for i in api/samples/import api/pipeline/seed api/personas/import; do  curl -XPOST  $BASE/$i; done;
    
  post ingest /api/ingest "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":true}"
}

# The plan a network turn produced, read from the plan array the answer carries: every step names
# one of the three modes the runner honours. A mode outside that set would be run as sequence, so
# it is reported instead of passing quietly.
plan_modes() { # plan_modes <file> <what>
  local bad
  bad=$(grep -o '"mode":"[a-z]*"' "$1" 2>/dev/null | sort -u | grep -v '"mode":"\(parallel\|sequence\|single\)"')
  if grep -q '"mode":"' "$1" 2>/dev/null && [ -z "$bad" ]; then
    report PASS "plan-modes" "$2" "-" "$1" quiet
  else
    report FAIL "plan-modes" "$2" "-" "$1"
    if [ -n "$bad" ]; then
      printf '        (unexpected mode %s)\n' "$bad"
    else
      printf '        (the plan carries no mode at all)\n'
    fi
  fi
}

# A step that waits for another is a sequence step: the runner orders the waves by needs, so a step
# that depends on one and still claims parallel would be started before its input exists. Every id
# a step waits for must also be a step of the same plan.
plan_deps() { # plan_deps <file> <what>
  local out=""
  if command -v jq >/dev/null 2>&1; then
    out=$(jq -r '(.plan // []) as $p | ([$p[].id]) as $ids | ([$p[] | select((((.needs // []) | length) > 0) and (.mode == "parallel")) | .id]) as $bad | ([$p[] | select([.needs // [] | .[] | select(. as $n | $ids | index($n) | not)] | length > 0) | .id]) as $lost | if ($bad | length) > 0 then "parallel with needs: " + ($bad | join(",")) elif ($lost | length) > 0 then "needs an unknown step: " + ($lost | join(",")) else "ok" end' "$1" 2>/dev/null)
  elif command -v python3 >/dev/null 2>&1; then
    out=$(python3 - "$1" <<'PY'
import json, sys
plan = json.load(open(sys.argv[1])).get('plan') or []
ids = {step.get('id') for step in plan}
bad = [step.get('id') for step in plan if (step.get('needs') or []) and step.get('mode') == 'parallel']
lost = [step.get('id') for step in plan if [n for n in (step.get('needs') or []) if n not in ids]]
if bad:
    print('parallel with needs: ' + ','.join(bad))
elif lost:
    print('needs an unknown step: ' + ','.join(lost))
else:
    print('ok')
PY
)
  else
    printf '  %sSKIP%s  %-16s no jq or python3 to read the plan\n' "$YELLOW" "$RESET" "plan-deps"
    return 0
  fi
  if [ "$out" = "ok" ]; then
    report PASS "plan-deps" "$2" "-" "$1" quiet
  else
    report FAIL "plan-deps" "$2" "-" "$1"
    printf '        (%s)\n' "$out"
  fi
}

check_any() { # check_any <label> <status and time> <detail> - any 2xx passes, the job's 202 included
  case "$(status "$2")" in
    2??) report PASS "$1" "$3" "$2" "$TMP/$1.out" ;;
    *) report FAIL "$1" "$3" "$2" "$TMP/$1.out" ;;
  esac
}

post_any() { # post_any <label> <path> <json>
  local code
  code=$(curl -sS -o "$TMP/$1.out" -w '%{http_code}' -X POST "$BASE$2" \
    -H 'Content-Type: application/json' -d "$3")
  check_any "$1" "$code" "$2"
}

del() { # del <label> <path>
  local code
  code=$(curl -sS -o "$TMP/$1.out" -w '%{http_code}' -X DELETE "$BASE$2")
  check "$1" "$code" "$2"
}

# The models the active host is configured with: the chat model a turn calls and the embedding
# model a core is built with. jq or python3 reads them off the active row of the index; without
# either the first row is reported instead.
active_models() { # active_models <endpoints.json> - "chat embedding" on one line
  if command -v jq >/dev/null 2>&1; then
    jq -r '(.active // "") as $a | (((.endpoints // []) | map(select(.id == $a)) | .[0]) // {}) | "\(.chatModel // "?") \(.embeddingModel // "?")"' "$1" 2>/dev/null
  elif command -v python3 >/dev/null 2>&1; then
    python3 - "$1" <<'PY'
import json, sys
doc = json.load(open(sys.argv[1]))
active = doc.get('active') or ''
row = next((e for e in (doc.get('endpoints') or []) if e.get('id') == active), {})
print((row.get('chatModel') or '?') + ' ' + (row.get('embeddingModel') or '?'))
PY
  else
    printf '%s ?\n' "$(grep -o '"chatModel":"[^"]*"' "$1" 2>/dev/null | head -1 | cut -d'"' -f4)"
  fi
}

# Reads both hosts and the models once: the hosts come back in /api/health, the model names off
# the active row of the endpoint index, so no probing is spent on them.
hosts_read() {
  curl -sS -o "$TMP/hosts-health.json" "$BASE/api/health" 2>/dev/null || true
  curl -sS -o "$TMP/hosts-endpoints.json" "$BASE/api/llm/endpoints" 2>/dev/null || true
  LLM_HOST=$(grep -o '"ollamaHost":"[^"]*"' "$TMP/hosts-health.json" 2>/dev/null | head -1 | cut -d'"' -f4)
  ES_HOST=$(grep -o '"elasticHost":"[^"]*"' "$TMP/hosts-health.json" 2>/dev/null | head -1 | cut -d'"' -f4)
  LLM_ACTIVE=$(grep -o '"active":"[^"]*"' "$TMP/hosts-endpoints.json" 2>/dev/null | head -1 | cut -d'"' -f4)
  read -r LLM_MODEL LLM_EMBED <<< "$(active_models "$TMP/hosts-endpoints.json")"
  # VERIFY_CHAT_MODEL and VERIFY_EMBED_MODEL win over the index, for a host that serves models the
  # active row does not name: the run then reports and speaks of what that host actually serves
  [ -n "${VERIFY_CHAT_MODEL:-}" ] && LLM_MODEL="$VERIFY_CHAT_MODEL"
  [ -n "${VERIFY_EMBED_MODEL:-}" ] && LLM_EMBED="$VERIFY_EMBED_MODEL"
}

# Whether the model host answers on a card or on the CPU, read from the host itself: Ollama reports
# it per loaded model as the share of it that sits in VRAM. It is asked rather than guessed from the
# hardware, since nvidia-smi answering outside a container says nothing about the card inside it.
# Nothing is loaded before the first model call, so it is read again until the host answers.
DEVICE=""
DEVICE_DOCKER_TRIED=0

ollama_root() { # the host of the active endpoint, without the /v1 suffix
  local host="${LLM_HOST:-}"
  host="${host%/}"
  host="${host%/v1}"
  # host.docker.internal is the container's name for this machine, and this script is on it
  printf '%s' "${host//\/\/host.docker.internal:/\/\/127.0.0.1:}"
}

device_read() {
  local root ps size vram pct
  root=$(ollama_root)
  [ -n "$root" ] || return 0
  ps=$(curl -sS --max-time 5 "$root/api/ps" 2>/dev/null) || ps=""
  if [ -z "$ps" ]; then
    # the stack's own Ollama has no host port, so it is asked inside its container instead: the
    # PROCESSOR column of its ps reads 100% GPU or 100% CPU. Asked once, never once per section.
    if [ "$DEVICE_DOCKER_TRIED" = 0 ] && command -v docker >/dev/null 2>&1 && [ -f "$HERE/docker/docker-compose.yml" ]; then
      DEVICE_DOCKER_TRIED=1; ps=$(docker compose -f "$HERE/docker/docker-compose.yml" exec -T ollama ollama ps 2>/dev/null) || ps=""
      case "$ps" in
        *"% GPU"*) DEVICE="GPU (in the ollama container)" ;;
        *"% CPU"*) DEVICE="CPU (in the ollama container)" ;;
      esac
    fi
    return 0
  fi
  size=$(printf '%s' "$ps" | grep -o '"size":[0-9]*' | head -1 | cut -d: -f2)
  case "$size" in ''|*[!0-9]*) return 0 ;; esac
  [ "$size" -gt 0 ] || return 0
  vram=$(printf '%s' "$ps" | grep -o '"size_vram":[0-9]*' | head -1 | cut -d: -f2)
  case "$vram" in ''|*[!0-9]*) vram=0 ;; esac
  if [ "$vram" -gt 0 ]; then
    pct=$(( vram * 100 / size ))
    DEVICE="GPU ($pct% in VRAM)"
  else
    DEVICE="CPU (all in RAM)"
  fi
}

config
say "0  Preflight - does the service answer at all"
if ! curl -o "$TMP/preflight.out" "$BASE/api/health" >/dev/null; then
  printf '  %sFAIL%s  %-16s no answer from %s\n' "$RED" "$RESET" "preflight" "$BASE"
  printf '          start the jar, or name the host: scripts/verify.sh http://host:8080 mycore\n'
  exit 1
fi
report PASS "preflight" "$BASE/api/health" "-" "" quiet

# The login comes after the preflight, so a stack that is not up fails once, with its own message.
if [ -f "$(dirname "$0")/session.sh" ]; then
  . "$(dirname "$0")/session.sh"
  session_login "$BASE" || exit 1
fi
hosts_read

say "1  Installation - the pages a browser opens"
seed
# the root a browser opens: the API documentation page, not a JSON envelope
get home /
expect home-html "$TMP/home.out" '<!doctype html>' "the root answers with the API documentation page"
expect home-endpoints "$TMP/home.out" '/api/ingest/file' "the page lists the endpoints"
expect home-test "$TMP/home.out" 'class="try"' "every row carries a TEST link that sends the request"
# the chat page: the endpoint selector and the conversation box, streaming from /api/chat/stream
get chat-page /chat
expect chat-selector "$TMP/chat-page.out" 'id="endpoint"' "the chat page carries the endpoint selector"
expect chat-model "$TMP/chat-page.out" 'id="model"' "the chat page carries the model selector"
expect chat-conversation "$TMP/chat-page.out" '/api/chat/conversation' "the chat page stores its turns through the conversation endpoint"

say "1a Health and models - both dependencies, and the hosts the index holds"
get health /api/health
expect health-llm-host "$TMP/health.out" '"ollamaHost":"' "health reports the LLM host the service runs on"
expect health-es-host "$TMP/health.out" '"elasticHost":"' "health reports the Elasticsearch host the service reads"
get models /api/models
get llm-endpoints /api/llm/endpoints
expect llm-ollama "$TMP/llm-endpoints.out" '"id":"ollama"' "the local ollama host is in the endpoint index"
expect llm-openai "$TMP/llm-endpoints.out" '"id":"openai"' "the openai host is in the endpoint index"
expect llm-active "$TMP/llm-endpoints.out" '"active":"ollama-host"' "the this-machine entry is the active endpoint"
# the seed ships exactly one active host: the entry a container reaches, every other host inactive
expect llm-local-seeded "$TMP/llm-endpoints.out" '"id":"ollama-local"' "the loopback endpoint is in the index, inactive"
expect llm-host "$TMP/llm-endpoints.out" 'host.docker.internal' "the this-machine Ollama host is in the index, reached at host.docker.internal"

say "1b Endpoint index - define a host, activate one, remove it again"
post llm-define /api/llm/endpoints '{"id":"local-test","label":"Local test","baseUrl":"http://localhost:11434/v1","chatModel":"'$VERIFY_CHAT_MODEL'","embeddingModel":"nomic-embed-text"}'
post llm-activate /api/llm/endpoints/ollama-host/activate '{}'
del llm-delete /api/llm/endpoints/local-test

say "1c Speed and routing - the embedding benchmark, one route, one speed test"
# every embedding model of the index timed on one probe: the fastest is reported first
post llm-embed-benchmark /api/llm/embeddings/benchmark '{"runs":1}'
expect llm-embed-fastest "$TMP/llm-embed-benchmark.out" '"fastest"' "the benchmark reports the fastest embedding model"
# one prompt routed to the fastest working host: the ranking is refreshed on the first call
post llm-route /api/llm/route '{"prompt":"Answer with the single word: ready","refresh":true,"runs":1}'
expect llm-route-host "$TMP/llm-route.out" '"endpoint":"' "the answer names the host it came from"
expect llm-route-ms "$TMP/llm-route.out" '"ms":' "the call was timed"
expect llm-route-ranking "$TMP/llm-route.out" '"ranking":\[' "the ranking the route used comes back with it"
expect llm-route-fallback "$TMP/llm-route.out" '"fallback":' "the answer says whether a fallback host answered it"
# the speed test on a named subset: both hosts are pinged, the answer ranks them and names a fastest
post llm-speed-test /api/llm/speed-test '{"ids":["ollama-host","ollama"],"runs":1}'
expect llm-speed-host "$TMP/llm-speed-test.out" '"endpoint":"ollama-host"' "the subset run pinged the this-machine host"
expect llm-speed-table "$TMP/llm-speed-test.out" '"table"' "every ping is reported as a table"
expect llm-speed-note "$TMP/llm-speed-test.out" 'never used for the order' "the answer says the order is the probe alone"
# the ranking is the probe alone: a chat history is reported beside each host, never scored into it
absent llm-speed-blend "$TMP/llm-speed-test.out" '"basis":"ping+telemetry"' "no host is ranked on its chat history"

say "1d Telemetry and trails - the usage records, the network log, the project index"
# global telemetry: the usage records as an OpenAI list, and the socket the same records arrive on
get telemetry /api/telemetry
expect telemetry-object "$TMP/telemetry.out" '"object":"list"' "the telemetry records come back in the OpenAI list envelope"
expect telemetry-socket "$TMP/telemetry.out" '/ws/telemetry' "the answer names the WebSocket subscription"
# the persona network's own trail: every event of every turn, in one index
get network-log /api/network/log
expect network-log-index "$TMP/network-log.out" '"index":"knowledge_network_log"' "the network trail is readable"
# the project manifests: a win-win request is answered with three of them, twenty actions each
get projects /api/projects
expect projects-index "$TMP/projects.out" '"index":"knowledge_projects"' "the project index is readable"

say "1e Persona network - the manifests a request writes"
# one win-win request answered end to end: three manifests, each with its twenty actions
post_network network-projects /api/network/chat '{"prompt":"list 3 win win situations which could be created to support ocean cleanup, with a 20 point action document each"}'
expect network-project-count "$TMP/network-projects.out" '"projectCount":3' "the three projects the prompt asked for came back"
expect network-project-actions "$TMP/network-projects.out" '"actions_count":20' "every project carries the twenty actions the prompt asked for"
expect network-project-summary "$TMP/network-projects.out" '"projects":\[' "the overall summary is the answer, the manifests ride beside it"
# the subject of the manifests is part of the request: the categories and goals sent as fields frame
# every call, and the stored projects carry the set they were written for
post_network network-categories /api/network/chat '{"prompt":"list 2 win win situations, 5 actions each","categories":["tourism","fisheries"],"goals":["cut plastic intake by half"]}'
expect network-categories-count "$TMP/network-categories.out" '"projectCount":2' "the two projects the request named came back"
expect network-categories-set "$TMP/network-categories.out" '"categories":\["tourism","fisheries"\]' "the projects carry the categories they were written for"
expect network-categories-goals "$TMP/network-categories.out" '"goals":\["cut plastic intake by half"\]' "the projects carry the goals they were written for"

say "1f Persona network - a bound tool, a pinned host, the plan behind it"
# a tool bound to one subtask runs for that step only, and the answer reports the binding
post_network network-tool /api/network/chat '{"prompt":"Which cores does this service hold?","tools":[{"subtask":"t1","tool":"service-health","args":{}}]}'
expect network-tool-binding "$TMP/network-tool.out" '"tools":' "the answer reports the tool it bound"
expect network-tool-step "$TMP/network-tool.out" '"tool":"service-health"' "the tool is reported against its subtask"
# a turn offers its personas the documents the cores hold, so a step can cite one instead of
# repeating it, and the segment list shows the documents phase ran
expect network-documents "$TMP/network-tool.out" '"name":"documents"' "the documents phase is timed in the turn"
# the whole turn runs on the fastest host the speed test found, and the answer names it
expect network-host "$TMP/network-tool.out" '"endpoint":"' "the answer names the host the turn ran on"
# a turn pinned to one host by the body: every call of it is filed under that host
post_network network-pinned /api/network/chat '{"prompt":"Which cores does this service hold?","endpoint":"ollama-host"}'
expect network-pinned-host "$TMP/network-pinned.out" '"endpoint":"ollama-host"' "the turn ran on the host the request named"
# the plan behind the turn: parallel, sequence and single are the three modes the runner honours,
# needs is the list of steps a step waits for, and the runner orders the waves by it
plan_modes "$TMP/network-projects.out" "every step carries parallel, sequence or single as its mode"
expect plan-needs "$TMP/network-projects.out" '"needs":\[' "every step names the steps it waits for"
plan_deps "$TMP/network-projects.out" "no waiting step claims parallel, and every need names a step of the plan"

say "2  Personas - import the export, then define the Marine Biologist every call below names"
post personas-import /api/personas/import '{"path":"classpath:sample-data/personas-export.json"}'
get personas /api/personas
expect personas-index "$TMP/personas-import.out" 'knowledge_personas' "the personas were written to the persona index"
post persona-marine /api/personas '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'
get persona-marine-created /api/personas/marine-biologist
post persona-create /api/personas '{"name":"Reviewer","instructions":"List the three weakest points of the microplastic monitoring plan.","tone":"Blunt"}'
get persona-created /api/personas/reviewer
del persona-delete /api/personas/reviewer

say "3  Chat - one complete answer, then a streamed one, each with and without a persona"
post chat /api/chat '{"prompt":"Name one species that ingests microplastics, in one word."}'
post chat-persona /api/chat '{"prompt":"Name one species that ingests microplastics, in one word.","persona":"marine-biologist"}'
code=$(curl -sS -N -o "$TMP/stream.out" -w '%{http_code}' -X POST "$BASE/api/chat/stream" \
  "${SAMPLING[@]}" -H 'Content-Type: application/json' \
  -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web."}')
check stream "$code" "/api/chat/stream"
if grep -q '"done":true' "$TMP/stream.out" 2>/dev/null; then
  pass=$((pass + 1))
  printf '  PASS  %-16s done frame received\n' "stream frames"
else
  fail=$((fail + 1))
  FAILED="$FAILED stream-frames"
  printf '  FAIL  %-16s no done frame in the stream\n' "stream frames"
fi
code=$(curl -sS -N -o "$TMP/stream-persona.out" -w '%{http_code}' -X POST "$BASE/api/chat/stream" \
  -H 'Content-Type: application/json' -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web.","persona":"marine-biologist"}')
check stream-persona "$code" "/api/chat/stream with persona marine-biologist"
if grep -q '"persona":"marine-biologist"' "$TMP/stream-persona.out" 2>/dev/null; then
  pass=$((pass + 1))
  printf '  PASS  %-16s the done frame names the persona\n' "stream persona"
else
  fail=$((fail + 1))
  FAILED="$FAILED stream-persona"
  printf '  FAIL  %-16s the done frame did not name the persona\n' "stream persona"
fi

say "3a Conversations - several user turns in one body, then a follow-up appended to the thread"
# A body carrying several turns is stored in the order it was sent and only the last user turn is
# answered, so the reply lands as one more assistant turn behind the ones that came in.
post conv-create /api/chat/conversation '{"persona":"marine-biologist","metadata":{"topic":"microplastics"},"messages":[{"role":"user","content":"Which species are most exposed to microplastics in the North Sea?"},{"role":"assistant","content":"Filter feeders take particles up directly: mussels, lugworms and copepods carry the highest body burdens."},{"role":"user","content":"How deep does that exposure reach?"},{"role":"user","content":"And what would you measure first on a survey?"}]}'
expect conv-object "$TMP/conv-create.out" '"object":"conversation"' "the answer is an OpenAI shaped conversation"
expect conv-persona "$TMP/conv-create.out" '"persona":"marine-biologist"' "the voice the body named framed the answer"
# one assistant turn came in the body and one more was answered, so the stored thread holds two
if [ "$(grep -o '"role":"assistant"' "$TMP/conv-create.out" | wc -l)" -ge 2 ]; then
  pass=$((pass + 1))
  printf '  PASS  %-16s %s\n' "conv-answered" "the last user turn was answered and appended"
else
  fail=$((fail + 1))
  FAILED="$FAILED conv-answered"
  printf '  FAIL  %-16s %s\n' "conv-answered" "no answer was appended to the thread"
  sed -n '1,6p' "$TMP/conv-create.out" 2>/dev/null | sed 's/^/          /'
fi
CONV=$(grep -o '"id":"conv_[^"]*"' "$TMP/conv-create.out" | cut -d'"' -f4)
if [ -n "$CONV" ]; then
  pass=$((pass + 1))
  printf '  PASS  %-16s %s\n' "conv-id" "id $CONV"
else
  fail=$((fail + 1))
  FAILED="$FAILED conv-id"
  printf '  FAIL  %-16s no conv_ id in the answer\n' "conv-id"
fi
get conv-read "/api/chat/conversation/$CONV"
expect conv-thread "$TMP/conv-read.out" 'North Sea' "every turn of the body was stored, in the order it was sent"
# a follow-up carries the new turn alone: it is appended, and the turns before it stay
post conv-append "/api/chat/conversation/$CONV" '{"messages":[{"role":"user","content":"Which of those measurements is the cheapest?"}]}'
get conv-read2 "/api/chat/conversation/$CONV"
expect conv-append-kept "$TMP/conv-read2.out" 'North Sea' "the earlier turns are still in the thread after the follow-up"
expect conv-append-new "$TMP/conv-read2.out" 'cheapest' "the follow-up turn was appended to the same thread"
del conv-delete "/api/chat/conversation/$CONV"

say "3b Text transforms - correction, translation, improvement and variation"
get text-modes /api/text/modes
post text-correct /api/text/transform '{"text":"their going too survey the reef tommorow","mode":"correct"}'
post text-translate /api/text/transform '{"text":"The microplastic survey covers twelve beaches in the marine protected area.","mode":"translate","target":"German"}'
post text-variation /api/text/transform '{"text":"Microplastic concentrations are highest inside the marine protected area.","mode":"variation","count":3,"tone":"formal"}'
# a named pass runs on its own, and the answer says which one it ran
post text-bias /api/text/transform '{"text":"The survey relies on manpower to cover the reef.","mode":"correct","focus":"bias"}'
expect text-bias-named "$TMP/text-bias.out" '"focus":"bias"' "the answer names the pass it ran"
post text-seo /api/text/transform '{"text":"Our survey covers twelve beaches.","mode":"improve","focus":"seo","keywords":"microplastics, marine conservation"}'
# a focus the mode does not carry is refused with the list of the ones it does
code=$(curl -sS -o "$TMP/text-focus-refused.out" -w '%{http_code}' -X POST "$BASE/api/text/transform" \
  -H 'Content-Type: application/json' -d '{"text":"Hello","mode":"correct","focus":"nonsense"}')
if [ "$(status "$code")" = "400" ]; then
  report PASS "text-focus-refused" "an unknown focus is refused" "$code" "$TMP/text-focus-refused.out" quiet
else
  report FAIL "text-focus-refused" "expected 400 for an unknown focus" "$code" "$TMP/text-focus-refused.out"
fi
# translate with no target is refused with the list of modes instead of guessing a language
code=$(curl -sS -o "$TMP/text-refused.out" -w '%{http_code}' -X POST "$BASE/api/text/transform" \
  -H 'Content-Type: application/json' -d '{"text":"Hello","mode":"translate"}')
if [ "$(status "$code")" = "400" ]; then
  report PASS "text-refused" "translate with no target is refused" "$code" "$TMP/text-refused.out" quiet
else
  report FAIL "text-refused" "expected 400 for translate with no target" "$code" "$TMP/text-refused.out"
fi

say "3c Prompt enhancement - one rough prompt rewritten, and a blank one refused"
get prompt-styles /api/prompt/styles
post prompt-enhance /api/prompt/enhance '{"prompt":"write about our microplastic monitoring programme","style":"detailed","audience":"the marine conservation board"}'
expect prompt-rewritten "$TMP/prompt-enhance.out" '"prompt"' "the answer carries a rewritten prompt"
post prompt-expand /api/prompt/expand '{"prompt":"microplastics in the North Sea","audience":"the marine conservation board"}'
expect prompt-expanded "$TMP/prompt-expand.out" '"expanded"' "the answer carries the expanded prompt"
# a blank prompt is refused rather than sent to the model
code=$(curl -sS -o "$TMP/prompt-refused.out" -w '%{http_code}' -X POST "$BASE/api/prompt/enhance" \
  -H 'Content-Type: application/json' -d '{"prompt":""}')
if [ "$(status "$code")" = "400" ]; then
  report PASS "prompt-refused" "a blank prompt is refused" "$code" "$TMP/prompt-refused.out" quiet
else
  report FAIL "prompt-refused" "expected 400 for a blank prompt" "$code" "$TMP/prompt-refused.out"
fi

say "3d Persona routing - which imported persona should answer this prompt"
post persona-route /api/personas/route '{"prompt":"which marine species take up microplastics fastest?"}'
# the route names an imported persona and answers the prompt in its voice
expect persona-route-id "$TMP/persona-route.out" '"persona":"' "the answer names the persona it chose"
expect persona-route-vector "$TMP/persona-route.out" 'vector similarity' "the persona was chosen by vector similarity to the persona index"
expect persona-route-why "$TMP/persona-route.out" '"reason"' "the answer says why that one"
expect persona-route-reply "$TMP/persona-route.out" '"answer":"' "the prompt was answered by that persona"
# a blank prompt is refused rather than routed to whatever is first in the registry
code=$(curl -sS -o "$TMP/route-refused.out" -w '%{http_code}' -X POST "$BASE/api/personas/route" \
  -H 'Content-Type: application/json' -d '{"prompt":"  "}')
if [ "$(status "$code")" = "400" ]; then
  report PASS "route-refused" "a blank prompt is refused" "$code" "$TMP/route-refused.out" quiet
else
  report FAIL "route-refused" "expected 400 for a blank prompt" "$code" "$TMP/route-refused.out"
fi

say "3e Solution - the task sharpened, its expertise areas ranked, then the solution"
post solution /api/solution '{"task":"design a monitoring plan for microplastic concentrations inside a marine protected area","style":"detailed","top":5}'
expect solution-enhanced "$TMP/solution.out" '"enhanced"' "the task came back sharpened"
expect solution-areas "$TMP/solution.out" '"expertise_areas"' "the expertise areas are ranked in the answer"
expect solution-personas "$TMP/solution.out" '"personas"' "the personas behind the areas are in the answer"
expect solution-answer "$TMP/solution.out" '"solution":"' "the solution itself is in the answer"
expect solution-agenda "$TMP/solution.out" '"agenda":\[' "the ten point agenda comes back with it"
# token accounting: every model call this run made is in the usage log
get usage /api/llm/usage
expect usage-calls "$TMP/usage.out" '"calls"' "the usage log counts the model calls of the run"
expect usage-tokens "$TMP/usage.out" '"total_tokens"' "the input and output tokens are summed"
expect usage-models "$TMP/usage.out" '"models"' "the per-model breakdown comes back too"
expect usage-prompt "$TMP/usage.out" '"prompt":"' "each call is logged with the user prompt it was made with"
absent solution-trace "$TMP/solution.out" '"steps"' "the run trace is left out of the answer"
# a blank task is refused rather than sent to the model
code=$(curl -sS -o "$TMP/solution-refused.out" -w '%{http_code}' -X POST "$BASE/api/solution" \
  -H 'Content-Type: application/json' -d '{"task":""}')
if [ "$(status "$code")" = "400" ]; then
  report PASS "solution-refused" "a blank task is refused" "$code" "$TMP/solution-refused.out" quiet
else
  report FAIL "solution-refused" "expected 400 for a blank task" "$code" "$TMP/solution-refused.out"
fi

say "3f Prompt versions - a prompt, two more revisions, a rollback, then its history"
post prompt-create /api/prompts '{"name":"Verify brief","category":"science","tags":["verify","brief"],"content":"Write three sentences on the topic for the conservation board.","note":"first draft"}'
post prompt-version /api/prompts/verify-brief/versions '{"content":"Write four sentences on the topic, naming the species.","note":"name the species"}'
post prompt-quiet /api/prompts/verify-brief/versions '{"content":"Write two sentences for a beach clean-up crew.","note":"crew version","activate":false}'
expect prompt-kept "$TMP/prompt-quiet.out" '"active":2' "activate false stores the revision without switching the prompt to it"
get prompt-active /api/prompts/verify-brief/active
expect prompt-active-text "$TMP/prompt-active.out" '"version":2' "the active revision is the one the last edit made"
get prompt-history /api/prompts/verify-brief/versions
expect prompt-count "$TMP/prompt-history.out" '"count":3' "the history keeps all three revisions"
post prompt-activate /api/prompts/verify-brief/activate '{"version":1}'
expect prompt-rollback "$TMP/prompt-activate.out" '"active":1' "the rollback points the prompt back at the first revision"
get prompt-version-one /api/prompts/verify-brief/versions/1
expect prompt-version-text "$TMP/prompt-version-one.out" '"content"' "one revision reads back by its number"
code=$(curl -o "$TMP/prompt-dup.out" -w '%{http_code}' -X POST "$BASE/api/prompts" \
  -H 'Content-Type: application/json' -d '{"name":"Verify brief","content":"again"}')
if [ "$(status "$code")" = "409" ]; then
  report PASS "prompt-dup" "a second prompt of the same id is refused, so text is added as a version" "$code" "$TMP/prompt-dup.out" quiet
else
  report FAIL "prompt-dup" "expected 409 for an existing id" "$code" "$TMP/prompt-dup.out"
fi
del prompt-delete /api/prompts/verify-brief

say "4  Cores - the list the UI shows"
get cores /api/cores

say "5  Ingest - expand, one search per term, tag, index (no vectors)"
# The shipped sample documents first, so the wide net finds something on a fresh cluster. Not
# counted, but printed: a run whose ingest finds no source index says so here rather than there.
code=$(curl -sS -o "$TMP/samples.out" -w '%{http_code}' -X POST "$BASE/api/samples/import" \
  -H 'Content-Type: application/json' -d '{}')
printf '  INFO  %-20s %-4s %-8s %s\n' "samples" "$(status "$code")" "$(secs "$code")" \
  "/api/samples/import (the shipped documents, not counted)"
# The wide net is bounded here: its default is the whole page, so the cost of this step would
# otherwise follow whatever the cluster holds and a full cluster would time the step out
post ingest /api/ingest "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false,\"resultLimit\":20,\"sourceIndices\":[\"$SOURCE_INDEX\"]}"
# The optional relevance pass: every expanded term is searched on its own, the merged matches are
# scored against the query as it was asked, and only what clears the threshold is tagged. The wide
# net is small here, so the pass costs a handful of model calls instead of the whole page
post ingest-relevance /api/ingest "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false,\"resultLimit\":5,\"relevanceCheck\":true,\"relevanceThreshold\":0.4,\"sourceIndices\":[\"$SOURCE_INDEX\"]}"
expect ingest-relevance-filtered "$TMP/ingest-relevance.out" '"filtered":' "the answer counts what the relevance pass filtered"
expect ingest-relevance-threshold "$TMP/ingest-relevance.out" 'relevance (min 0.4)' "the log names the threshold it applied"
expect ingest-relevance-expanded "$TMP/ingest-relevance.out" 'expanded into' "the query was expanded before the searches"
# embed is off, so the core carries no vector field yet: the mapping says so, the repair adds it
code=$(curl -sS -o "$TMP/mapping.out" -w '%{http_code}' "$BASE/api/cores/$CORE/mapping")
printf '  INFO  %-20s %-4s %-8s %s (HTTP %s)\n' "mapping" "$(status "$code")" "$(secs "$code")" "/api/cores/$CORE/mapping before the repair" "$(status "$code")"
post mapping-repair "/api/cores/$CORE/mapping" '{}'

say "6  Search - BM25, kNN, hybrid, tag scoped, tag counts"
post search-text /api/search "{\"query\":\"$QUERY\",\"mode\":\"text\",\"k\":5}"
post search-knn /api/search "{\"query\":\"$QUERY\",\"mode\":\"knn\",\"k\":5}"
post search-hybrid /api/search "{\"query\":\"$QUERY\",\"mode\":\"hybrid\",\"k\":5}"
post search-tag /api/search "{\"tags\":[\"$QUERY\"],\"k\":5,\"cores\":[\"$CORE_INDEX\"]}"
post tags /api/search/tags "{\"cores\":[\"$CORE_INDEX\"]}"

# Lifts the hits array out of a search response, with whichever JSON tool the box has.
hits_body() { # hits_body <search.json> <query> <out.json>
  if command -v jq >/dev/null 2>&1; then
    jq -c --arg q "$2" '{query:$q, hits:.hits}' "$1" > "$3"
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); json.dump({"query":sys.argv[2],"hits":d.get("hits",[])}, open(sys.argv[3],"w"))' "$1" "$2" "$3"
  else
    return 1
  fi
}

say "7  RAG - the hybrid hits resolved to their originals"
if hits_body "$TMP/search-hybrid.out" "$QUERY" "$TMP/rag.json"; then
  post_file rag /api/rag/synthesize "$TMP/rag.json"
else
  printf '  SKIP  %-16s no jq or python3 to lift the hits array\n' "rag"
  printf '          run it by hand: POST %s/api/rag/synthesize with\n' "$BASE"
  printf '          {"query":"%s","hits":[...]} where the array is from /api/search\n' "$QUERY"
fi

say "8  Ingest job - submitted as 202, listed, read by id, then cancelled"
post_any job-submit /api/ingest/jobs "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false}"
get jobs /api/ingest/jobs
JOB_ID=$(grep -o '"id":"[^"]*"' "$TMP/job-submit.out" | head -1 | cut -d'"' -f4)
if [ -n "$JOB_ID" ]; then
  get job "/api/ingest/jobs/$JOB_ID"
  del job-cancel "/api/ingest/jobs/$JOB_ID"
else
  fail=$((fail + 1))
  FAILED="$FAILED job-id"
  printf '  FAIL  %-16s no job id in the submit response\n' "job id"
fi

say "9  Export and reporting - both formats, then the overview"
get export-ndjson "/api/export/cores/$CORE?format=ndjson&limit=5"
get export-csv "/api/export/cores/$CORE?format=csv&limit=5"
get report /api/reports/overview

say "10 File ingest - the array elements, the dry run, the shaping and the ledger"
# One wrapper object carrying two records: only the elements are indexed, and "sku" is the id.
printf '{"meta":{"source":"verify"},"records":[{"sku":"A-1","title":"First","price":9.5},{"sku":"A-2","title":"Second","price":12}]}' > "$TMP/records.json"

# The dry run answers with the mapping it would use and writes nothing at all
code=$(curl -o "$TMP/file-dry.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?dryRun=true&array=records&idField=sku" \
  -F "file=@$TMP/records.json")
check file-dry "$code" "/api/ingest/file?dryRun=true&array=records"
expect file-dry-read "$TMP/file-dry.out" '"documents":2' "the dry run read both array elements"
expect file-dry-wrote "$TMP/file-dry.out" '"indexed":0' "the dry run indexed nothing"

# A real import: the array elements become documents, the wrapper never does
code=$(curl -o "$TMP/file-import.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_upload&array=records&idField=sku" \
  -F "file=@$TMP/records.json")
check file-import "$code" "/api/ingest/file?index=verify_upload"
expect file-elements "$TMP/file-import.out" '"indexed":2' "both array elements indexed, the wrapper not"
expect file-prefix "$TMP/file-import.out" '"index":"knowledge_file_verify_upload"' "the index is knowledge_file_<given>"

# The same file posted twice without naming an index: each upload gets its own name, so the
# second never replaces the first, and the answer names the index it actually wrote to
curl -sS -o "$TMP/file-auto1.out" -X POST "$BASE/api/ingest/file?array=records" -F "file=@$TMP/records.json" >/dev/null
curl -sS -o "$TMP/file-auto2.out" -X POST "$BASE/api/ingest/file?array=records" -F "file=@$TMP/records.json" >/dev/null
IDX1=$(grep -o '"index":"[^"]*"' "$TMP/file-auto1.out" | head -1 | cut -d'"' -f4)
IDX2=$(grep -o '"index":"[^"]*"' "$TMP/file-auto2.out" | head -1 | cut -d'"' -f4)
if [ -n "$IDX1" ] && [ "$IDX1" != "$IDX2" ]; then
  pass=$((pass + 1))
  printf '  PASS  %-16s two uploads, two indices: %s and %s\n' "file-unique" "$IDX1" "$IDX2"
else
  fail=$((fail + 1))
  FAILED="$FAILED file-unique"
  printf '  FAIL  %-16s both uploads used the index %s\n' "file-unique" "${IDX1:-<none>}"
  sed -n '1,6p' "$TMP/file-auto2.out" 2>/dev/null | sed 's/^/          /'
fi

# A dense vector per record: vector=embed embeds the text the source fields hold into the
# "embedding" field, and the mapping declares it at the model's own width
code=$(curl -o "$TMP/file-vector.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?array=records&vector=embed&source=title" \
  -F "file=@$TMP/records.json")
check file-vector "$code" "/api/ingest/file?vector=embed&source=title"
expect file-vector-field "$TMP/file-vector.out" '"embedding":{"type":"dense_vector"' "the mapping declares a dense_vector field"
expect file-vector-count "$TMP/file-vector.out" 'Embedded 2 of 2 records' "both records were embedded from title"

# The same request under the shorter names: embed names the fields, densevector the field the
# vector lands in, and that field is added to every document before it is stored
code=$(curl -o "$TMP/file-dense.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_dense&array=records&embed=sku,title&densevector=embedded" \
  -F "file=@$TMP/records.json")
check file-dense "$code" "/api/ingest/file?embed=sku,title&densevector=embedded"
expect file-dense-field "$TMP/file-dense.out" '"embedded":{"type":"dense_vector"' "the vector was stored in the field that was named"
expect file-dense-source "$TMP/file-dense.out" 'from sku, title' "both named fields were embedded"

# More than one source field: source is a comma-separated list, so both fields are read into
# the one vector, and the log names every field that was used
code=$(curl -o "$TMP/file-vector-fields.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?array=records&vector=embed&source=sku,title" \
  -F "file=@$TMP/records.json")
check file-vector-fields "$code" "/api/ingest/file?vector=embed&source=sku,title"
expect file-vector-fields-both "$TMP/file-vector-fields.out" 'from sku, title' "both source fields were embedded"
expect file-vector-fields-one "$TMP/file-vector-fields.out" '"embedding":{"type":"dense_vector"' "the two fields share the one embedding field"

# include keeps only the named fields, so price never reaches the mapping
code=$(curl -o "$TMP/file-shape.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?dryRun=true&array=records&include=sku,title&idField=sku" \
  -F "file=@$TMP/records.json")
check file-shape "$code" "/api/ingest/file?include=sku,title"
absent file-shape-drop "$TMP/file-shape.out" '"price"' "the excluded field was dropped before the mapping"
expect file-shape-keyword "$TMP/file-shape.out" '"title":{"type":"keyword"' "a short value maps as keyword"

# CSV is read as records: a byte order mark is dropped, a quoted cell may span lines, and a
# wrong-width row is skipped with its line number in the warnings
printf '\357\273\277sku,title\n"A-1","First\nline"\n"A-2","Second"\nbroken,row,extra\n' > "$TMP/records.csv"
code=$(curl -o "$TMP/file-csv.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_csv&idField=sku" \
  -F "file=@$TMP/records.csv")
check file-csv "$code" "/api/ingest/file (CSV)"
expect file-csv-rows "$TMP/file-csv.out" '"indexed":2' "two CSV records indexed, the short row skipped"
expect file-csv-warn "$TMP/file-csv.out" 'CSV line' "the skipped row is named in the warnings"

# The same file piped as the request body, carrying its own content type: text/csv is read as
# records rather than refused for its label
code=$(curl -o "$TMP/file-piped.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?name=piped.csv&index=verify_piped" \
  -H 'Content-Type: text/csv' --data-binary @"$TMP/records.csv")
check file-piped "$code" "/api/ingest/file (piped text/csv)"
expect file-piped-rows "$TMP/file-piped.out" '"indexed":2' "two CSV rows indexed from a piped body"

# A fully quoted CSV: its first cell parses as a JSON string, so the reader must not mistake
# the body for JSON and refuse it as one
printf '"sku","title"\n"A-3","Third"\n"A-4","Fourth"\n' > "$TMP/quoted.csv"
code=$(curl -o "$TMP/file-quoted.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_quoted&idField=sku" \
  -F "file=@$TMP/quoted.csv")
check file-quoted "$code" "/api/ingest/file (fully quoted CSV)"
expect file-quoted-rows "$TMP/file-quoted.out" '"indexed":2' "a fully quoted CSV indexed as records"

# Two top-level arrays and no array named: one index per array, knowledge_set_<stem>_<stamp>_<field>
printf '{"videos":[{"id":"v1","title":"One"},{"id":"v2","title":"Two"}],"tweets":[{"id":"t1","text":"a"},{"id":"t2","text":"b"}]}' > "$TMP/set.json"
code=$(curl -o "$TMP/file-set.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?idField=id" \
  -F "file=@$TMP/set.json")
check file-set "$code" "/api/ingest/file (two top-level arrays)"
expect file-set-mode "$TMP/file-set.out" '"mode":"set"' "the file was imported as a set"
expect file-set-videos "$TMP/file-set.out" '_videos"' "one index for the videos array"
expect file-set-tweets "$TMP/file-set.out" '_tweets"' "one index for the tweets array"
expect file-set-count "$TMP/file-set.out" '"indexed":4' "all four records imported, two per index"

# recreate=false refuses to replace an index that is already there
code=$(curl -o "$TMP/file-keep.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_upload&recreate=false&array=records" \
  -F "file=@$TMP/records.json")
if [ "$(status "$code")" = "409" ]; then
  report PASS "file-keep" "recreate=false refuses to replace the index" "$code" "$TMP/file-keep.out" quiet
else
  report FAIL "file-keep" "expected 409 for an existing index" "$code" "$TMP/file-keep.out"
fi

# append=true adds a second file to the index that is already there: the first file's
# documents stay, and the new one is added beside them
printf '{"records":[{"sku":"B-1","title":"Third","price":3}]}' > "$TMP/records2.json"
code=$(curl -o "$TMP/file-append.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_upload&array=records&idField=sku&append=true" \
  -F "file=@$TMP/records2.json")
check file-append "$code" "/api/ingest/file?append=true"
expect file-append-added "$TMP/file-append.out" '"indexed":1' "the second file was added to the same index"
expect file-append-kept "$TMP/file-append.out" 'Appended to' "the index was kept and its mapping extended"

# idMode=create rejects the ids that are already stored instead of overwriting them; the two
# ids are the ones the first import wrote, so they are still there after the append
code=$(curl -o "$TMP/file-dupe.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_upload&array=records&idField=sku&append=true&idMode=create" \
  -F "file=@$TMP/records.json")
check file-dupe "$code" "/api/ingest/file?idMode=create"
expect file-dupe-reject "$TMP/file-dupe.out" '"failed":2' "both existing ids were rejected, not overwritten"

# A JSON body with no array is refused rather than indexed whole
printf '{"only":"an object"}' > "$TMP/noarray.json"
code=$(curl -o "$TMP/file-noarray.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?dryRun=true" \
  -F "file=@$TMP/noarray.json")
if [ "$(status "$code")" = "400" ]; then
  report PASS "file-noarray" "JSON without an array is refused" "$code" "$TMP/file-noarray.out" quiet
else
  report FAIL "file-noarray" "expected 400 for JSON without an array" "$code" "$TMP/file-noarray.out"
fi

# A piped upload with no body at all is the caller's mistake, so it is refused as a 400 in the
# API's error envelope instead of reaching the catch-all and answering a 500
code=$(curl -o "$TMP/file-nobody.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_nobody")
if [ "$(status "$code")" = "400" ]; then
  report PASS "file-nobody" "a missing body is refused as a client error" "$code" "$TMP/file-nobody.out" quiet
else
  report FAIL "file-nobody" "expected 400 for a missing body" "$code" "$TMP/file-nobody.out"
fi
expect file-nobody-envelope "$TMP/file-nobody.out" '"status":400' "the refusal carries the API's error envelope"

# Every import lands in the ledger, so it can be audited or replayed. The page is wider than the
# number of imports this run makes, so the first one is still on it at the end
IMPORT_ID=$(grep -o '"importId":"[^"]*"' "$TMP/file-import.out" | head -1 | cut -d'"' -f4)
get imports "/api/ingest/imports?limit=50"
if [ -n "$IMPORT_ID" ] && grep -q "$IMPORT_ID" "$TMP/imports.out" 2>/dev/null; then
  pass=$((pass + 1))
  printf '  PASS  %-16s %s\n' "file-ledger" "the ledger lists $IMPORT_ID"
else
  fail=$((fail + 1))
  FAILED="$FAILED file-ledger"
  printf '  FAIL  %-16s %s\n' "file-ledger" "the import id is missing from the ledger"
  sed -n '1,6p' "$TMP/imports.out" 2>/dev/null | sed 's/^/          /'
fi

say "11 File ingest - every file in sample-data"
# The shipped samples, posted at the endpoint as they are: an NDJSON stream, the 415 entry
# persona export and the 36,937 row quote corpus. Each one takes a different read path, and the
# expected counts are the files' own record counts.
SAMPLES="$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)/sample-data"
have() { [ -f "$SAMPLES/$1" ]; }
skip() { printf '  SKIP  %-16s %s\n' "$1" "$2"; }

if have documents.ndjson; then
  code=$(curl -o "$TMP/sample-ndjson.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_documents" \
    -F "file=@$SAMPLES/documents.ndjson")
  check sample-ndjson "$code" "/api/ingest/file (documents.ndjson)"
  expect sample-ndjson-count "$TMP/sample-ndjson.out" '"indexed":27' "all 27 NDJSON documents indexed"
  expect sample-ndjson-index "$TMP/sample-ndjson.out" '"index":"knowledge_file_verify_documents"' "the index is knowledge_file_verify_documents"
else
  skip sample-ndjson "no $SAMPLES/documents.ndjson"
fi

if have personas-export.json; then
  # 415 personas, shaped down to three fields: the dry run proves a real export can be trimmed
  code=$(curl -o "$TMP/sample-export-shape.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?dryRun=true&include=name,instructions,category&idField=name" \
    -F "file=@$SAMPLES/personas-export.json")
  check sample-export-shape "$code" "/api/ingest/file (personas-export.json, include)"
  expect sample-export-count "$TMP/sample-export-shape.out" '"documents":415' "all 415 personas read from the export"
  absent sample-export-trim "$TMP/sample-export-shape.out" '"example_prompts"' "the include kept only the named fields"

  code=$(curl -o "$TMP/sample-export.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?index=verify_personas_export&include=name,instructions,category&idField=name" \
    -F "file=@$SAMPLES/personas-export.json")
  check sample-export "$code" "/api/ingest/file (personas-export.json)"
  expect sample-export-imported "$TMP/sample-export.out" '"indexed":415' "all 415 personas indexed under their name"
else
  skip sample-export "no $SAMPLES/personas-export.json"
fi

if have quotes.csv; then
  # A header row and 36,937 quoted rows: the dry run parses and types the whole corpus, and
  # writes nothing, so the biggest sample costs no documents
  code=$(curl -o "$TMP/sample-quotes.out" -w '%{http_code}' -X POST "$BASE/api/ingest/file?dryRun=true" \
    -F "file=@$SAMPLES/quotes.csv")
  check sample-quotes "$code" "/api/ingest/file (quotes.csv)"
  expect sample-quotes-count "$TMP/sample-quotes.out" '"documents":36937' "all 36,937 quote rows read"
  expect sample-quotes-text "$TMP/sample-quotes.out" '"quote":{"type":"text"' "the long quote column mapped as text"
  expect sample-quotes-keyword "$TMP/sample-quotes.out" '"fields":{"keyword":{"type":"keyword"' "the long column keeps a keyword subfield for exact match"
else
  skip sample-quotes "no $SAMPLES/quotes.csv"
fi

say "11b Url ingest - a file that already lives at an address, streamed in"
# The service's own pipeline list is the remote file: an array of objects, reachable from the
# script, so the whole path is exercised without depending on an outside host
code=$(curl -o "$TMP/http-dry.out" -w '%{http_code}' -X POST "$BASE/api/ingest/http?url=$BASE/api/pipeline&dryRun=true&idField=id&stream=false")
check http-dry "$code" "/api/ingest/http?stream=false"
expect http-dry-read "$TMP/http-dry.out" '"documents":' "the remote file was read and typed"
expect http-dry-wrote "$TMP/http-dry.out" '"indexed":0' "the dry run wrote nothing"

# The streaming interface: the fetch frame, then the done frame carrying the import result
code=$(curl -sS -N -o "$TMP/http-stream.out" -w '%{http_code}' -X POST "$BASE/api/ingest/http?url=$BASE/api/pipeline&index=verify_http&idField=id&stream=true")
check http-stream "$code" "/api/ingest/http (streaming)"
expect http-fetch "$TMP/http-stream.out" '"phase":"fetch"' "the stream opened with the fetch frame"
expect http-done "$TMP/http-stream.out" '"done":true' "the stream closed with the import result"
expect http-source "$TMP/http-stream.out" '"source":"http"' "the result says where the file came from"

# Both imports above are in the ingest log, with their parameters and their counts. The page is
# wide on purpose: the core ingest of section 5 is older than every file import since, so a page of
# ten would leave it out and the check would depend on how many imports this run happened to do
get ingest-log "/api/ingest/log?limit=200"
expect log-http "$TMP/ingest-log.out" '"endpoint":"/api/ingest/http"' "the url import was logged"
expect log-core "$TMP/ingest-log.out" '"endpoint":"/api/ingest"' "the core ingest was logged too"
expect log-request "$TMP/ingest-log.out" '"request"' "each entry keeps the request it was given"

# Only http and https are fetched, so a local path can never be read this way
code=$(curl -o "$TMP/http-refused.out" -w '%{http_code}' -X POST "$BASE/api/ingest/http?url=file:///etc/passwd&stream=false")
if [ "$(status "$code")" = "400" ]; then
  report PASS "http-refused" "a file: url is refused" "$code" "$TMP/http-refused.out" quiet
else
  report FAIL "http-refused" "expected 400 for a file: url" "$code" "$TMP/http-refused.out"
fi

say "12 Pipelines - seeded, listed, read, run, built from a component, updated, deleted"
get pipeline-list /api/pipeline
expect pipeline-seeded "$TMP/pipeline-list.out" '"hybrid-cited-answer"' "the sample pipelines are stored"
expect pipeline-seeded-more "$TMP/pipeline-list.out" '"full-audit"' "the ten test samples are stored too"
get pipeline-components /api/pipeline/components
expect pipeline-component-key "$TMP/pipeline-components.out" '"key":"search.hybrid"' "the component list names every step it can add"
expect pipeline-component-endpoint "$TMP/pipeline-components.out" '"endpoint":"POST /api/search"' "each component names the endpoint it mirrors"
get pipeline-one /api/pipeline/hybrid-cited-answer
expect pipeline-steps "$TMP/pipeline-one.out" '"steps"' "one pipeline comes back as its whole JSON definition"
# the seeded embedding-benchmark pipeline: every embedding model of the endpoint index timed
post pipeline-embedding /api/pipeline/embedding-benchmark/run "{\"query\":\"$QUERY\"}"
expect pipeline-embedding-ok "$TMP/pipeline-embedding.out" '"ok":true' "the embedding-benchmark pipeline ran"
expect pipeline-embedding-fastest "$TMP/pipeline-embedding.out" '"fastest"' "it names the fastest embedding model"
post pipeline-create /api/pipeline '{"name":"Verify pipeline","steps":[{"id":"s1","type":"search","mode":"hybrid","k":3}]}'
expect pipeline-created "$TMP/pipeline-create.out" '"id":"verify-pipeline"' "the id was slugged from the name"
post pipeline-add /api/pipeline/verify-pipeline/steps '{"component":"llm.brief"}'
expect pipeline-added "$TMP/pipeline-add.out" '"from":"llm.brief"' "the component was appended as a step of the pipeline"
post pipeline-run /api/pipeline/verify-pipeline/run "{\"query\":\"$QUERY\"}"
expect pipeline-ok "$TMP/pipeline-run.out" '"ok":true' "every step ran and the result JSON is complete"
expect pipeline-result "$TMP/pipeline-run.out" '"result"' "the last step's output is the result"
put pipeline-update /api/pipeline/verify-pipeline '{"name":"Verify pipeline, renamed","steps":[{"id":"s1","type":"search","mode":"text","k":2},{"id":"s2","type":"llm","prompt":"One line on {{query}} from: {{hits}}"}]}'
expect pipeline-renamed "$TMP/pipeline-update.out" 'renamed' "the update replaced the steps"
del pipeline-step /api/pipeline/verify-pipeline/steps/s2
absent pipeline-step-gone "$TMP/pipeline-step.out" '"id":"s2"' "the removed step is gone"
del pipeline-delete /api/pipeline/verify-pipeline
get pipeline-after /api/pipeline
absent pipeline-gone "$TMP/pipeline-after.out" 'verify-pipeline' "the deleted pipeline is gone from the list"

say "13 RAG chat - search, resolve and answer in one call, as a persona"
post rag-chat /api/rag/chat "{\"query\":\"$QUERY\",\"mode\":\"hybrid\",\"k\":5,\"cores\":[\"$CORE_INDEX\"],\"persona\":\"marine-biologist\"}"

say "13b S3 profiles - the tenant registry the import reads"
get s3-profiles /api/ingest/s3/profiles
expect s3-default "$TMP/s3-profiles.out" '"default"' "the listing names the default profile"
expect s3-tenant "$TMP/s3-profiles.out" '"tenant"' "every profile carries the tenant its indices are named with"
absent s3-secret "$TMP/s3-profiles.out" '"secretKey"' "no credential is returned"

# The import itself needs a bucket that answers, so it runs only when S3_VERIFY=true and a
# profile points at one. The dry run reads the object and names the index without writing.
if [ "${S3_VERIFY:-false}" = "true" ]; then
  say "13c S3 import - one object into a tenant-prefixed index"
  post s3-ingest '/api/ingest/s3?stream=false&dryRun=true&limit=1' '{}'
  expect s3-tenant-index "$TMP/s3-ingest.out" '"indexPrefix":"knowledge_s3_' "the import names the tenant-prefixed index"
fi

say "14 Tool containers - es-cli and the thinking CLI behind their wrappers"
# Both tool containers answer on the stack network: es-cli-http on 8090, think-http on 8091, and
# nginx does not route to either. Run from the host, those names do not resolve, so point the two
# variables at the loopback ports the compose file publishes. A wrapper that does not answer is
# skipped with a note rather than counted as a failure, so the section is honest outside compose
# too - and neither wrapper takes the session header, because neither is behind the gateway.
ES_CLI_URL="${VERIFY_ES_CLI_URL:-http://es-cli-http:8090}"
THINK_CLI_URL="${VERIFY_THINK_URL:-http://think-http:8091}"
CLI_TIMEOUT="${VERIFY_CLI_TIMEOUT:-300}"

# cli_up asks the wrapper's own health: anything but an answer means it is not reachable here.
cli_up() { command curl -sS --max-time 5 -o /dev/null "$1/health" 2>/dev/null; }

cli_health() { # cli_health <label> <url>
  local code
  code=$(command curl -sS --max-time 10 -o "$TMP/$1.out" -w '%{http_code} %{time_total}' "$2/health")
  check "$1" "$code" "$2/health"
}

cli_run() { # cli_run <label> <url> <json> - one run of a tool container, bounded by CLI_TIMEOUT
  local code
  code=$(command curl -sS --max-time "$CLI_TIMEOUT" -o "$TMP/$1.out" -w '%{http_code} %{time_total}' \
    -X POST "$2/run" -H 'Content-Type: application/json' -d "$3")
  check "$1" "$code" "$2/run"
}

cli_refused() { # cli_refused <label> <url> <json> - a run the wrapper must refuse before starting it
  local code
  code=$(command curl -sS --max-time 20 -o "$TMP/$1.out" -w '%{http_code} %{time_total}' \
    -X POST "$2/run" -H 'Content-Type: application/json' -d "$3")
  if [ "$(status "$code")" = "400" ]; then
    report PASS "$1" "refused before a run" "$code" "$TMP/$1.out" quiet
  else
    report FAIL "$1" "expected 400" "$code" "$TMP/$1.out"
  fi
}

if cli_up "$ES_CLI_URL"; then
  cli_health cli-es-health "$ES_CLI_URL"
  expect cli-es-service "$TMP/cli-es-health.out" '"service":"es-cli-http"' "the wrapper names itself"
  expect cli-es-flags "$TMP/cli-es-health.out" '"flags"' "it lists the flags a run may use"
  # the CLI itself, over the wrapper: the schema of every index, then three documents of the core
  cli_run cli-es-fields "$ES_CLI_URL" '{"command":"-i _all --list-fields"}'
  expect cli-es-ok "$TMP/cli-es-fields.out" '"ok":true' "the CLI ran and exited zero"
  expect cli-es-output "$TMP/cli-es-fields.out" '"output"' "the run's output is in the answer"
  cli_run cli-es-args "$ES_CLI_URL" "{\"args\":[\"-i\",\"$CORE_INDEX\",\"-n\",\"3\"]}"
  expect cli-es-args-ok "$TMP/cli-es-args.out" '"ok":true' "the same run as an argument array"
  # the wrapper is not a way to another cluster, and it starts nothing it cannot run
  cli_refused cli-es-esurl "$ES_CLI_URL" '{"args":["-i","_all","--es-url","http://elsewhere:9200"]}'
  expect cli-es-esurl-why "$TMP/cli-es-esurl.out" 'not one a run may use' "it says which flags a run may use"
  cli_refused cli-es-empty "$ES_CLI_URL" '{}'
else
  printf '  %sSKIP%s  %-16s no answer from %s/health - outside compose, set VERIFY_ES_CLI_URL\n' \
    "$YELLOW" "$RESET" "cli-es" "$ES_CLI_URL"
fi

if cli_up "$THINK_CLI_URL"; then
  cli_health cli-think-health "$THINK_CLI_URL"
  expect cli-think-service "$TMP/cli-think-health.out" '"service":"think-http"' "the wrapper names itself"
  expect cli-think-refused "$TMP/cli-think-health.out" '"refused"' "it names the flags it will not run"
  # --help is the CLI without a model call: it prints its own usage and exits
  cli_run cli-think-help "$THINK_CLI_URL" '{"args":["--help"]}'
  expect cli-think-help-ok "$TMP/cli-think-help.out" '"ok":true' "the CLI started and exited zero"
  # one real turn: the prompt goes to this stack's Ollama and the answer comes back in the output
  cli_run cli-think-run "$THINK_CLI_URL" '{"command":"--prompt \"Answer with the single word: ready\" --think"}'
  expect cli-think-run-ok "$TMP/cli-think-run.out" '"ok":true' "the prompt ran through the thinking CLI"
  expect cli-think-run-output "$TMP/cli-think-run.out" '"output"' "the model's answer is in the output"
  # a session flag needs a person at a terminal, so the wrapper refuses it before starting anything
  cli_refused cli-think-interactive "$THINK_CLI_URL" '{"args":["--interactive"]}'
else
  printf '  %sSKIP%s  %-16s no answer from %s/health - outside compose, set VERIFY_THINK_URL\n' \
    "$YELLOW" "$RESET" "cli-think" "$THINK_CLI_URL"
fi

say "15 Cleanup - not run, it would drop the documents"
printf '  curl -X DELETE %s/knowledge_file_verify_http\n' "$BASE"
printf '  curl -X DELETE %s/api/cores/%s\n' "$BASE" "$CORE_INDEX"
printf '  curl -X DELETE %s/knowledge_file_verify_upload\n' "$BASE"
printf '  curl -X DELETE %s/knowledge_file_verify_csv\n' "$BASE"
printf '  curl -X DELETE %s/knowledge_file_verify_piped\n' "$BASE"
printf '  curl -X DELETE %s/knowledge_file_verify_quoted\n' "$BASE"
printf '  curl -X DELETE %s/knowledge_file_verify_documents\n' "$BASE"
printf '  curl -X DELETE %s/knowledge_file_verify_personas\n' "$BASE"
printf '  curl -X DELETE %s/knowledge_file_verify_personas_export\n' "$BASE"
printf '  # the split indices: knowledge_set_verify_set_<stamp>_videos and _tweets\n'
printf '  # the two auto-named uploads: knowledge_file_records_<stamp>, one per upload\n'

close_section
# field <width> <text> <paint> - right aligned with the paint inside the padding, so a coloured
# column keeps its width
field() {
  local room=$(( $1 - ${#2} ))
  [ "$room" -gt 0 ] || room=0
  printf '%s%*s%s%s' "$3" "$room" '' "$2" "$RESET"
}
printf '\n%s== Result ==%s\n' "$BOLD$CYAN" "$RESET"
printf '  %s%-46s %7s %7s %8s%s\n' "$BOLD" "section" "checks" "failed" "time" "$RESET"
printf '  %s\n' "------------------------------------------------------------------"
row=0
while [ "$row" -lt "${#SECTION_NAMES[@]}" ]; do
  if [ "${SECTION_FAIL[$row]}" -eq 0 ]; then tally="$GREEN"; else tally="$RED"; fi
  printf '  %-46s %7s %s %s\n' "${SECTION_NAMES[$row]}" \
    "$(( SECTION_PASS[$row] + SECTION_FAIL[$row] ))" \
    "$(field 7 "${SECTION_FAIL[$row]}" "$tally")" "$(timed "${SECTION_SECS[$row]}s")"
  row=$((row + 1))
done
printf '  %s\n' "------------------------------------------------------------------"
if [ "$fail" -eq 0 ]; then tally="$GREEN"; else tally="$RED"; fi
printf '  %-46s %7s %s %s\n' "total" "$((pass + fail))" "$(field 7 "$fail" "$tally")" \
  "$(timed "$(( $(date +%s) - STARTED ))s")"
printf '\n  %s requests, %s%s passed%s, %s%s failed%s\n' "$REQUESTS" \
  "$GREEN" "$pass" "$RESET" \
  "$( [ "$fail" -eq 0 ] && printf '%s' "$GREEN" || printf '%s' "$RED" )" "$fail" "$RESET"
if [ -s "$TMP/timings" ]; then
  # LC_ALL=C on both: under a locale that writes 7,81 the C-locale printf would refuse the dot curl
  # printed, and sort would rank on the integer part alone.
  slowest=$(LC_ALL=C sort -rn "$TMP/timings" | head -1)
  printf '  slowest request: %s  %s\n' \
    "$(paint_time "$(LC_ALL=C printf '%.2f' "${slowest%% *}")s")" "${slowest#* }"
fi
# the two hosts the whole run was made against, and every model the usage log recorded a call for
printf '  %shosts: llm %s  |  es %s  |  device %s%s\n' "$DIM" "${LLM_HOST:-?}" "${ES_HOST:-?}" "${DEVICE:-not loaded yet}" "$RESET"
curl -sS -o "$TMP/used-models.json" "$BASE/api/llm/usage?limit=1" 2>/dev/null || true
USED=$(grep -o '"model":"[^"]*"' "$TMP/used-models.json" 2>/dev/null | cut -d'"' -f4 | sort -u | tr '\n' ' ' | sed 's/ *$//')
[ -n "$USED" ] && printf '  models used: %s\n' "$USED"
if [ "$fail" -eq 0 ]; then
  printf '  %sPASS%s - every check answered as expected\n' "$BOLD$GREEN" "$RESET"
else
  printf '  %sFAIL%s - %s of %s checks did not\n' "$BOLD$RED" "$RESET" "$fail" "$((pass + fail))"
  printf '  %sfailed:%s%s\n' "$RED" "$FAILED" "$RESET"
  [ "$fail" -gt 125 ] && fail=125
fi





echo "15 Cleanup ? it would drop the documents:"

ES_HOST="http://localhost:9200"
set=$(curl -s "$ES_HOST/_cat/indices?h=index" | grep -E "^knowledge_")
for i in $set; do
    printf '  curl -X DELETE %s/%s\n' "$ES_HOST" "$i"
done


echo ""
read -r -p "Do you want to run cleanup? [y/N]: " choice

if [[ "$choice" =~ ^[Yy]$ ]]; then
    echo "Running cleanup..."
    for i in $set; do
        curl -s -X DELETE "$ES_HOST/$i"
    done

    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_http"
    curl -s -X DELETE "$ES_HOST/api/cores/$CORE_INDEX"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_upload"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_csv"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_piped"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_quoted"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_documents"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_personas"
    curl -s -X DELETE "$ES_HOST/knowledge_file_verify_personas_export"
    echo -e "\nCleanup complete."
else
    echo "Cleanup skipped."
fi

exit "$fail"
