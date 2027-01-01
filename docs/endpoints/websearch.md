# WEB SEARCH

One call, two free providers. ollama.com's web search answers first when a key is configured - it needs the API key of a free ollama.com account, set as OLLAMA_WEBSEARCH_KEY - and DuckDuckGo answers otherwise, because its HTML endpoint needs nothing at all. provider pins one of them for a call (auto, ollama or duckduckgo), limit caps the results, and every answer says in note which provider spoke and why. The seeded websearch tool of the registry calls the same endpoint, so a persona-network step can reach the web by naming it.

3 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/websearch` | query, optional provider (auto, ollama, duckduckgo), optional limit | Search the web and get the results back as titles, urls and snippets, with the provider that answered |
| POST | `/api/websearch (pinned)` | query, provider, limit | The same search with one provider pinned, so a run knows which one answered instead of falling back |
| GET | `/api/websearch/providers` | - | The providers, the one tried first, the result ceiling, and whether ollama.com has a key yet |

## The same calls as curl

```bash
# POST /api/websearch
curl -s -X POST "http://localhost:8080/api/websearch" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","limit":5}'

# POST /api/websearch (pinned)
curl -s -X POST "http://localhost:8080/api/websearch" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","provider":"duckduckgo","limit":10}'

# GET /api/websearch/providers
curl -s "http://localhost:8080/api/websearch/providers"
```

Back to the [reference index](../README.md).
