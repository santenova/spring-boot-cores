#!/usr/bin/env bash
# Seeds the persona network with the example use cases of POST /api/network/chat, one turn each,
# then reads the trail and the state back. Every call is a real turn through the planner, a persona
# per subtask and the merge, so a run leaves knowledge_network_log, knowledge_network_turns and
# knowledge_network_state populated - and the dashboard's network panel has something to show.
#
#   scripts/seed-network.sh                             # http://localhost:8080
#   scripts/seed-network.sh http://host:8080
#   SEED_NETWORK_TIMEOUT=1800 scripts/seed-network.sh   # the bound on one turn, 900s by default
#   SEED_ONLY=projects scripts/seed-network.sh          # one example, by name
#
# The examples, in the order they run:
#   plain       one question, the shortest path through the network
#   documents   a question the cores can answer, so a persona cites a document instead of repeating it
#   tool        a tool bound to a single subtask, which runs for that step only
#   pinned      the same question pinned to one host of the endpoint index
#   projects    a win-win request: three manifests, twenty actions each
#   categories  the same request with the categories and goals sent as fields
#   followup    a second turn on the conversation the first one opened
#
# A turn is slow by design - a manifest request writes a document per project - so each one is
# bounded by SEED_NETWORK_TIMEOUT and reported on its own. The exit code is the number of turns
# that failed.
set -u

BASE="${1:-${NETWORK_BASE_URL:-http://localhost:8080}}"
BASE="${BASE%/}"
TIMEOUT="${SEED_NETWORK_TIMEOUT:-900}"
ONLY="${SEED_ONLY:-}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# With the session gateway on, every call below needs the Keycloak session a browser would have:
# scripts/session.sh logs in with the seeded test user and puts the header in AUTH, which the curl
# wrapper sends. With SESSION_ENABLED=false it is a no-op and AUTH stays empty.
AUTH=()
if [ -f "$(dirname "$0")/session.sh" ]; then
  . "$(dirname "$0")/session.sh"
  session_login "$BASE" || exit 1
fi

pass=0
fail=0
FAILED=""
CONVERSATION=""

say() { printf '\n== %s ==\n' "$*"; }

digest() { # digest <file> - the answer on one line, cut where it stops being readable
  [ -s "$1" ] || return 0
  tr -d '\r\n' < "$1" | tr -s ' ' | cut -c1-160
}

# One turn: the body posted to /api/network/chat, its status and time printed, then the fields the
# example is meant to demonstrate checked in the answer.
turn() { # turn <name> <what it shows> <json> <field pattern>...
  local name="$1" what="$2" body="$3"
  shift 3
  if [ -n "$ONLY" ] && [ "$ONLY" != "$name" ]; then
    return 0
  fi
  printf '\n-- %s: %s\n' "$name" "$what"
  local code
  code=$(command curl -sS --max-time "$TIMEOUT" "${AUTH[@]}" -o "$TMP/$name.out" \
    -w '%{http_code} %{time_total}' -X POST "$BASE/api/network/chat" \
    -H 'Content-Type: application/json' -d "$body")
  local status="${code%% *}" spent="${code#* }"
  if [ "$status" != "200" ]; then
    fail=$((fail + 1))
    FAILED="$FAILED $name"
    printf '  FAIL  %-10s HTTP %s after %ss\n' "$name" "$status" "$spent"
    sed -n '1,6p' "$TMP/$name.out" 2>/dev/null | cut -c1-400 | sed 's/^/          /'
    return 0
  fi
  pass=$((pass + 1))
  printf '  PASS  %-10s HTTP %s in %ss\n' "$name" "$status" "$spent"
  printf '        %s\n' "$(digest "$TMP/$name.out")"
  local pattern
  for pattern in "$@"; do
    if grep -q -- "$pattern" "$TMP/$name.out" 2>/dev/null; then
      printf '        ok    %s\n' "$pattern"
    else
      fail=$((fail + 1))
      FAILED="$FAILED $name"
      printf '        miss  %s\n' "$pattern"
    fi
  done
  # the conversation of the first turn is the thread the follow-up continues
  if [ -z "$CONVERSATION" ]; then
    CONVERSATION=$(grep -o '"conversation":"[^"]*"' "$TMP/$name.out" | head -1 | cut -d'"' -f4)
  fi
}

say "Seeding the network at $BASE (one turn per example, up to ${TIMEOUT}s each)"

turn plain "one question, the shortest path through the network" \
  '{"prompt":"In two sentences: what does a knowledge core hold, and what makes a hybrid search better than a keyword one?"}' \
  '"object":"network.turn"' '"answer":"' '"endpoint":"' '"tookMs":'

turn documents "a question the cores answer, so a persona cites a document" \
  '{"prompt":"Which marine species take up microplastics fastest, and what evidence do the cores hold for it?"}' \
  '"object":"network.turn"' '"name":"documents"' '"plan":'

turn tool "a tool bound to one subtask, run for that step only" \
  '{"prompt":"Which cores does this service hold, and which models does it serve?","tools":[{"subtask":"t1","tool":"service-health","args":{}}]}' \
  '"tools":' '"tool":"service-health"'

turn pinned "the same question pinned to one host of the index" \
  '{"prompt":"Summarise in one sentence what the network does with a request.","endpoint":"ollama-host"}' \
  '"endpoint":"ollama-host"'

turn projects "a win-win request: three manifests, twenty actions each" \
  '{"prompt":"list 3 win win situations which could be created to support ocean cleanup, with a 20 point action document each"}' \
  '"projectCount":3' '"actions_count":20' '"projects":'

turn categories "the same request with the categories and goals sent as fields" \
  '{"prompt":"list 2 win win situations, 5 actions each","categories":["tourism","fisheries"],"goals":["cut plastic intake by half"]}' \
  '"projectCount":2' '"categories":' '"goals":'

if [ -n "$CONVERSATION" ] && { [ -z "$ONLY" ] || [ "$ONLY" = "followup" ]; }; then
  turn followup "a second turn on the conversation the first one opened" \
    "{\"conversation\":\"$CONVERSATION\",\"prompt\":\"Of everything you just said, which point would you test first, and how?\"}" \
    '"object":"network.turn"' '"conversation":"'"$CONVERSATION"'"' '"previouslyProcessed":true'
fi

say "Reading the trail back"

get() { # get <path> - printed in full, so the shape of the trail is visible
  printf '\nGET %s\n' "$1"
  command curl -sS --max-time 60 "${AUTH[@]}" "$BASE$1" | cut -c1-600
  printf '\n'
}

get "/api/network/log?limit=5"
if [ -n "$CONVERSATION" ]; then
  get "/api/network/state/$CONVERSATION"
fi
get "/api/projects?limit=3"

printf '\n== Result ==\n'
printf '  %s turns passed, %s checks failed\n' "$pass" "$fail"
if [ -n "$CONVERSATION" ]; then
  printf '  conversation: %s\n' "$CONVERSATION"
  printf '  state:        %s/api/network/state/%s\n' "$BASE" "$CONVERSATION"
fi
printf '  trail:        %s/api/network/log?limit=20\n' "$BASE"
if [ "$fail" -gt 0 ]; then
  printf '  failed:%s\n' "$FAILED"
fi
[ "$fail" -gt 125 ] && fail=125
exit "$fail"
