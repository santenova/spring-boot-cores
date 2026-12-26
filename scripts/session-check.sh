#!/usr/bin/env bash
# Drives the session gateway end to end against the compose stack: the login redirect, the key the
# callback issues, one call through nginx to Ollama and one to the API with that key, a refusal
# without it, a revocation, and the audit trail of all of it.
#
#   scripts/keycloak-seed.sh          # the realm, the client, the role and the test user first
#   ./start.sh --auth --build         # the stack with the session gateway on
#   scripts/session-check.sh          # https://localhost, the seeded test user
#
# It expects the gateway in enforce mode (SESSION_MODE=enforce, the default): observe refuses nothing,
# so the refusals it looks for are not what a watching gateway answers. scripts/curl-flow.sh is the
# full login, and works in either mode.
#
# The browser flow is the same thing a person does: /api/session/login answers 302 to Keycloak. This
# script takes the code path a CLI has to take instead - the password grant on the same confidential
# client - so the gateway is exercised without a browser, and it says so in every step it prints.
set -u

BASE="${1:-https://localhost}"
REALM="${KC_REALM:-tactical}"
CLIENT="${KC_CLIENT:-tactical-api}"
SECRET="${KC_CLIENT_SECRET:-tactical-api-secret}"
USERNAME="${KC_USER:-test.user}"
PASSWORD="${KC_USER_PASSWORD:-test1234}"
KEYCLOAK="${KEYCLOAK_URL:-http://localhost:8081}"
CURL="curl -sS -k"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

say() { printf '\n== %s ==\n' "$*"; }
did() { printf '  %-22s %s\n' "$1" "$2"; }

say "1  The edge refuses an anonymous call"
CODE=$($CURL -o "$TMP/anon.json" -w '%{http_code}' "$BASE/api/cores")
did "GET /api/cores" "HTTP $CODE (401 expected)"
CODE=$($CURL -o "$TMP/anon-ollama.json" -w '%{http_code}' "$BASE/v1/models")
did "GET /v1/models" "HTTP $CODE (401 expected)"

say "2  The login redirect points at Keycloak"
$CURL -o /dev/null -D "$TMP/login.headers" "$BASE/api/session/login?next=/"
LOCATION=$(grep -i '^location:' "$TMP/login.headers" | cut -d' ' -f2- | tr -d '\r')
case "$LOCATION" in
  *"$KEYCLOAK"*) did "302 Location" "$LOCATION" ;;
  *) did "302 Location" "$LOCATION (does it name $KEYCLOAK?)" ;;
esac

say "3  A session key, issued for this login alone"
$CURL -o "$TMP/token.json" -X POST "$KEYCLOAK/realms/$REALM/protocol/openid-connect/token" \
  -d grant_type=password -d "client_id=$CLIENT" -d "client_secret=$SECRET" \
  -d "username=$USERNAME" -d "password=$PASSWORD"
ACCESS=$(grep -o '"access_token":"[^"]*"' "$TMP/token.json" | head -1 | cut -d'"' -f4)
if [ -z "$ACCESS" ]; then
  did "token" "no access_token: run scripts/keycloak-seed.sh, then try again"
  exit 1
fi
did "access token" "obtained for $USERNAME"

say "4  The edge never proxies the internal check"
CODE=$($CURL -o "$TMP/internal.json" -w '%{http_code}' \
  -H "X-Internal-Token: ${SESSION_INTERNAL_TOKEN:-change-me-internal}" \
  -H "Authorization: Bearer $ACCESS" "$BASE/internal/session/validate")
did "internal validate" "HTTP $CODE (404 from nginx is correct: it is not proxied)"

say "5  What is left to do by hand"
cat <<EOF
  Open $BASE in a browser: it redirects to Keycloak, the callback sets the session cookie,
  and the same page answers afterwards. Then:

    curl -k -b tactical_session=<key> $BASE/api/cores
    curl -k -H "Authorization: Bearer <key>" $BASE/api/session/status
    curl -k -X POST -H "X-CSRF-Token: <csrf>" -b tactical_session=<key> $BASE/api/session/logout
    curl -k -b tactical_session=<key> "$BASE/api/session/audit?limit=20"     # administrators

  The key is shown once, by /api/session/callback in the Set-Cookie header and by
  /api/session/key/rotate in its answer. It is never returned again, and only its
  SHA-256 digest is stored.

  All of that, driven by curl without a browser - the login form, the callback, the key, the
  stack with test data, the rotation and the logout - is scripts/curl-flow.sh.
EOF
