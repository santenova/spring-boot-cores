# Tactical Core (`tactical-core`) API Reference

`tactical-core` exposes a self-documenting REST and WebSocket API. When running locally, `GET /` renders an interactive catalog with `TEST` links and live telemetry, while `GET /api/help?format=text` outputs a copy-pasteable `curl` sheet.

## Base URLs & Authentication

| Access Point | Base URL | Auth & Routing Notes |
| :--- | :--- | :--- |
| **Direct Spring Boot** | `http://localhost:8080` | Direct API access; requires `X-API-Key` header only when `SECURITY_ENABLED=true`. |
| **nginx HTTPS Gateway** | `https://localhost` | Production entrypoint; requires an active Keycloak session cookie or valid API key when `--auth` or `--prod` is enabled. |
| **Ollama Proxy (via nginx)** | `https://localhost/v1` | Proxies OpenAI-compatible requests directly to the Ollama container behind the session gateway. |
| **es-cli HTTP Wrapper** | `http://localhost:8090` | Loopback-only wrapper for the schema-aware Elasticsearch CLI (unpublished in `--prod`). |
| **think HTTP Wrapper** | `http://localhost:8091` | Loopback-only wrapper for the prompt-driven thinking CLI (unpublished in `--prod`). |

---

## 1. Installation, Health & Telemetry

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/health` | Service and dependency health status check. |
| `GET` | `/api/models` | Lists models available on the active Ollama endpoint. |
| `GET` | `/api/help` | Returns the full API catalog (`?format=json` or `?format=text`). |
| `GET` | `/api/telemetry` | Retrieves recent model call logs (`?limit=5`). |
| `WS` | `/ws/telemetry` | Real-time WebSocket stream of model calls, latencies, and token usage. |
| `GET` | `/chat` | Built-in web chat interface supporting host, model, voice, and thread selection. |
| `GET` | `/api/reports/overview` | Generates a full installation status and metrics report. |

```bash
curl -s http://localhost:8080/api/health
curl -s "http://localhost:8080/api/telemetry?limit=5"
```

---

## 2. LLM Endpoints, Routing & Benchmarks

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET`, `POST` | `/api/llm/endpoints` | Lists or registers OpenAI-compatible inference endpoints (`ollama-host`, `ollama-docker`, `ollama-proxy`, `ollama-ngrok`). |
| `POST` | `/api/llm/endpoints/{id}/activate` | Sets the active inference endpoint (`LLM_ACTIVE`). |
| `DELETE` | `/api/llm/endpoints/{id}` | Removes a configured LLM endpoint. |
| `POST` | `/api/llm/speed-test` | Benchmarks specified or registered endpoints (`{"ids":["ollama-host","ollama-docker"],"runs":1}`). |
| `GET` | `/api/llm/fastest` | Returns the current endpoint ranking from the latest speed test. |
| `POST` | `/api/llm/route` | Routes a prompt to the fastest healthy inference endpoint (`{"prompt":"...","refresh":true}`). |
| `POST` | `/api/llm/embeddings/benchmark` | Times every embedding model across registered endpoints (`{"runs":1}`). |
| `GET` | `/api/llm/usage` | Reports cumulative token usage and daily budget status (`BUDGET_MODE`). |

```bash
curl -s -X POST http://localhost:8080/api/llm/speed-test   -H "Content-Type: application/json"   -d '{"ids":["ollama-host","ollama-docker"],"runs":1}'
```

---

## 3. Knowledge Cores & Ingestion

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/cores` | Lists all vector knowledge cores (`knowledge_core_*`). |
| `GET`, `POST` | `/api/cores/{name}/mapping` | Inspects or initializes the Elasticsearch mapping (including `dense_vector` fields) for a core. |
| `DELETE` | `/api/cores/{name}` | Deletes a knowledge core index. |
| `GET` | `/api/export/cores/{name}` | Exports a core as NDJSON (`?format=ndjson&limit=100`). |
| `POST` | `/api/ingest` | Ingests documents matching topic queries into a core (`{"queries":["..."],"coreName":"verify","embed":true}`). |
| `POST`, `GET` | `/api/ingest/jobs` | Submits or lists asynchronous background ingestion jobs. |
| `GET`, `DELETE` | `/api/ingest/jobs/{id}` | Checks status of or cancels a background ingestion job. |
| `POST` | `/api/ingest/file` | Ingests CSV, NDJSON, or JSON files (`?dryRun=true`, `?index=`, `?array=`, `?idField=`). |
| `POST` | `/api/ingest/http` | Fetches and ingests records from a remote HTTP URL (`?url=...&stream=false`). |
| `POST` | `/api/ingest/s3` | Ingests objects from an S3 bucket profile (`S3_DEFAULT_PROFILE`, `S3_MAX_OBJECTS`). |
| `GET`, `POST`, `DELETE` | `/api/ingest/s3/profiles[/{id}]` | Manages S3 connection profiles and credentials. |
| `GET` | `/api/ingest/log` & `/api/ingest/imports` | Audits ingestion execution logs and file/URL import history. |
| `POST` | `/api/samples/import` & `/import-quotes` | Loads bundled sample documents (`documents.ndjson`) and quotes (`quotes.csv`). |

```bash
# Dry-run schema inference on a CSV file
curl -s -X POST "http://localhost:8080/api/ingest/file?dryRun=true"   -F "file=@sample-data/quotes.csv"

# Ingest topic documents with vector embeddings
curl -s -X POST http://localhost:8080/api/ingest   -H "Content-Type: application/json"   -d '{"queries":["microplastics"],"coreName":"verify","embed":true}'
```

---

## 4. Search, RAG & Scrolling

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/search` | Searches cores using `mode`: `text` (BM25), `knn` (vector), or `hybrid` (RRF) (`{"query":"...","mode":"hybrid","k":5}`). |
| `POST` | `/api/search/tags` | Aggregates tag hierarchies and counts across indexed documents. |
| `POST` | `/api/search/summary` & `/keywords` | Generates corpus summaries and extracts top terms. |
| `POST` | `/api/search/questions` & `/gaps` | Identifies answerable questions and topical coverage gaps in a core. |
| `POST` | `/api/search/inventory` | Returns document counts and field distributions across cores. |
| `POST` | `/api/rag/synthesize` | Synthesizes a cited answer from provided context chunks. |
| `POST` | `/api/rag/chat` | Runs hybrid retrieval followed by persona-styled cited synthesis (`{"query":"...","mode":"hybrid","k":5,"persona":"..."}`). |
| `POST` | `/api/scroll`, `/scroll/next`, `/scroll/clear` | Paginates through large result sets using Elasticsearch scroll contexts. |

```bash
curl -s -X POST http://localhost:8080/api/rag/chat   -H "Content-Type: application/json"   -d '{"query":"microplastics","mode":"hybrid","k":5,"persona":"marine-biologist"}'
```

---

## 5. Personas, Chat & Text Utilities

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET`, `POST` | `/api/personas` | Lists or creates custom personas (`name`, `instructions`, `tone`, `category`, `expertise_areas`). |
| `GET`, `DELETE` | `/api/personas/{id}` | Retrieves or deletes a persona by ID. |
| `POST` | `/api/personas/import` | Imports a persona bundle (`{"path":"classpath:sample-data/personas-export.json"}`). |
| `POST` | `/api/personas/route` | Ranks and selects the best persona(s) for a given query. |
| `POST` | `/api/chat` & `/api/chat/stream` | Single-turn chat completion (standard JSON or Server-Sent Events stream). |
| `POST`, `GET`, `DELETE` | `/api/chat/conversation[/{id}]` | Creates, continues, inspects, or deletes stateful multi-turn conversations. |
| `GET`, `POST` | `/api/text/modes` & `/api/text/transform` | Lists transformation modes and rewrites text accordingly. |
| `GET`, `POST` | `/api/prompt/styles`, `/enhance`, `/expand` | Enhances or expands user prompts using predefined prompt engineering styles. |
| `GET`, `POST`, `PUT`, `DELETE` | `/api/prompts[/{id}][/versions...]` | Manages versioned system prompt templates and activates specific revisions. |
| `POST` | `/api/solution` | Generates structured solution proposals for a problem statement. |

---

## 6. Persona Network, Idea Pipeline & Projects

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/network/chat` | Decomposes a prompt into subtasks, executes persona & tool calls, and merges a cited response. |
| `GET` | `/api/network/state/{conversation}` | Reads persisted state for a multi-turn network conversation. |
| `GET` | `/api/network/log` | Inspects network execution trails (`?kind=plan&limit=5`). |
| `GET` | `/api/network/genomes` | Lists persona network routing configurations/genomes. |
| `POST` | `/api/network/ideas` | Generates `count` structured ideas for a `prompt` under a tracked `runVersion`. |
| `POST` | `/api/network/ideas/search` | Searches stored ideas within a specific `runVersion` (`limit`). |
| `POST` | `/api/network/ideas/expand` | Iteratively expands ideas from a `runVersion` over `steps` iterations. |
| `GET` | `/api/projects` | Lists structured project manifests generated by win-win / planning network turns (`?limit=5`). |

---

## 7. Pipelines, Queues & Custom Tools

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET`, `POST` | `/api/pipeline` & `/api/pipeline/seed` | Lists all stored pipelines or re-seeds the 31 built-in pipelines. |
| `GET` | `/api/pipeline/components` | Lists available pipeline step components (search, rerank, llm, transform). |
| `GET`, `PUT`, `DELETE` | `/api/pipeline/{id}` | Inspects, updates, or deletes a pipeline definition. |
| `POST`, `DELETE` | `/api/pipeline/{id}/steps` | Appends or removes steps in a pipeline. |
| `POST` | `/api/pipeline/{id}/run` | Executes a pipeline on demand (`{"query":"..."}`). |
| `POST`, `DELETE` | `/api/pipeline/{id}/schedule` | Enables or disables periodic execution (`{"enabled":true,"everyMs":3600000,"query":"..."}`). |
| `GET` | `/api/pipeline/{id}/runs` & `/api/pipeline/runs` | Lists historical pipeline runs with automatic run-to-run diffs. |
| `GET`, `POST`, `DELETE` | `/api/queue[/{id}][/run|/runs]` | Manages and executes queued batch tasks. |
| `GET`, `POST`, `DELETE` | `/api/tools[/{id}]` | Registers custom HTTP tools in the tool registry. |
| `POST` | `/api/tools/{id}/run` & `/api/tools/es-cli/run` | Executes a registered tool container wrapper safely from inside the stack. |

---

## 8. Security, API Keys & Session Gateway

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET`, `POST`, `DELETE` | `/api/keys[/{id}]` | Creates, lists, or revokes direct API keys (`X-API-Key`). |
| `GET` | `/api/session/login` & `/callback` | Initiates and completes the Keycloak OIDC authorization code flow. |
| `GET` | `/api/session/status` & `/sessions` | Checks current session status and lists active user sessions. |
| `POST` | `/api/session/logout` & `/key/rotate` | Terminates a session or rotates its bound API key. |
| `DELETE` | `/api/session/sessions/{id}` | Admin revocation of a specific active session. |
| `GET` | `/api/session/audit` | Queries the session gateway audit log (`enforce` and `observe` events). |
| `GET` | `/internal/session/validate` | Internal `nginx` `auth_request` validation endpoint. |
