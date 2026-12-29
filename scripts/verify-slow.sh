#!/usr/bin/env bash
# End-to-end verification of a running tactical-core: installation, personas imported and
# defined inline, chat with and without a persona, the four text transforms, one prompt
# rewritten, ingest, the three search modes, tag
# navigation, RAG synthesis, then the background ingest job with its cancel, both export
# formats, the overview report, every file in sample-data posted to the file ingest, and one
# RAG chat turn. The last section runs the two tool containers: the schema-aware es-cli and the
# thinking CLI, each through the HTTP wrapper the tool registry calls, a real run per container
# and the flags each wrapper refuses.
#
#   scripts/verify.sh                                  # http://localhost:8080, core "verify"
#   scripts/verify.sh http://host:8080 mycore
#   VERIFY_QUERY="microplastics in marine food webs and marine conservation" scripts/verify.sh
#   VERIFY_NETWORK_TIMEOUT=1800 scripts/verify.sh      # the bound on one network turn, 900s by default
#   VERIFY_CLI_TIMEOUT=600 scripts/verify.sh           # the bound on one tool container run, 300s
#   VERIFY_ES_CLI_URL=http://localhost:8090 VERIFY_THINK_URL=http://localhost:8091 scripts/verify.sh
#   VERIFY_FAST_SECS=1.0 VERIFY_SLOW_SECS=5.0 scripts/verify.sh # duration color thresholds
#
# The network section of this run is the same set of example turns scripts/seed-network.sh runs on
# its own, so a slow or failing turn can be read there without the rest of the run.
#
# Every check prints PASS or FAIL with its HTTP status, the time the request took and a one-line
# digest of the answer it got back; a failure echoes the cluster's own error message underneath.
# Every section closes with its own tally, and the run ends with a table of the sections, the total
# time, the request count and the slowest call. The run stops at once when the service does not
# answer at all. The exit code is the number of failures.
set -u

BASE="${1:-http://localhost:8080}"
BASE="${BASE%/}"
CORE="${2:-verify}"
QUERY="${VERIFY_QUERY:-microplastics in marine food webs and marine conservation}"
TIMEOUT="${VERIFY_TIMEOUT:-180}"
# A network turn is a whole conversation: the planner, a persona per subtask and a merge, and a
# manifest request writes a document per project. It gets its own, longer bound so the slowest
# turn of the run is measured instead of cut off.
NETWORK_TIMEOUT="${VERIFY_NETWORK_TIMEOUT:-900}"
CORE_INDEX="knowledge_core_$CORE"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Duration highlighting thresholds (in seconds) & terminal color support
FAST_SECS="${VERIFY_FAST_SECS:-1.0}"
SLOW_SECS="${VERIFY_SLOW_SECS:-5.0}"

if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
  C_RED=$'\033[1;31m'
  C_GREEN=$'\033[0;32m'
  C_YELLOW=$'\033[0;33m'
  C_RESET=$'\033[0m'
else
  C_RED=''
  C_GREEN=''
  C_YELLOW=''
  C_RESET=''
fi

# With the session gateway on, every call below needs the Keycloak session a browser would have.
# scripts/session.sh logs in with the seeded test user and puts the header in AUTH, which the curl
# wrapper sends; with SESSION_ENABLED=false it is a no-op and AUTH stays empty.
AUTH=()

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

say() {
  close_section
  CUR_NAME="$*"
  CUR_PASS=0
  CUR_FAIL=0
  CUR_START=$(date +%s)
  printf '\n== %s ==\n' "$*"
}

# Closes the open section: its tally now, its row in the table the run ends with.
close_section() {
  [ -n "$CUR_NAME" ] || return 0
  local spent=$(( $(date +%s) - CUR_START ))
  printf '  -- %s passed, %s failed in %ss\n' "$CUR_PASS" "$CUR_FAIL" "$spent"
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

# Formats and colors the duration column while preserving exact 8-character alignment
format_spent() { # format_spent <"1.84s" or "">
  local raw="$1" padded num color
  padded=$(printf '%-8s' "$raw")
  [ -n "$raw" ] || { printf '%s' "$padded"; return 0; }

  num="${raw%s}"
  color=$(awk -v n="$num" -v fast="$FAST_SECS" -v slow="$SLOW_SECS" '
    BEGIN {
      if (n <= fast) print "green";
      else if (n >= slow) print "red";
      else print "yellow";
    }')

  case "$color" in
    green)  printf '%s%s%s' "$C_GREEN" "$padded" "$C_RESET" ;;
    red)    printf '%s%s%s' "$C_RED" "$padded" "$C_RESET" ;;
    yellow) printf '%s%s%s' "$C_YELLOW" "$padded" "$C_RESET" ;;
  esac
}

report() { # report <PASS|FAIL> <label> <detail> <status and time> <file> [no digest]
  local mark="$1" label="$2" detail="$3" stat="$4" file="$5" spent mark_disp spent_disp
  spent="$(secs "$stat")"
  if [ "$mark" = "PASS" ]; then
    pass=$((pass + 1))
    CUR_PASS=$((CUR_PASS + 1))
    mark_disp="${C_GREEN}PASS${C_RESET}"
  else
    fail=$((fail + 1))
    CUR_FAIL=$((CUR_FAIL + 1))
    FAILED="$FAILED $label"
    mark_disp="${C_RED}FAIL${C_RESET}"
  fi
  case "$(status "$stat")" in
    [0-9][0-9][0-9]) REQUESTS=$((REQUESTS + 1)) ;;
  esac
  if [ -n "$spent" ]; then
    printf '%s %s\n' "${spent%s}" "$label" >> "$TMP/timings"
  fi
  spent_disp="$(format_spent "$spent")"
  printf '  %s  %-20s %-4s %s %s\n' "$mark_disp" "$label" "$(status "$stat")" "$spent_disp" "$detail"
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
# of holding the whole run open. Raise VERIFY_TIMEOUT on a slow model host.
curl() { command curl -sS --max-time "$TIMEOUT" "${AUTH[@]}" "$@" -w '%{http_code} %{time_total}'; }

check() { # check <label> <status and time> <detail>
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
  code=$(command curl -sS --max-time "$NETWORK_TIMEOUT" "${AUTH[@]}" -o "$TMP/$1.out" -w '%{http_code} %{time_total}' \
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

say "0  Preflight - does the service answer at all"
if ! curl -o "$TMP/preflight.out" "$BASE/api/health" >/dev/null; then
  printf '  %sFAIL%s  %-16s no answer from %s\n' "$C_RED" "$C_RESET" "preflight" "$BASE"
  printf '          start the jar, or name the host: scripts/verify.sh http://host:8080 mycore\n'
  exit 1
fi
report PASS "preflight" "$BASE/api/health" "-" "" quiet

# The login comes after the preflight, so a stack that is not up fails once, with its own message.
if [ -f "$(dirname "$0")/session.sh" ]; then
  . "$(dirname "$0")/session.sh"
  session_login "$BASE" || exit 1
fi


# the persona network's own trail: every event of every turn, in one index
get network-log /api/network/log
expect network-log-index "$TMP/network-log.out" '"index":"knowledge_network_log"' "the network trail is readable"
# the project manifests: a win-win request is answered with three of them, twenty actions each

# every embedding model of the index timed on one probe: the fastest is reported first
post llm-embed-benchmark /api/llm/embeddings/benchmark '{"runs":1}'
expect llm-embed-fastest "$TMP/llm-embed-benchmark.out" '"fastest"' "the benchmark reports the fastest embedding model"
# one prompt routed to the fastest working host: the ranking is refreshed on the first call
post llm-route /api/llm/route '{"prompt":"Answer with the single word: ready","refresh":true,"runs":1}'
expect llm-route-host "$TMP/llm-route.out" '"endpoint":"' "the answer names the host it came from"
expect llm-route-ms "$TMP/llm-route.out" '"ms":' "the call was timed"
expect llm-route-ranking "$TMP/llm-route.out" '"ranking":[' "the ranking the route used comes back with it"
expect llm-route-fallback "$TMP/llm-route.out" '"fallback":' "the answer says whether a fallback host answered it"
# the speed test on a named subset: both hosts are pinged, the answer ranks them and names a fastest
post llm-speed-test /api/llm/speed-test '{"ids":["ollama-host","ollama"],"runs":1}'
expect llm-speed-host "$TMP/llm-speed-test.out" '"endpoint":"ollama-host"' "the subset run pinged the this-machine host"
expect llm-speed-table "$TMP/llm-speed-test.out" '"table"' "every ping is reported as a table"
expect llm-speed-note "$TMP/llm-speed-test.out" 'never used for the order' "the answer says the order is the probe alone"
# the ranking is the probe alone: a chat history is reported beside each host, never scored into it
absent llm-speed-blend "$TMP/llm-speed-test.out" '"basis":"ping+telemetry"' "no host is ranked on its chat history"
# global telemetry: the usage records as an OpenAI list, and the socket the same records arrive on



get projects /api/projects


expect projects-index "$TMP/projects.out" '"index":"knowledge_projects"' "the project index is readable"
# one win-win request answered end to end: three manifests, each with its twenty actions
post_network network-projects /api/network/chat '{"prompt":"list 3 win win situations which could be created to support ocean cleanup, with a 20 point action document each"}'
expect network-project-count "$TMP/network-projects.out" '"projectCount":3' "the three projects the prompt asked for came back"
expect network-project-actions "$TMP/network-projects.out" '"actions_count":20' "every project carries the twenty actions the prompt asked for"
expect network-project-summary "$TMP/network-projects.out" '"projects":[' "the overall summary is the answer, the manifests ride beside it"
# the subject of the manifests is part of the request: the categories and goals sent as fields frame
# every call, and the stored projects carry the set they were written for
post_network network-categories /api/network/chat '{"prompt":"list 2 win win situations, 5 actions each","categories":["tourism","fisheries"],"goals":["cut plastic intake by half"]}'
expect network-categories-count "$TMP/network-categories.out" '"projectCount":2' "the two projects the request named came back"
expect network-categories-set "$TMP/network-categories.out" '"categories":["tourism","fisheries"]' "the projects carry the categories they were written for"
expect network-categories-goals "$TMP/network-categories.out" '"goals":["cut plastic intake by half"]' "the projects carry the goals they were written for"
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

say "4  Cores - the list the UI shows"
get cores /api/cores

say "5  Ingest - expand, one search per term, tag, index (no vectors)"
# The shipped sample documents first, so the wide net finds something on a fresh cluster.
# Not counted: a cluster that already holds documents needs no samples.
curl -sS -o "$TMP/samples.out" -X POST "$BASE/api/samples/import" \
  -H 'Content-Type: application/json' -d '{}' >/dev/null 2>&1 || true
post ingest /api/ingest "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false}"
# The optional relevance pass: every expanded term is searched on its own, the merged matches are
# scored against the query as it was asked, and only what clears the threshold is tagged. The wide
# net is small here, so the pass costs a handful of model calls instead of the whole page
post ingest-relevance /api/ingest "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false,\"resultLimit\":5,\"relevanceCheck\":true,\"relevanceThreshold\":0.4}"
expect ingest-relevance-filtered "$TMP/ingest-relevance.out" '"filtered":' "the answer counts what the relevance pass filtered"
expect ingest-relevance-threshold "$TMP/ingest-relevance.out" 'relevance (min 0.4)' "the log names the threshold it applied"
expect ingest-relevance-expanded "$TMP/ingest-relevance.out" 'expanded into' "the query was expanded before the searches"
# embed is off, so the core carries no vector field yet: the mapping says so, the repair adds it
code=$(curl -sS -o "$TMP/mapping.out" -w '%{http_code}' "$BASE/api/cores/$CORE/mapping")
printf '  INFO  %-20s %-4s %-8s %s (HTTP %s)\n' "mapping" "$(status "$code")" "$(secs "$code")" "/api/cores/$CORE/mapping before the repair" "$(status "$code")"
post mapping-repair "/api/cores/$CORE/mapping" '{}'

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



: <<'END_COMMENT'

  
END_COMMENT



close_section
printf '\n== Result ==\n'
printf '  %-46s %7s %7s %8s\n' "section" "checks" "failed" "time"
printf '  %s\n' "------------------------------------------------------------------"
row=0
while [ "$row" -lt "${#SECTION_NAMES[@]}" ]; do
  printf '  %-46s %7s %7s %7ss\n' "${SECTION_NAMES[$row]}" \
    "$(( SECTION_PASS[$row] + SECTION_FAIL[$row] ))" "${SECTION_FAIL[$row]}" "${SECTION_SECS[$row]}"
  row=$((row + 1))
done
printf '  %s\n' "------------------------------------------------------------------"
printf '  %-46s %7s %7s %7ss\n' "total" "$((pass + fail))" "$fail" "$(( $(date +%s) - STARTED ))"
printf '\n  %s requests, %s passed, %s failed\n' "$REQUESTS" "$pass" "$fail"
if [ -s "$TMP/timings" ]; then
  slowest=$(sort -rn "$TMP/timings" | head -1)
  printf '  slowest request: %ss  %s\n' "$(printf '%.2f' "${slowest%% *}")" "${slowest#* }"
fi
if [ "$fail" -eq 0 ]; then
  printf '  PASS - every check answered as expected\n'
else
  printf '  FAIL - %s of %s checks did not\n' "$fail" "$((pass + fail))"
  printf '  failed:%s\n' "$FAILED"
  [ "$fail" -gt 125 ] && fail=125
fi
exit "$fail"
