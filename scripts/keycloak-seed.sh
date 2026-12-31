#!/usr/bin/env bash
# Creates the test set the stack's Keycloak is used with: one realm, one client, one realm role
# and one user, with the role granted to that user. Everything that is already there is left
# alone, so the script can be run again after a partial run without creating duplicates.
#
#   ./start.sh --up                                # the stack, Keycloak included
#   scripts/keycloak-seed.sh                       # realm tactical, client tactical-api
#   scripts/keycloak-seed.sh myrealm
#   KC_ADMIN=admin KC_PASSWORD=admin scripts/keycloak-seed.sh
#
# The admin console answers on http://localhost:8081/admin with the bootstrap admin of
# docker/docker-compose.yml. Nothing has to be installed on the host: every call is made with
# kcadm.sh inside the Keycloak container.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$HERE"

# The compose files are in docker/, so every call names the file - and a .env at the project root is
# passed explicitly, because compose would look for it in that folder instead.
ENV_FILE=""
[ -f "$HERE/.env" ] && ENV_FILE="--env-file .env"
COMPOSE=(docker compose -f docker/docker-compose.yml $ENV_FILE)

REALM="${1:-tactical}"
# Inside the container Keycloak listens on 8080; 8081 is only its host port.
KC_URL="${KC_URL:-http://localhost:8080}"
ADMIN_USER="${KC_ADMIN:-admin}"
ADMIN_PASSWORD="${KC_PASSWORD:-admin}"

CLIENT_ID="${KC_CLIENT:-tactical-api}"
CLIENT_SECRET="${KC_CLIENT_SECRET:-tactical-api-secret}"
# The gateway's callback goes through nginx, so the https address is the one that has to be allowed;
# the plain 8080 address stays allowed for a local run outside the stack.
REDIRECT="${KC_REDIRECT:-https://localhost/*}"
REDIRECT_LOCAL="${KC_REDIRECT_LOCAL:-http://localhost:8080/*}"
ROLE="${KC_ROLE:-analyst}"
# A second role, for the session surface: who may list, audit and revoke sessions.
ADMIN_ROLE="${KC_ADMIN_ROLE:-tactical-admin}"
USERNAME="${KC_USER:-test.user}"
USER_PASSWORD="${KC_USER_PASSWORD:-test1234}"
USER_EMAIL="${KC_USER_EMAIL:-test.user@example.com}"

kcadm() { "${COMPOSE[@]}" exec -T keycloak /opt/keycloak/bin/kcadm.sh "$@"; }
say() { printf '\n== %s ==\n' "$*"; }
did() { printf '  %s\n' "$*"; }

if ! "${COMPOSE[@]}" ps --status running --services | grep -qx keycloak; then
  printf 'keycloak is not running: ./start.sh --up, or docker compose -f docker/docker-compose.yml up -d keycloak\n' >&2
  exit 1
fi

say "Signing in at $KC_URL as $ADMIN_USER"
kcadm config credentials --server "$KC_URL" --realm master \
  --user "$ADMIN_USER" --password "$ADMIN_PASSWORD"

say "Realm $REALM"
if kcadm get "realms/$REALM" > /dev/null 2>&1; then
  did "exists, left alone"
else
  kcadm create realms -s "realm=$REALM" -s enabled=true
  did "created"
fi

# One confidential client: a secret for the server side, the browser flow for a login redirect,
# the password grant so a token can be fetched with curl, and a service account for machine calls.
say "Client $CLIENT_ID"
if kcadm get clients -r "$REALM" -q "clientId=$CLIENT_ID" 2>/dev/null | grep -q "\"$CLIENT_ID\""; then
  did "exists, left alone"
else
  kcadm create clients -r "$REALM" \
    -s "clientId=$CLIENT_ID" \
    -s enabled=true \
    -s "secret=$CLIENT_SECRET" \
    -s publicClient=false \
    -s clientAuthenticatorType=client-secret \
    -s standardFlowEnabled=true \
    -s directAccessGrantsEnabled=true \
    -s serviceAccountsEnabled=true \
    -s "redirectUris=[\"$REDIRECT\",\"$REDIRECT_LOCAL\"]" \
    -s "postLogoutRedirectUris=[\"$REDIRECT\",\"$REDIRECT_LOCAL\"]" \
    -s 'webOrigins=["+"]'
  did "created, secret $CLIENT_SECRET"
fi

say "Realm roles $ROLE and $ADMIN_ROLE"
if kcadm get "roles/$ROLE" -r "$REALM" > /dev/null 2>&1; then
  did "$ROLE exists, left alone"
else
  kcadm create roles -r "$REALM" -s "name=$ROLE" \
    -s 'description=Read and query the knowledge cores'
  did "$ROLE created"
fi
if kcadm get "roles/$ADMIN_ROLE" -r "$REALM" > /dev/null 2>&1; then
  did "$ADMIN_ROLE exists, left alone"
else
  kcadm create roles -r "$REALM" -s "name=$ADMIN_ROLE" \
    -s 'description=List, audit and revoke sessions at /api/session/sessions'
  did "$ADMIN_ROLE created"
fi

say "User $USERNAME"
if kcadm get users -r "$REALM" -q "username=$USERNAME" 2>/dev/null | grep -q "\"$USERNAME\""; then
  did "exists, left alone"
else
  kcadm create users -r "$REALM" \
    -s "username=$USERNAME" \
    -s enabled=true \
    -s "email=$USER_EMAIL" \
    -s emailVerified=true \
    -s firstName=Test \
    -s lastName=User
  kcadm set-password -r "$REALM" --username "$USERNAME" --new-password "$USER_PASSWORD"
  did "created, password $USER_PASSWORD"
fi

# Granted whether the user was created now or earlier, so a partial run ends complete. The admin
# role is what the session surface is gated on, so the test user can review the audit trail.
kcadm add-roles -r "$REALM" --uusername "$USERNAME" --rolename "$ROLE"
did "role $ROLE granted to $USERNAME"
kcadm add-roles -r "$REALM" --uusername "$USERNAME" --rolename "$ADMIN_ROLE"
did "role $ADMIN_ROLE granted to $USERNAME"

say "Test set"
cat <<EOF
  realm          $REALM
  client         $CLIENT_ID
  client secret  $CLIENT_SECRET
  realm roles    $ROLE, $ADMIN_ROLE
  user           $USERNAME / $USER_PASSWORD
  callback       https://localhost/api/session/callback

  console        http://localhost:8081/admin
  discovery      http://localhost:8081/realms/$REALM/.well-known/openid-configuration

  # a token for the test user, by the password grant on the client above
  curl -s -X POST http://localhost:8081/realms/$REALM/protocol/openid-connect/token \\
    -d grant_type=password -d client_id=$CLIENT_ID -d client_secret=$CLIENT_SECRET \\
    -d username=$USERNAME -d password=$USER_PASSWORD
EOF
