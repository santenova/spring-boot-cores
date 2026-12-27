# LLM ENDPOINTS

Every OpenAI-compatible host the service can talk to, one entry each and exactly one active. The index is seeded from tactical.llm.endpoints and always carries a local ollama entry; a provider is switched at runtime, with no restart, and a token is never returned.

11 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/llm/endpoints` | - | The index: the active id, and every endpoint with its base URL, both model names and whether a token is set |
| POST | `/api/llm/endpoints` | id or label, baseUrl, chatModel, embeddingModel, apiKey, optional active and insecure | Define or replace one host: the id comes from the body or the label, slugged; the token of an entry being replaced is kept when the body sends none, and insecure marks a host with a self-signed certificate such as the local nginx proxy |
| GET | `/api/llm/usage` | limit | Token accounting for the whole API: the totals, the per-model, per-key and per-operation breakdowns - chats, network turns, embeddings and pings each on their own line - the newest calls, and the budget of the active endpoint with what it has spent today |
| GET | `/api/llm/fastest` | - | The ranking the last speed test left, fastest first, with when it was taken and the cache window: read without pinging a host, so a dashboard can show the host a route or a network turn would use now. An empty ranking means no test has run yet or every host was unreachable |
| GET | `/api/telemetry` | limit | Global telemetry in the OpenAI list envelope: the newest usage records of every LLM connection as data, the totals of the whole log, the per-model breakdown, the live subscriber count and the subscription path |
| WS | `/ws/telemetry` | - | The subscription: one greeting frame, then one telemetry.event per completed model call, carrying the connection, the model, the prompt and the OpenAI usage object. Read-only, and every subscriber receives every event |
| POST | `/api/llm/endpoints/{id}/activate` | - | Make one endpoint the host every model call goes to — chat, embeddings, expansion and synthesis alike |
| DELETE | `/api/llm/endpoints/{id}` | - | Remove one endpoint and report the new active id; the last entry cannot go |
| POST | `/api/llm/route` | prompt, model, refresh, runs | Route a prompt to the fastest working endpoint: the Ollama hosts of the index are ranked on one short ping each (kept five minutes, re-tested when refresh is true), the fastest is called, and a host that fails is passed over for the next fastest. It cannot fail because one host is down: every other host of the index follows the ranking as a fallback, and a speed test that cannot run leaves the ranking empty instead of failing the call. The answer names the endpoint, its URL and model, the time the call took, the hosts that were tried before it, and whether the answer came from a fallback host |
| POST | `/api/llm/speed-test` | ids (a list, or one id as a comma-separated string), runs (2 by default, 5 at most), probe | Ping every host of the endpoint index, or only the ids the body names, and rank them: fastest probe first, the rank written beside each host, the rows as a plain-text table and the winner as fastest. The order is the probe alone, so every host is compared on the same measurement; the chat timings of the usage log are reported beside each row and never used for the order. A host that cannot answer is listed last with its own reason, so one unreachable host never fails the run, and a host that does not serve its configured model is pinged on one it lists |
| POST | `/api/llm/embeddings/benchmark` | text, runs (2 by default, 5 at most), models, activate | Every embedding model of the endpoint index embedded on one probe and timed: with no models in the body, every model the host serves whose id carries "embed" plus the endpoint's configured embedding model; fastest first, the winner as fastest, the same rows as a plain-text table, and the winning endpoint activated when activate is true |

## The same calls as curl

```bash
# GET /api/llm/endpoints
curl -s "http://localhost:8080/api/llm/endpoints"

# POST /api/llm/endpoints
curl -s -X POST "http://localhost:8080/api/llm/endpoints" -H 'Content-Type: application/json' \
  -d '{"id":"openai","label":"OpenAI","baseUrl":"https://api.openai.com/v1","apiKey":"...","chatModel":"gpt-4o-mini","embeddingModel":"text-embedding-3-small"}'

# GET /api/llm/usage
curl -s "http://localhost:8080/api/llm/usage?limit=20"

# GET /api/llm/fastest
curl -s "http://localhost:8080/api/llm/fastest"

# GET /api/telemetry
curl -s "http://localhost:8080/api/telemetry?limit=50"

# WS /ws/telemetry
websocat ws://localhost:8080/ws/telemetry
# or
wscat -c ws://localhost:8080/ws/telemetry

# POST /api/llm/endpoints/{id}/activate
curl -s -X POST "http://localhost:8080/api/llm/endpoints/openai/activate"

# DELETE /api/llm/endpoints/{id}
curl -s -X DELETE "http://localhost:8080/api/llm/endpoints/openai"

# POST /api/llm/route
curl -s -X POST "http://localhost:8080/api/llm/route" -H 'Content-Type: application/json' \
  -d '{"prompt":"Summarise microplastics in marine food webs in one sentence."}'

# POST /api/llm/speed-test
curl -s -X POST "http://localhost:8080/api/llm/speed-test" -H 'Content-Type: application/json' \
  -d '{"ids":["ollama-host","ollama-docker"],"runs":1}'

# POST /api/llm/embeddings/benchmark
curl -s -X POST "http://localhost:8080/api/llm/embeddings/benchmark" -H 'Content-Type: application/json' \
  -d '{"runs":2,"activate":false}'
```

Back to the [reference index](../README.md).
