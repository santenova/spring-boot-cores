# SESSION GATEWAY (KEYCLOAK)

With tactical.session.enabled true every /api call needs a Keycloak login, and the key issued for that session is the credential: a browser carries it in an HttpOnly cookie, a client sends it as a bearer token. nginx asks /internal/session/validate before it proxies anything, so Ollama and the API are both behind the same check, and the app checks again on its own. The key is shown once, when the session is created or rotated, and only its SHA-256 digest is stored. A state-changing call made with the cookie needs the session's csrf value in X-CSRF-Token. tactical.session.mode (SESSION_MODE) picks what the check does: enforce refuses a call without a session, observe refuses nothing and writes every call to the trail with the identity it presented, or anonymous.

9 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/session/login` | - | Starts a login: 302 to Keycloak with a one-time state, and ?next= is where the browser lands afterwards |
| GET | `/api/session/callback` | - | Where Keycloak returns: exchanges the code, reads the identity, issues the session key and sets the cookie; a stale or reused state is refused with 401 |
| GET | `/api/session/status` | - | Whether the caller is logged in, who, the roles, when the session expires and the csrf token to send back, and the mode the gateway is in (enforce or observe); the key is never included |
| POST | `/api/session/logout` | - | Ends the session and clears the cookie; idempotent, so a second call answers alreadyEnded, and it also names the Keycloak logout page |
| POST | `/api/session/key/rotate` | - | Replaces the session key and returns the new one once; the retired key stops resolving immediately |
| GET | `/api/session/sessions` | - | Every session, newest first, with its user, Keycloak session id, expiry and revocation state. Administrators only |
| DELETE | `/api/session/sessions/{id}` | - | Revokes one session; every later request with its key is refused with the reason, and the administrator is recorded |
| GET | `/api/session/audit` | - | The trail: logins, refusals, expiries, logouts, rotations and revocations, with counts per outcome; filter with user and outcome. Administrators only |
| GET | `/internal/session/validate` | - | What nginx asks before it proxies anything: needs X-Internal-Token, answers 200 with the identity in headers, 401 for a bad session, and in observe mode 200 with the user or anonymous so nothing is refused; nginx answers 404 for /internal so it is never reachable from outside |

## The same calls as curl

```bash
# GET /api/session/login
curl -s -o /dev/null -D - "http://localhost:8080/api/session/login?next=/"

# GET /api/session/callback
# reached by the browser, never by hand: the state it needs is only valid once

# GET /api/session/status
curl -s -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/api/session/status"

# POST /api/session/logout
curl -s -X POST -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/api/session/logout"

# POST /api/session/key/rotate
curl -s -X POST -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/api/session/key/rotate"

# GET /api/session/sessions
curl -s -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/api/session/sessions"

# DELETE /api/session/sessions/{id}
curl -s -X DELETE -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/api/session/sessions/sess_ab12cd34ef"

# GET /api/session/audit
curl -s -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/api/session/audit?limit=20&outcome=denied"

# GET /internal/session/validate
curl -s -H "X-Internal-Token: $SESSION_INTERNAL_TOKEN" -H "Authorization: Bearer $SESSION_KEY" "http://localhost:8080/internal/session/validate"
```

Back to the [reference index](../README.md).
