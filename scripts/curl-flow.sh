#!/usr/bin/env bash
# The full login as curl, then the API stack with real test data: Keycloak's own form, the callback
# that answers it, the session key it issues, and every call after that made through the nginx edge
# with the key - the API, the custom tools, Ollama's OpenAI surface, the session administration and
# the audit trail, ending in a logout and the same anonymous answer the run started with.
#
#   ./start.sh --auth --build           # the stack with the session gateway on
#   scripts/keycloak-seed.sh            # the realm, the client, the role and the test user
#   scripts/curl-flow.sh                # https://localhost, the seeded test user
#
#   scripts/curl-flow.sh https://my-host
#   KC_USER=other.user KC_USER_PASSWORD=secret scripts/curl-flow.sh
#   FLOW_QUERY="marine microplastics" scripts/curl-flow.sh
#   FLOW_KEEP=1 scripts/curl-flow.sh    # keep the test index instead of dropping it
#
# Without a session every /api call answers 401, and /api/session/status answers
#   {"enabled":true,"authenticated":false,"login":"/api/session/login","reason":"Not logged in"}
# which is what the first block prints. The rest of the run turns that into a logged-in one.
#
# Nothing here is a browser. The login form Keycloak renders is read, its action URL taken, the
# credentials posted to it, and the redirect that comes back followed to the app's callback - the
# same four requests a person's browser makes, with a cookie jar standing in for the browser. The
# key the callback sets is then carried as a bearer token, so the writes need no CSRF token; the one
# write made with the cookie instead sends the CSRF token, and the same write without it is shown
# being refused, so both paths are exercised.
set -u

BASE="${1:-https://localhost}"
BASE="${BASE%/}"
KEYCLOAK="${KEYCLOAK_URL:-http://localhost:8081}"
REALM="${KC_REALM:-tactical}"
CLIENT="${KC_CLIENT:-tactical-api}"
SECRET="${KC_CLIENT_SECRET:-tactical-api-secret}"
USERNAME="${KC_USER:-test.user}"
PASSWORD="${KC_USER_PASSWORD:-test1234}"
CORE="${FLOW_CORE:-curl_flow}"
QUERY="${FLOW_QUERY:-microplastics in the marine food web}"
INDEX="knowledge_file_$CORE"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
JAR="$TMP/cookies.txt"

# -k: the stack's certificate is self-signed, and this script is for a local stack
CURL="curl -sS -k"

say() { printf '\n== %s ==\n' "$*"; }
did() { printf '  %-28s %s\n' "$1" "$2"; }
# the answer on one line, cut where it stops being readable
digest() { tr -d '\r\n' < "$1" 2>/dev/null | tr -s ' ' | cut -c1-150; }
# one /api call as the session: the key as a bearer token, the answer kept under its label
api() { # api <label> <method> <path> [json]
  local label="$1" method="$2" path="$3" body="${4:-}" code
  if [ -n "$body" ]; then
    code=$($CURL -o "$TMP/$label.json" -w '%{http_code}' -X "$method" "$BASE$path" \
      -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' -d "$body")
  else
    code=$($CURL -o "$TMP/$label.json" -w '%{http_code}' -X "$method" "$BASE$path" \
      -H "Authorization: Bearer $KEY")
  fi
  did "$label" "HTTP $code  $(digest "$TMP/$label.json")"
}

say "1  Before the login: what the edge answers without a session"
CODE=$($CURL -o "$TMP/anon.json" -w '%{http_code}' "$BASE/api/session/status")
did "GET /api/session/status" "HTTP $CODE"
cat "$TMP/anon.json"; printf '\n'
CODE=$($CURL -o "$TMP/anon-cores.json" -w '%{http_code}' "$BASE/api/cores")
did "GET /api/cores" "HTTP $CODE (401 expected)"

say "2  Keycloak on its own: the realm, the client and the test user"
CODE=$($CURL -o "$TMP/discovery.json" -w '%{http_code}' \
  "$KEYCLOAK/realms/$REALM/.well-known/openid-configuration")
did "discovery" "HTTP $CODE"
$CURL -o "$TMP/token.json" -X POST "$KEYCLOAK/realms/$REALM/protocol/openid-connect/token" \
  -d grant_type=password -d "client_id=$CLIENT" -d "client_secret=$SECRET" \
  -d "username=$USERNAME" -d "password=$PASSWORD"
ACCESS=$(grep -o '"access_token":"[^"]*"' "$TMP/token.json" | head -1 | cut -d'"' -f4)
if [ -z "$ACCESS" ]; then
  did "password grant" "no access_token: run scripts/keycloak-seed.sh, then try again"
  digest "$TMP/token.json"; printf '\n'
  exit 1
fi
did "password grant" "a Keycloak token for $USERNAME (not the app's session)"

say "3  The login, in the four requests a browser makes"
# scripts/session.sh is those four requests in the form every other script sources, so the flow is
# written once. SESSION_JAR keeps the cookie where this run can use it for the CSRF write below.
. "$(dirname "$0")/session.sh"
SESSION_VERBOSE=1
SESSION_JAR="$JAR"
if ! session_login "$BASE"; then
  exit 1
fi
KEY="$SESSION_KEY"
did "the session key" "${KEY:0:12}... (kept in the jar, sent as a bearer token below)"

say "4  The session itself"
CODE=$($CURL -o "$TMP/status.json" -w '%{http_code}' -H "Authorization: Bearer $KEY" \
  "$BASE/api/session/status")
did "GET /api/session/status" "HTTP $CODE"
cat "$TMP/status.json"; printf '\n'
CSRF=$(grep -o '"csrf":"[^"]*"' "$TMP/status.json" | head -1 | cut -d'"' -f4)
if [ -z "$CSRF" ]; then
  did "csrf" "none in the answer: the cookie path below will be refused"
fi

say "5  The API stack, with the session"
api health GET /api/health
api cores GET /api/cores
api models GET /api/models
api telemetry GET "/api/telemetry?limit=2"
api llm-endpoints GET /api/llm/endpoints

say "6  Test data: one small file in, then read back"
cat > "$TMP/docs.ndjson" <<'EOF'
{"id":"curl-1","title":"Microplastics in the North Sea","body":"Surface samples from twelve stations carried 0.4 to 1.9 particles per cubic metre, mostly polyester fibres."}
{"id":"curl-2","title":"Filter feeders and particle uptake","body":"Mussels and lugworms take up microplastic directly; body burdens follow the concentration of the sediment they feed in."}
{"id":"curl-3","title":"Monitoring design","body":"A monitoring plan needs a fixed station set, a repeat interval of one season, and a blank corrected laboratory protocol."}
EOF

# The same write twice: once with the cookie and its CSRF token, once with the cookie alone
CODE=$($CURL -o "$TMP/nocsrf.json" -w '%{http_code}' -X POST \
  "$BASE/api/ingest/file?index=$CORE&dryRun=true" -b "$JAR" -F "file=@$TMP/docs.ndjson")
did "the cookie, no CSRF" "HTTP $CODE (401 expected)"
CODE=$($CURL -o "$TMP/ingest.json" -w '%{http_code}' -X POST \
  "$BASE/api/ingest/file?index=$CORE&idField=id" -b "$JAR" -H "X-CSRF-Token: $CSRF" \
  -F "file=@$TMP/docs.ndjson")
did "POST /api/ingest/file (cookie)" "HTTP $CODE  $(digest "$TMP/ingest.json")"

api search POST /api/search "{\"query\":\"$QUERY\",\"mode\":\"text\",\"k\":3}"
api tag-counts POST /api/search/tags "{\"cores\":[\"$INDEX\"]}"
api export GET "/api/export/cores/$CORE?format=ndjson&limit=2"
api report GET /api/reports/overview

say "7  The custom tools, on the session that was just made"
api tools-health POST /api/tools/service-health/run '{}'
api tools-telemetry POST /api/tools/recent-telemetry/run '{"args":{"limit":2}}'
api tools-es-cli POST /api/tools/es-cli/run '{"args":{"args":"-i _all --list-fields"}}'

say "8  Ollama through the same edge, with the same key"
CODE=$($CURL -o "$TMP/v1-models.json" -w '%{http_code}' -H "Authorization: Bearer $KEY" \
  "$BASE/v1/models")
did "GET /v1/models" "HTTP $CODE  $(digest "$TMP/v1-models.json")"
MODEL=$(grep -o '"id":"[^"]*"' "$TMP/v1-models.json" | head -1 | cut -d'"' -f4)
if [ -n "$MODEL" ]; then
  CODE=$($CURL -o "$TMP/v1-chat.json" -w '%{http_code}' -X POST "$BASE/v1/chat/completions" \
    -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
    -d "{\"model\":\"$MODEL\",\"messages\":[{\"role\":\"user\",\"content\":\"Answer with the single word: ready\"}],\"stream\":false}")
  did "POST /v1/chat/completions" "HTTP $CODE with $MODEL  $(digest "$TMP/v1-chat.json")"
else
  did "POST /v1/chat/completions" "skipped: no model pulled yet"
  did "pull one with" "./start.sh --up, then docker compose -f docker/docker-compose.yml exec ollama ollama pull llama3"
fi

say "9  Who is logged in, and the trail of how they got there"
api sessions GET /api/session/sessions
api audit GET "/api/session/audit?limit=10"

say "10  A new key, and the retired one stops resolving"
CODE=$($CURL -o "$TMP/rotate.json" -w '%{http_code}' -X POST "$BASE/api/session/key/rotate" \
  -H "Authorization: Bearer $KEY")
NEW=$(grep -o '"key":"[^"]*"' "$TMP/rotate.json" | head -1 | cut -d'"' -f4)
did "POST /api/session/key/rotate" "HTTP $CODE"
if [ -z "$NEW" ]; then
  did "the new key" "none in the answer: $(digest "$TMP/rotate.json")"
else
  did "the new key" "${NEW:0:12}..."
  CODE=$($CURL -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $KEY" "$BASE/api/cores")
  did "the retired key" "HTTP $CODE (401 expected)"
  KEY="$NEW"
  CODE=$($CURL -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $KEY" "$BASE/api/cores")
  did "the new key" "HTTP $CODE (200 expected)"
fi

say "11  Cleanup and logout"
if [ "${FLOW_KEEP:-false}" = "true" ]; then
  did "the test index" "$INDEX kept (FLOW_KEEP=true)"
else
  CODE=$($CURL -o /dev/null -w '%{http_code}' -X DELETE "$BASE/$INDEX" \
    -H "Authorization: Bearer $KEY")
  did "DELETE $INDEX" "HTTP $CODE"
fi
CODE=$($CURL -o "$TMP/logout.json" -w '%{http_code}' -X POST "$BASE/api/session/logout" \
  -H "Authorization: Bearer $KEY")
did "POST /api/session/logout" "HTTP $CODE  $(digest "$TMP/logout.json")"
CODE=$($CURL -o "$TMP/after.json" -w '%{http_code}' -H "Authorization: Bearer $KEY" \
  "$BASE/api/session/status")
did "GET /api/session/status" "HTTP $CODE"
cat "$TMP/after.json"; printf '\n'

printf '\nThe whole flow ran: login, session, the stack, the tools, the trail and the logout.\n'
printf 'The key is only ever shown once, by the callback and by a rotation, and only its digest is stored.\n'
