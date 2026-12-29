## Contents

- [System Architecture](#system-architecture)
- [Key Concepts & Design Principles](#key-concepts--design-principles)
- [Hybrid RRF Search & Ingest Architecture](#hybrid-rrf-search--ingest-architecture)
- [LLM Routing, Telemetry & Budget Governance](#llm-routing-telemetry--budget-governance)
- [Sandboxed Tool Containers Architecture](#sandboxed-tool-containers-architecture)
- [Docker Compose Overlays Architecture](#docker-compose-overlays-architecture)
- [Keycloak Session Gateway Flow](#keycloak-session-gateway-flow)
- [Persona Network Flow](#persona-network-flow)
- [Idea Pipeline Flow](#idea-pipeline-flow)
- [Scheduled Pipeline Execution Flow](#scheduled-pipeline-execution-flow)

---

## System Architecture

```mermaid
graph TB
    subgraph Client["Client & UI"]
        UI["Built-in Web UI<br/>(/ & /chat)"]
        CLI["Shell Scripts & cURL<br/>(scripts/tactical)"]
        WSClient["Telemetry Dashboard"]
    end

    subgraph Gateway["Gateway & Auth (Docker Compose)"]
        Nginx["nginx Reverse Proxy<br/>(Ports 80 / 443)"]
        Keycloak["Keycloak OIDC<br/>(Port 8081)"]
    end

    subgraph Backend["Backend (Spring Boot 3 / Java 21)"]
        API["Web Controllers<br/>(/api/*)"]
        WSEndpoint["TelemetrySocket<br/>(WS /ws/telemetry)"]
        Services["Core Services<br/>(Search, RAG, Ingest, Pipeline)"]
        Router["LLM & Persona Router<br/>(LlmRouter, PersonaService)"]
    end

    subgraph Infrastructure["Data, Models & Tool Containers"]
        ES[("Elasticsearch 8.x<br/>(BM25, kNN Vectors, Logs)")]
        Ollama["Ollama Model Host<br/>(OpenAI-compatible /v1)"]
        Tools["Tool Containers (HTTP)<br/>(es-cli-http:8090 & think-http:8091)"]
    end

    UI --> Nginx
    CLI --> Nginx
    Nginx <-->|Session Validation| Keycloak
    Nginx -->|"/v1/*"| Ollama
    Nginx -->|"/*"| API
    WSClient <--> WSEndpoint

    API --> Services
    Services --> Router
    Services --> ES
    Services --> Tools
    Router --> Ollama
    WSEndpoint -.->|Live Feed| Services
```

---

## Docker Compose Overlays Architecture

The base stack (`docker/docker-compose.yml`) runs the core application, Elasticsearch, Ollama, Keycloak, and HTTP CLI wrappers on an internal Docker network. The `./start.sh` entrypoint layers modular Compose overlays (`--auth`, `--gpu`, `--lan`, `--prod`) to adjust port exposure, hardware acceleration, and gateway authentication.

### Network & Overlay Topology

```mermaid
graph TB
    subgraph External["Host & External Network"]
        HostUser["Local Host / Browser"]
        LANClient["LAN Devices<br/>(0.0.0.0)"]
        HostOllama["Local Host Ollama<br/>(127.0.0.1:11434)"]
        GPU["NVIDIA GPU Hardware<br/>(Linux / WSL2)"]
    end

    subgraph Base["Base Stack (docker-compose.yml)"]
        Nginx["nginx Reverse Proxy<br/>(Host 80, 443)"]
        App["app: tactical-core<br/>(Host 8080)"]
        ES[("elasticsearch<br/>(Host 9200 / es-data)")]
        KC["keycloak<br/>(Host 8081 / keycloak-data)"]
        Ollama["ollama Container<br/>(Internal :11434 / ollama vol)"]
        Wrappers["Tool Wrappers<br/>(es-cli-http:8090 & think-http:8091)"]
        OneShot["One-Shot Jobs<br/>(certs & ollama-pull)"]
    end

    subgraph Overlays["Compose Overlays (./start.sh flags)"]
        O_Auth["--auth<br/>(docker-compose.auth.yml)"]
        O_GPU["--gpu<br/>(docker-compose.gpu.yml)"]
        O_LAN["--lan<br/>(docker-compose.lan.yml)"]
        O_Prod["--prod<br/>(docker-compose.prod.yml)"]
    end

    %% Standard Base Connections
    HostUser -->|"80 / 443"| Nginx
    HostUser -.->|"8080 / 9200 / 8081<br/>(Dev Direct Access)"| App
    Nginx -->|"/v1/*"| Ollama
    Nginx -->|"/*"| App
    App --> ES
    App --> Ollama
    App --> Wrappers
    App -.->|"host.docker.internal:11434"| HostOllama
    OneShot -.->|Init TLS & Models| Nginx

    %% Overlay Effects
    O_Auth ==>|"Sets SESSION_ENABLED=true<br/>& SESSION_MODE"| App
    Nginx <-->|"Auth Subrequest"| KC

    O_GPU ==>|"Passthrough NVIDIA Card"| Ollama
    GPU -.-> Ollama

    O_LAN ==>|"Publishes 0.0.0.0:11434"| Ollama
    LANClient -.->|"Direct :11434<br/>(Unauthenticated)"| Ollama

    O_Prod ==>|"Enables Gateway + !reset<br/>Unpublishes 8090 & 8091"| Wrappers
```

### Overlay Comparison & Behavior

| Flag | Compose File | Network & Runtime Changes | Intended Use Case |
| :--- | :--- | :--- | :--- |
| *(none)* | `docker-compose.yml` | Keeps `ollama` on internal DNS (`:11434`) to avoid colliding with a local Ollama install; binds `es-cli-http` (`8090`) and `think-http` (`8091`) to `127.0.0.1`. | Local development and running `scripts/verify.sh` from the host. |
| **`--auth`** | `docker-compose.auth.yml` | Sets `SESSION_ENABLED=true` and inherits `SESSION_MODE` (`enforce` or `observe`) from the shell. | Testing Keycloak OIDC login, API key rotation, and session audit trails. |
| **`--gpu`** | `docker-compose.gpu.yml` | Assigns the host's NVIDIA GPU device reservation to the `ollama` service container. | Hardware-accelerated inference on Linux or WSL2 hosts with NVIDIA drivers. |
| **`--lan`** | `docker-compose.lan.yml` | Publishes the `ollama` container port to `0.0.0.0:11434` on the host network. | Sharing the containerized Ollama daemon with other devices on a trusted local network. |
| **`--prod`** | `docker-compose.prod.yml` | Turns on the session gateway and uses Compose `!reset` tags (requires Compose `2.24+`) to strip host port mappings from `es-cli-http` and `think-http`. | Locked-down deployment where all external access enters solely through `nginx` over HTTPS. |

---

## Keycloak Session Gateway Flow

When enabled via the `--auth` (`docker-compose.auth.yml`) or `--prod` (`docker-compose.prod.yml`) overlays, `nginx` acts as an authenticating reverse proxy in front of both the Spring Boot API and Ollama (`/v1`), delegating session verification to `GET /internal/session/validate` and OIDC login to **Keycloak**.

### Authentication & Request Validation Sequence

```mermaid
sequenceDiagram
    autonumber
    actor User as Client / Browser
    participant Nginx as nginx Gateway<br/>(Ports 80 / 443)
    participant App as Spring Boot App<br/>(Session Controller)
    participant KC as Keycloak OIDC<br/>(Port 8081)
    participant ES as Elasticsearch<br/>(Sessions & Audit Trail)
    participant Ollama as Ollama Host<br/>(/v1)

    %% Phase 1: Unauthenticated Request & Auth Check
    rect rgb(30, 41, 59)
        Note over User,ES: Phase 1: Initial Request & Subrequest Validation
        User->>Nginx: HTTPS Request (e.g., GET https://localhost/)
        Nginx->>App: auth_request GET /internal/session/validate<br/>(Cookies / X-API-Key / Authorization)
        App->>ES: Lookup session & check SESSION_MODE
        alt No Valid Session & SESSION_MODE=enforce
            ES-->>App: Invalid / Missing Session
            App-->>Nginx: 401 Unauthorized
            Nginx-->>User: 302 Redirect to /api/session/login
        else SESSION_MODE=observe
            ES-->>App: Unauthenticated identity
            App->>ES: Write request to /api/session/audit trail
            App-->>Nginx: 200 OK (Allow through in observe mode)
        end
    end

    %% Phase 2: OIDC Login & Callback
    rect rgb(15, 23, 42)
        Note over User,ES: Phase 2: Keycloak OIDC Login Handshake
        User->>Nginx: GET /api/session/login
        Nginx->>App: Forward login initiation
        App-->>User: 302 Redirect to Keycloak Auth Endpoint
        User->>KC: Authenticate (Seeded Test User / Credentials)
        KC-->>User: 302 Redirect to /api/session/callback?code=...
        User->>Nginx: GET /api/session/callback?code=...
        Nginx->>App: Forward OAuth2 callback
        App->>KC: Exchange authorization code for tokens
        KC-->>App: ID Token, Access Token & Roles
        App->>ES: Create session record, API key & audit entry
        ES-->>App: Session persisted
        App-->>User: 302 Redirect to / (Set-Cookie: Session)
    end

    %% Phase 3: Authenticated Routing & Lifecycle
    rect rgb(30, 41, 59)
        Note over User,Ollama: Phase 3: Authenticated Traffic & Key Management
        User->>Nginx: Authenticated Request (/api/* or /v1/*)
        Nginx->>App: GET /internal/session/validate
        App->>ES: Verify active session & log audit event
        ES-->>App: Valid Session
        App-->>Nginx: 200 OK

        alt Path starts with /v1/
            Nginx->>Ollama: Proxy directly to Ollama container
            Ollama-->>Nginx: Model response
        else All other paths (/, /chat, /api/*)
            Nginx->>App: Proxy to Spring Boot service
            App-->>Nginx: API / UI response
        end
        Nginx-->>User: 200 OK
    end
```


# tactical-core API reference

Every endpoint the service answers, as Markdown: 174 calls in 20 areas, one file per area. The same catalog feeds the documentation page at `http://localhost:8080/` and the JSON help document at `/api/help`, so the three can never disagree.

- **Base URL** - `http://localhost:8080` unless a command names another host.
- **Keys** - with `tactical.security.enabled` on, every `/api` call carries a key in `X-API-Key` or as `Authorization: Bearer`. An unknown or missing key answers 401, a key over its per-minute rate answers 429. The documentation page, the chat page, `/api/health`, `/api/help` and the telemetry socket stay open.
- **Errors** - a flat `{"error":"..."}` with the HTTP status, except the conversation endpoints, which answer the OpenAI envelope (`error` with `message`, `type`, `param` and `code`).
- **Bodies** - JSON, except a multipart upload; every option of a file import is also readable from the query string, so a long request can be posted either way.
- **Streams** - `POST /api/chat/stream`, and the two imports asked with `stream=true`, answer SSE `data:` frames; `WS /ws/telemetry` answers one `telemetry.event` frame per completed model call.
- **Budgets** - a daily token cap per endpoint warns or refuses with 429, and the spend is shown beside the totals in `/api/llm/usage` and `/api/telemetry`.

## The areas

| Area | Calls | What it covers |
| --- | --- | --- |
| [INSTALLATION](endpoints/install.md) | 5 | Does the service answer, and does it see both dependencies? |
| [API KEYS](endpoints/keys.md) | 3 | Who may call the service. Off by default; with tactical.security.enabled on, every /api call needs a key over X-API-Key or Authorization: Bearer, each key is limited per minute, and the key id is named in every usage... |
| [LLM ENDPOINTS](endpoints/llm.md) | 11 | Every OpenAI-compatible host the service can talk to, one entry each and exactly one active. |
| [PIPELINES](endpoints/pipeline.md) | 14 | A pipeline is a JSON document in knowledge_pipelines: an ordered list of searches, tag counts, cited answers, model passes, embedding benchmarks, directory imports and core ingests. |
| [FILE INGESTION](endpoints/ingest.md) | 25 | A file becomes an index: its records are read, the mapping inferred, every record bulk indexed. |
| [SEARCH & INSIGHT](endpoints/search.md) | 9 | One body, three retrieval modes, then the five insight calls over the hits a search returned: a summary, the keywords to try next, the questions left open, the evidence gaps, and an inventory of what was retrieved. |
| [RAG](endpoints/rag.md) | 2 | Hits are traced back to the documents they came from, and the answer cites its sources by number. |
| [QUEUES](endpoints/queue.md) | 6 | A queue is a stored prompt and a list of strings: one model call per string, with the prompt in front of it. |
| [CHAT & PERSONAS](endpoints/chat.md) | 16 | A persona is imported or defined once, then named in the body; the answer reports which one framed it. |
| [PERSONA NETWORK](endpoints/network.md) | 15 | One request that no single context window can hold. |
| [IDEA PIPELINE](endpoints/ideas.md) | 10 | One long list, three calls, one index. A run writes the idea list of a prompt into knowledge_network_ideas, a second call searches what that run stored, and a third expands every stored idea into its manifest, its... |
| [GENETIC SELECTION](endpoints/evolve.md) | 2 | An isolated layer over the persona network: it evolves three genes - the vital personas, the moderator and the division of the request into subtasks - one generation per turn of a conversation with the same persona pool. |
| [TEXT TRANSFORMS](endpoints/text.md) | 12 | One endpoint, four modes, and named passes inside each: grammar, consistency, formatting, clarity and bias for correction; direct and transcreation for translation; concise, expand, flow, vocabulary and SEO for... |
| [PROMPT ENHANCEMENT](endpoints/prompt.md) | 5 | One rough prompt in, one prompt a model can act on out: the role, the context, the constraints and the format, plus what was added. |
| [SOLUTION](endpoints/solution.md) | 3 | A task in, a solution out, as a pipeline of three steps: the task is sharpened, the expertise areas it needs are ranked across the persona registry, and the answer is written in the voice that fits. |
| [PROMPT VERSIONS](endpoints/prompts.md) | 10 | A prompt is a stored template with a history: every revision is kept in the order it was written, one is marked active, and the active one is what a caller gets when it names no version. |
| [INDICE SCROLLING](endpoints/scroll.md) | 4 | A whole index read a page at a time. from/size stops at ten thousand documents; a scroll does not, because the cluster holds a cursor and hands out one page per call from a single snapshot. Open it, ask it for pages... |
| [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) | 9 | With tactical.session.enabled true every /api call needs a Keycloak login, and the key issued for that session is the credential: a browser carries it in an HttpOnly cookie, a client sends it as a bearer token. |
| [CUSTOM TOOLS](endpoints/tools.md) | 7 | A small registry of named HTTP requests the API can make on its behalf: a method, a url, a few headers and a body, each able to carry a {{placeholder}} a run fills from its args. |
| [CORES, EXPORT & REPORTS](endpoints/cores.md) | 6 | The vector field can be repaired on an existing core; the export leaves the vector out on purpose. |

## Every endpoint at a glance

| Method | Path | Area |
| --- | --- | --- |
| GET | `/` | [INSTALLATION](endpoints/install.md) |
| GET | `/chat` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/health` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/models` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/help` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/keys` | [API KEYS](endpoints/keys.md) |
| POST | `/api/keys` | [API KEYS](endpoints/keys.md) |
| DELETE | `/api/keys/{id}` | [API KEYS](endpoints/keys.md) |
| GET | `/api/llm/endpoints` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/endpoints` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/llm/usage` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/llm/fastest` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/telemetry` | [LLM ENDPOINTS](endpoints/llm.md) |
| WS | `/ws/telemetry` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/endpoints/{id}/activate` | [LLM ENDPOINTS](endpoints/llm.md) |
| DELETE | `/api/llm/endpoints/{id}` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/route` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/speed-test` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/embeddings/benchmark` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/pipeline` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/components` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/seed` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/{id}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline` | [PIPELINES](endpoints/pipeline.md) |
| PUT | `/api/pipeline/{id}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/{id}/steps` | [PIPELINES](endpoints/pipeline.md) |
| DELETE | `/api/pipeline/{id}/steps/{stepId}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/{id}/run` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/{id}/schedule` | [PIPELINES](endpoints/pipeline.md) |
| DELETE | `/api/pipeline/{id}/schedule` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/{id}/runs` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/runs` | [PIPELINES](endpoints/pipeline.md) |
| DELETE | `/api/pipeline/{id}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/ingest/http` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/http?stream=true` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?dryRun=true` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?include=…&idField=…` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?append=true` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file (piped body)` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?embed=…&densevector=…` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?array=…` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file (own mapping)` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/imports` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest (relevance pass)` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/jobs` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/jobs` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/jobs/{id}` | [FILE INGESTION](endpoints/ingest.md) |
| DELETE | `/api/ingest/jobs/{id}` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/log` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/samples/import` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/samples/import-quotes` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/s3` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/s3?stream=true` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/s3/profiles` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/s3/profiles` | [FILE INGESTION](endpoints/ingest.md) |
| DELETE | `/api/ingest/s3/profiles/{id}` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/search` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search (knn)` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search (hybrid)` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/tags` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/summary` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/keywords` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/questions` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/gaps` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/inventory` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/rag/synthesize` | [RAG](endpoints/rag.md) |
| POST | `/api/rag/chat` | [RAG](endpoints/rag.md) |
| POST | `/api/queue` | [QUEUES](endpoints/queue.md) |
| GET | `/api/queue` | [QUEUES](endpoints/queue.md) |
| GET | `/api/queue/{id}` | [QUEUES](endpoints/queue.md) |
| POST | `/api/queue/{id}/run` | [QUEUES](endpoints/queue.md) |
| GET | `/api/queue/{id}/runs` | [QUEUES](endpoints/queue.md) |
| DELETE | `/api/queue/{id}` | [QUEUES](endpoints/queue.md) |
| POST | `/api/personas` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/stream` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation (explicit persona)` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/chat/conversation` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation (multi-turn, persona Marine Biologist)` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/chat/conversation/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| DELETE | `/api/chat/conversation/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/personas/import` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/personas` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/personas/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| DELETE | `/api/personas/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/personas/route` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/network/chat` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/network/chat` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (host)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (vital list)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (pass rules)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (document references)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (a tool on one subtask)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (a long request)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (continued)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (win-win projects)` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/chat (categories and goals)` | [PERSONA NETWORK](endpoints/network.md) |
| GET | `/api/projects` | [PERSONA NETWORK](endpoints/network.md) |
| GET | `/api/projects/{id}` | [PERSONA NETWORK](endpoints/network.md) |
| GET | `/api/network/state/{conversation}` | [PERSONA NETWORK](endpoints/network.md) |
| GET | `/api/network/log` | [PERSONA NETWORK](endpoints/network.md) |
| GET | `/api/network/genomes` | [PERSONA NETWORK](endpoints/network.md) |
| POST | `/api/network/ideas` | [IDEA PIPELINE](endpoints/ideas.md) |
| POST | `/api/network/ideas (a rerun is a new version)` | [IDEA PIPELINE](endpoints/ideas.md) |
| POST | `/api/network/ideas (resume a run)` | [IDEA PIPELINE](endpoints/ideas.md) |
| POST | `/api/network/ideas/search` | [IDEA PIPELINE](endpoints/ideas.md) |
| POST | `/api/network/ideas/search (es-cli)` | [IDEA PIPELINE](endpoints/ideas.md) |
| POST | `/api/network/ideas/expand` | [IDEA PIPELINE](endpoints/ideas.md) |
| POST | `/api/network/ideas/expand (named ideas)` | [IDEA PIPELINE](endpoints/ideas.md) |
| GET | `/api/network/ideas` | [IDEA PIPELINE](endpoints/ideas.md) |
| GET | `/api/network/ideas/versions` | [IDEA PIPELINE](endpoints/ideas.md) |
| GET | `/api/network/ideas/{id}` | [IDEA PIPELINE](endpoints/ideas.md) |
| GET | `/api/network/genomes` | [GENETIC SELECTION](endpoints/evolve.md) |
| GET | `/api/network/genomes (one pool)` | [GENETIC SELECTION](endpoints/evolve.md) |
| GET | `/api/text/modes` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (correct)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (translate)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (improve)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (correct, bias)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (correct, consistency)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (translate, transcreation)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (improve, seo)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation, audience)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation, hooks)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation, format)` | [TEXT TRANSFORMS](endpoints/text.md) |
| GET | `/api/prompt/styles` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/enhance` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/enhance (detailed)` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/enhance (concise)` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/expand` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/solution` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/solution (detailed)` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/solution (style, not translation)` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/prompts` | [PROMPT VERSIONS](endpoints/prompts.md) |
| POST | `/api/prompts/{id}/versions` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}/versions` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}/versions/{version}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}/active` | [PROMPT VERSIONS](endpoints/prompts.md) |
| POST | `/api/prompts/{id}/activate` | [PROMPT VERSIONS](endpoints/prompts.md) |
| PUT | `/api/prompts/{id}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| DELETE | `/api/prompts/{id}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| POST | `/api/scroll` | [INDICE SCROLLING](endpoints/scroll.md) |
| POST | `/api/scroll (query)` | [INDICE SCROLLING](endpoints/scroll.md) |
| POST | `/api/scroll/next` | [INDICE SCROLLING](endpoints/scroll.md) |
| POST | `/api/scroll/clear` | [INDICE SCROLLING](endpoints/scroll.md) |
| GET | `/api/session/login` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| GET | `/api/session/callback` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| GET | `/api/session/status` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| POST | `/api/session/logout` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| POST | `/api/session/key/rotate` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| GET | `/api/session/sessions` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| DELETE | `/api/session/sessions/{id}` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| GET | `/api/session/audit` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| GET | `/internal/session/validate` | [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) |
| GET | `/api/tools` | [CUSTOM TOOLS](endpoints/tools.md) |
| GET | `/api/tools/{id}` | [CUSTOM TOOLS](endpoints/tools.md) |
| POST | `/api/tools` | [CUSTOM TOOLS](endpoints/tools.md) |
| POST | `/api/tools/{id}/run` | [CUSTOM TOOLS](endpoints/tools.md) |
| POST | `/api/tools/service-health/run` | [CUSTOM TOOLS](endpoints/tools.md) |
| POST | `/api/tools/es-cli/run` | [CUSTOM TOOLS](endpoints/tools.md) |
| DELETE | `/api/tools/{id}` | [CUSTOM TOOLS](endpoints/tools.md) |
| GET | `/api/cores` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| GET | `/api/cores/verify/mapping` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| POST | `/api/cores/verify/mapping` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| GET | `/api/export/cores/verify` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| GET | `/api/reports/overview` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| DELETE | `/api/cores/knowledge_core_verify` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |

Back to the [project README](../README.md).
