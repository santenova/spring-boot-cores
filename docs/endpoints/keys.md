# API KEYS

Who may call the service. Off by default; with tactical.security.enabled on, every /api call needs a key over X-API-Key or Authorization: Bearer, each key is limited per minute, and the key id is named in every usage record. While no key exists, a call from the same machine is let through so the first key can be made.

3 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/keys` | - | Every key with its rate and what it has spent, and whether the service asks for one |
| POST | `/api/keys` | name, optional perMinute | Create a key: the secret is returned here and only here, so keep it |
| DELETE | `/api/keys/{id}` | - | Remove one key and report how many are left |

## The same calls as curl

```bash
# GET /api/keys
curl -s "http://localhost:8080/api/keys"

# POST /api/keys
curl -s -X POST "http://localhost:8080/api/keys" -H 'Content-Type: application/json' \
  -d '{"name":"laptop","perMinute":120}'

# DELETE /api/keys/{id}
curl -s -X DELETE "http://localhost:8080/api/keys/key_xxxxxxxx"
```

Back to the [reference index](../README.md).
