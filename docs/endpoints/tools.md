# CUSTOM TOOLS

A small registry of named HTTP requests the API can make on its behalf: a method, a url, a few headers and a body, each able to carry a {{placeholder}} a run fills from its args. The first tool is the generic curl request, whose url is {{url}}, so one call reaches any address. Behind it sit four seeded tools: service-health reads the service's own /api/health, recent-telemetry reads /api/telemetry (pass limit), es-cli runs the schema-aware Elasticsearch CLI through its HTTP wrapper, and websearch searches the web. A definition lives under the slug of its name, so posting the same name again replaces that tool instead of adding a second one, and a seeded tool cannot be deleted.

8 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/tools` | - | Every tool in the registry, the seeded curl request first, then service-health, recent-telemetry, es-cli and websearch |
| GET | `/api/tools/{id}` | - | One tool: its verb, its url with the placeholders still in it, its headers and its body |
| POST | `/api/tools` | id or name, url, optional description, method, headers, body | Define or replace one tool: the id is the slug of the name, the verb defaults to GET, and the url must be http or https |
| POST | `/api/tools/{id}/run` | args (url, method, headers, body, or whatever the tool asks for) | Make the request: every placeholder is filled from args, an arg the tool does not name is appended to the url as a query parameter, then the answer reports the status, the time and the body; method in args overrides the tool verb, and an unfilled placeholder is refused with 400 before anything is sent |
| POST | `/api/tools/service-health/run` | - | The seeded operational tools: the service's health, then its newest model calls with a limit |
| POST | `/api/tools/es-cli/run` | args (the CLI arguments, e.g. -i _all --list-fields) | The schema-aware Elasticsearch CLI through its HTTP wrapper: args is the CLI's own argument string, read-only flags only, and --es-url is refused so it stays on this stack's cluster |
| POST | `/api/tools/websearch/run` | args (query, provider, limit) | Web search through the seeded tool: args carries query, and provider (ollama or duckduckgo) or limit when the run needs them; the answer is a JSON body of titles, urls and snippets |
| DELETE | `/api/tools/{id}` | - | Remove one tool; a seeded tool answers 409 and stays |

## The same calls as curl

```bash
# GET /api/tools
curl -s "http://localhost:8080/api/tools"

# GET /api/tools/{id}
curl -s "http://localhost:8080/api/tools/es-cli"

# POST /api/tools
curl -s -X POST "http://localhost:8080/api/tools" -H 'Content-Type: application/json' \
  -d '{"name":"Core report","description":"The overview of the whole installation","method":"GET","url":"http://localhost:8080/api/reports/overview"}'

# POST /api/tools/{id}/run
curl -s -X POST "http://localhost:8080/api/tools/curl/run" -H 'Content-Type: application/json' \
  -d '{"args":{"url":"http://localhost:8080/api/health"}}'

# POST /api/tools/service-health/run
curl -s -X POST "http://localhost:8080/api/tools/service-health/run" -H 'Content-Type: application/json' -d '{}' \
  && curl -s -X POST "http://localhost:8080/api/tools/recent-telemetry/run" -H 'Content-Type: application/json' -d '{"args":{"limit":5}}'

# POST /api/tools/es-cli/run
curl -s -X POST "http://localhost:8080/api/tools/es-cli/run" -H 'Content-Type: application/json' \
  -d '{"args":{"args":"-i _all --list-fields"}}'

# POST /api/tools/websearch/run
curl -s -X POST "http://localhost:8080/api/tools/websearch/run" -H 'Content-Type: application/json' \
  -d '{"args":{"query":"microplastics in marine food webs","limit":5}}'

# DELETE /api/tools/{id}
curl -s -X DELETE "http://localhost:8080/api/tools/core-report"
```

Back to the [reference index](../README.md).
