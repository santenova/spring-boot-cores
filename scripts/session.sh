#!/usr/bin/env bash
# The Keycloak login every script shares. Sourced, not run:
#
#   . "$(dirname "$0")/session.sh"
#   session_login "$BASE" || exit 1
#   curl -sS "${AUTH[@]}" "$BASE/api/cores"
#
# With the session gateway on, every /api call needs the session a browser would have, and a script
# has no browser. session_login makes the same four requests a person's browser makes - the login
# redirect, the Keycloak form, the form post and the callback - and keeps the key the callback sets
# in SESSION_KEY, with the header that carries it in AUTH. With SESSION_ENABLED=false it is a no-op
# and AUTH stays empty, so the scripts behave exactly as they did before the gateway existed.
#
# AUTH is an array, so it is expanded as "${AUTH[@]}": with the gateway off that expands to nothing
# at all, rather than to an empty -H that would send a header with no name.
#
# Environment, all defaulted to the seeded test set: KC_USER, KC_USER_PASSWORD, KC_REALM,
# KEYCLOAK_URL, SESSION_COOKIE. SESSION_VERBOSE=1 prints each of the four steps as it happens, and
# SESSION_JAR names the cookie jar to keep - the one thing a caller needs when it wants to make a
# write with the cookie and its CSRF token rather than with the key.
AUTH=()
SESSION_KEY=""

_session_location() { grep -i '^location:' "$1" | tail -1 | cut -d' ' -f2- | tr -d '\r'; }
_session_note() { printf '%s\n' "$*" >&2; }
_session_step() {
  if [ "${SESSION_VERBOSE:-0}" = "1" ]; then
    printf '  %-28s %s\n' "$1" "$2" >&2
  fi
  return 0
}

session_login() { # session_login [base]
  local base="${1:-${BASE:-https://localhost}}"
  base="${base%/}"
  local keycloak="${KEYCLOAK_URL:-http://localhost:8081}"
  local realm="${KC_REALM:-tactical}"
  local user="${KC_USER:-test.user}"
  local password="${KC_USER_PASSWORD:-test1234}"
  local cookie="${SESSION_COOKIE:-tactical_session}"
  local tmp jar code authorize action callback
  tmp="$(mktemp -d)"
  if [ -n "${SESSION_JAR:-}" ]; then
    jar="$SESSION_JAR"
    : > "$jar"
  else
    jar="$tmp/cookies.txt"
  fi
  AUTH=()
  SESSION_KEY=""

  # The probe that decides whether any of this is needed: a gateway that is off answers enabled:false
  code=$(command curl -sS -k -o "$tmp/status.json" -w '%{http_code}' "$base/api/session/status" 2>/dev/null || true)
  if [ "$code" != "200" ]; then
    _session_note "session: $base answered /api/session/status with HTTP ${code:-nothing}"
    rm -rf "$tmp"
    return 1
  fi
  if ! grep -q '"enabled":true' "$tmp/status.json"; then
    # Quiet by default: with the gateway off this is the normal state, not a step worth a line
    _session_step "gateway" "off, so no login is needed"
    rm -rf "$tmp"
    return 0
  fi
  if grep -q '"mode":"observe"' "$tmp/status.json"; then
    # Observing: every call is let through and written to the trail, so a script needs no login
    _session_step "gateway" "observing, so no login is needed"
    rm -rf "$tmp"
    return 0
  fi

  # 1 the app's own login redirect, which carries the state the callback will check
  command curl -sS -k -o /dev/null -D "$tmp/h1" "$base/api/session/login?next=/" >/dev/null 2>&1
  authorize=$(_session_location "$tmp/h1")
  _session_step "1 GET /api/session/login" "redirect to Keycloak"
  if [ -z "$authorize" ]; then
    _session_note "session: the login redirect carried no Location"
    rm -rf "$tmp"
    return 1
  fi

  # 2 the form Keycloak renders, and the address it posts back to
  code=$(command curl -sS -k -c "$jar" -b "$jar" -o "$tmp/form.html" -D "$tmp/h2" \
    -w '%{http_code}' "$authorize")
  if [ "$code" = "302" ] || [ "$code" = "303" ]; then
    command curl -sS -k -c "$jar" -b "$jar" -o "$tmp/form.html" \
      "$(_session_location "$tmp/h2")" >/dev/null 2>&1
  fi
  action=$(grep -o 'id="kc-form-login"[^>]*' "$tmp/form.html" | grep -o 'action="[^"]*"' \
    | head -1 | sed 's/^action="//; s/"$//; s/&amp;/\&/g')
  _session_step "2 GET the authorize page" "HTTP $code, the login form"
  if [ -z "$action" ]; then
    _session_note "session: no login form at $keycloak: is the realm $realm there?"
    rm -rf "$tmp"
    return 1
  fi

  # 3 the credentials, posted to that address with the cookies Keycloak just set
  code=$(command curl -sS -k -c "$jar" -b "$jar" -o "$tmp/post.html" -D "$tmp/h3" \
    -w '%{http_code}' -X POST "$action" \
    --data-urlencode "username=$user" --data-urlencode "password=$password")
  callback=$(_session_location "$tmp/h3")
  _session_step "3 POST the credentials" "HTTP $code"
  if [ -z "$callback" ]; then
    _session_note "session: Keycloak refused $user: wrong password, or no such user"
    _session_note "session: scripts/keycloak-seed.sh creates the test set"
    rm -rf "$tmp"
    return 1
  fi

  # 4 the callback, which exchanges the code and sets the session cookie
  command curl -sS -k -c "$jar" -b "$jar" -o /dev/null "$callback" >/dev/null 2>&1
  SESSION_KEY=$(awk -v name="$cookie" '$6 == name { print $7 }' "$jar" | tail -1)
  _session_step "4 GET the callback" "the session cookie is set"
  if [ -z "$SESSION_KEY" ]; then
    _session_note "session: the callback set no $cookie cookie"
    rm -rf "$tmp"
    return 1
  fi

  AUTH=(-H "Authorization: Bearer $SESSION_KEY")
  _session_note "session: logged in as $user ($(printf '%s' "$SESSION_KEY" | cut -c1-8)...)"
  rm -rf "$tmp"
  return 0
}
