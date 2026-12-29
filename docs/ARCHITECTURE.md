# Tactical Core (`tactical-core`) Architecture Overview

`tactical-core` is a Spring Boot 3 (Java 21) port of the Tactical knowledge core. It ingests documents from Elasticsearch, local files, HTTP URLs, and S3 buckets into vector knowledge cores, performs BM25, kNN, and hybrid Reciprocal Rank Fusion (RRF) searches, and synthesizes cited answers through OpenAI-compatible Ollama endpoints. Multi-persona networks, automated pipelines, and sandboxed CLI tool wrappers run together in Docker Compose behind an `nginx` gateway with optional `Keycloak` session authentication.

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

## Key Concepts & Design Principles

### Key Concepts

<div class="grid cards" markdown>

-   :material-layers-outline: **[Layered Service Architecture](docs/endpoints/)**

    ---

    Spring Boot 3 (Java 21) controllers (`web/`) delegating to domain services (`service/`) with externalized configuration (`TacticalProperties`).

-   :material-robot: **[Hybrid RAG & Persona Network](docs/endpoints/)**

    ---

    Document ingestion into Elasticsearch vector cores, hybrid RRF search (BM25 + kNN), multi-step pipelines, and multi-persona synthesis via Ollama.

-   :material-docker: **[Containerized Stack & Gateways](docker/docker-compose.yml)**

    ---

    Docker Compose orchestration behind an `nginx` HTTPS reverse proxy with `Keycloak` session enforcement and sandboxed HTTP CLI tool wrappers.

</div>

### Design Principles

*   **OpenAI-Compatible Model Routing:** Decouples inference from specific providers by speaking standard `/v1` APIs, allowing `LlmRouter` and speed-test benchmarks to dynamically route requests across local, containerized, or proxied Ollama hosts.
*   **Unified Search & Pipeline Execution:** Combines lexical (BM25) and dense vector (kNN) retrieval in Elasticsearch using Reciprocal Rank Fusion (RRF), chaining retrieval, reranking, and LLM transforms into reproducible, scheduled pipelines.
*   **Zero-Trust Container Isolation:** Keeps model hosts (`ollama`) and CLI wrappers (`es-cli-http`, `think-http`) off public host ports in production, routing external traffic exclusively through `nginx` with optional `Keycloak` OIDC session validation and flag allowlisting.
*   **Self-Documenting & Observable:** Exposes live WebSocket telemetry (`/ws/telemetry`), token budget tracking, and an interactive endpoint catalog (`/`) directly from the core application without requiring external monitoring agents.

---

## Hybrid RRF Search & Ingest Architecture

`tactical-core` transforms raw sources—existing Elasticsearch indices, uploaded files (CSV, NDJSON, JSON), remote HTTP URLs, and S3 object profiles—into vector-enabled **Knowledge Cores** (`knowledge_core_*`) and queries them using lexical, semantic, or Reciprocal Rank Fusion (RRF) retrieval.

### Ingest & Retrieval Flow

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant IngestAPI as Ingest & Cores API<br/>(/api/ingest*, /api/cores*)
    participant SearchAPI as Search & RAG API<br/>(/api/search, /api/rag/*)
    participant IngestSvc as IngestService &<br/>IndexService
    participant EmbedSvc as EmbeddingService
    participant SearchSvc as SearchService &<br/>RagService
    participant Ollama as Ollama Host<br/>(/v1/embeddings & /v1/chat)
    participant ES as Elasticsearch 8.x<br/>(knowledge_core_*)

    %% Phase 1: Ingestion
    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 1: Multi-Source Ingestion & Vector Indexing
        Client->>IngestAPI: POST /api/ingest (or /file, /http, /s3, /jobs)
        IngestAPI->>IngestSvc: Parse records, infer mapping & shape fields<br/>(array, idField, include/exclude, dryRun)
        opt Not Dry Run
            IngestSvc->>ES: Ensure index & dense_vector mapping<br/>(POST /api/cores/{name}/mapping)
            opt embed=true
                IngestSvc->>EmbedSvc: Batch text chunks (INGEST_BATCH_SIZE: 10000)
                EmbedSvc->>Ollama: POST /v1/embeddings (nomic-embed-text)
                Ollama-->>EmbedSvc: Dense vectors (e.g., 768d)
                EmbedSvc-->>IngestSvc: Vectors attached to records
            end
            IngestSvc->>ES: Bulk index into knowledge_core_{name}
            ES-->>IngestSvc: Bulk status & audit entry (/api/ingest/log)
        end
        IngestSvc-->>IngestAPI: Mapping & import summary
        IngestAPI-->>Client: 200 OK (Records indexed / dry-run schema)
    end

    %% Phase 2: Hybrid RRF Search & RAG
    rect rgb(15, 23, 42)
        Note over Client,ES: Phase 2: Hybrid RRF Search & Cited RAG Synthesis
        Client->>SearchAPI: POST /api/rag/chat (or /api/search)<br/>{"query": "...", "mode": "hybrid", "k": 5, "persona": "..."}
        SearchAPI->>SearchSvc: Execute retrieval in requested mode
        par Lexical Retrieval (BM25)
            SearchSvc->>ES: Match / multi-match text query
            ES-->>SearchSvc: Top-k lexical hits
        and Semantic Retrieval (kNN)
            SearchSvc->>EmbedSvc: Embed search query
            EmbedSvc->>Ollama: POST /v1/embeddings
            Ollama-->>EmbedSvc: Query vector
            SearchSvc->>ES: Approximate kNN vector search
            ES-->>SearchSvc: Top-k vector hits
        end
        SearchSvc->>SearchSvc: Fuse & re-rank results via Reciprocal Rank Fusion (RRF)
        opt RAG Synthesis (/api/rag/chat or /synthesize)
            SearchSvc->>Ollama: POST /v1/chat/completions<br/>(Persona instructions + numbered RRF chunks)
            Ollama-->>SearchSvc: Grounded answer with [hit] citations
        end
        SearchSvc-->>SearchAPI: Ranked hits + synthesized answer
        SearchAPI-->>Client: 200 OK (Answer, Citations, Hit Metadata)
    end
```

### Ingest Shaping & Search Modes

| Feature | Parameters / Endpoints | Behavior |
| :--- | :--- | :--- |
| **Source Connectors** | `/api/ingest`, `/ingest/file`, `/ingest/http`, `/ingest/s3`, `/ingest/jobs` | Supports topic queries from existing ES indices, multipart/raw file uploads, remote URLs, S3 tenant profiles (`S3_DEFAULT_PROFILE`), and async background jobs. |
| **Schema & Field Shaping** | `dryRun`, `array`, `idField`, `include`, `exclude`, `idMode=create`, `recreate` | Infers Elasticsearch mappings on the fly; `dryRun=true` previews the inferred schema without writing documents. |
| **Retrieval Modes** | `mode`: `text` (BM25), `knn` (Vector), `hybrid` (RRF) | `hybrid` runs lexical and dense-vector queries in parallel and merges rankings using Reciprocal Rank Fusion without requiring manual score normalization. |
| **Corpus Analytics** | `/api/search/tags`, `/summary`, `/keywords`, `/questions`, `/gaps`, `/inventory` | Exposes faceted tag drilldowns, corpus coverage gaps, and core exports (`GET /api/export/cores/{name}`). |

---

## LLM Routing, Telemetry & Budget Governance

`LlmEndpoints`, `LlmRouter`, `LlmSpeedTest`, and `TokenUsage` manage multiple OpenAI-compatible inference hosts (`ollama-host`, `ollama-docker`, `ollama-proxy`, `ollama-ngrok`), benchmarking latency and enforcing daily token budgets.

### Endpoint Selection & Telemetry Flow

```mermaid
flowchart LR
    subgraph Registry["Endpoint Registry (LlmEndpoints)"]
        EP1["ollama-host<br/>(host.docker.internal:11434)"]
        EP2["ollama-docker<br/>(ollama:11434)"]
        EP3["ollama-proxy / ngrok<br/>(External /v1 URLs)"]
    end

    subgraph Control["Routing & Governance"]
        Speed["LlmSpeedTest<br/>(POST /api/llm/speed-test)"]
        Bench["Embedding Benchmark<br/>(POST /api/llm/embeddings/benchmark)"]
        Router["LlmRouter<br/>(POST /api/llm/route)"]
        Budget["TokenUsage & Budget<br/>(BUDGET_MODE: warn / enforce)"]
    end

    subgraph Observability["Live Telemetry"]
        Feed["TelemetryFeed"]
        WS["WS /ws/telemetry &<br/>GET /api/telemetry"]
        Usage["GET /api/llm/usage"]
    end

    Speed -->|"Probes & Ranks"| Registry
    Bench -->|"Times Embed Models"| Registry
    Registry -->|"Active or Fastest Host"| Router
    Router --> Budget
    Budget -->|"Records Prompt/Completion Tokens"| Usage
    Router -.->|"Emits Call Events"| Feed
    Feed --> WS
```

---

## Sandboxed Tool Containers Architecture

The stack includes two specialized CLI containers—**`es-cli`** (schema-aware Elasticsearch CLI) and **`think`** (prompt-driven reasoning CLI)—exposed internally over loopback HTTP wrappers (`es-cli-http:8090` and `think-http:8091`) so the Persona Network and Tool Registry can invoke them safely.

### Tool Execution & Flag Guardrails

```mermaid
flowchart LR
    Client["Client / Persona Network"] -->|"POST /api/tools/{id}/run"| ToolReg["Spring Boot Tool Registry<br/>(Custom Tools Controller)"]
    ToolReg -->|"http://es-cli-http:8090/run"| ESWrap["es-cli-http Wrapper<br/>(127.0.0.1:8090)"]
    ToolReg -->|"http://think-http:8091/run"| ThinkWrap["think-http Wrapper<br/>(127.0.0.1:8091)"]

    subgraph Guardrails["Wrapper Security Boundary"]
        ESWrap -->|"Allowlist Check"| ESCheck{"Safe Flags?<br/>(Blocks --es-url)"}
        ThinkWrap -->|"Allowlist Check"| ThinkCheck{"Safe Flags?<br/>(Blocks --interactive)"}
    end

    ESCheck -->|"Valid"| ESCLI["es-cli Process"] --> ES[("Stack Elasticsearch")]
    ESCheck -->|"400 Bad Request"| Reject1["Refused Before Execution"]

    ThinkCheck -->|"Valid"| ThinkCLI["think Process"] --> Ollama["Ollama Host"]
    ThinkCheck -->|"400 Bad Request"| Reject2["Refused Before Execution"]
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

---

## Persona Network Flow

The **Persona Network** (`POST /api/network/chat`) orchestrates multi-agent turns by decomposing a prompt into a structured execution plan, routing subtasks to specialized personas, invoking knowledge cores or HTTP tools, and merging the outputs into a single cited response.

### Execution Sequence

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Web Controller<br/>(/api/network/chat)
    participant Net as Network Orchestrator
    participant ES as Elasticsearch<br/>(Cores, State & Logs)
    participant Tools as Tool Containers<br/>(es-cli-http / think-http)
    participant Router as LlmRouter &<br/>PersonaService
    participant Ollama as Ollama Host<br/>(/v1/chat/completions)

    Client->>API: POST /api/network/chat<br/>(prompt, conversationId, pinnedHost)
    API->>Net: Initiate network turn

    opt Existing Conversation
        Net->>ES: Load state (/api/network/state/{id})
        ES-->>Net: Previous turns & context
    end

    %% Step 1: Planning
    rect rgb(30, 41, 59)
        Note over Net,Ollama: Phase 1: Task Decomposition & Planning
        Net->>Router: Request execution plan (NETWORK_MODEL)
        Router->>Ollama: Generate subtask plan & persona assignments
        Ollama-->>Router: Structured plan (subtasks, tools, personas)
        Router-->>Net: Return execution plan
        Net->>ES: Write plan entry (/api/network/log?kind=plan)
    end

    %% Step 2: Subtask Execution
    rect rgb(15, 23, 42)
        Note over Net,Ollama: Phase 2: Parallel / Sequential Subtask Execution
        loop For Each Subtask in Plan
            opt Knowledge Core Retrieval
                Net->>ES: Hybrid RRF Search (BM25 + kNN)
                ES-->>Net: Ranked document chunks
            end

            opt Bound Tool Execution
                Net->>Tools: POST /run (es-cli-http:8090 or think-http:8091)
                Tools-->>Net: CLI JSON / text output
            end

            Net->>Router: Execute subtask with Persona instructions & tone
            Router->>Ollama: Chat completion (pinned or fastest host)
            Ollama-->>Router: Subtask output & citations
            Router-->>Net: Subtask result
        end
    end

    %% Step 3: Synthesis & Persistence
    rect rgb(30, 41, 59)
        Note over Net,Ollama: Phase 3: Synthesis & Trail Persistence
        Net->>Router: Merge subtask outputs into final response
        Router->>Ollama: Synthesize unified cited answer
        Ollama-->>Router: Final merged response
        Router-->>Net: Return final output
        Net->>ES: Save conversation state & project manifests
    end

    Net-->>API: Turn response + telemetry metadata
    API-->>Client: 200 OK (Final Answer, Citations, Conversation ID)
```

---

## Idea Pipeline Flow

The **Idea Pipeline** provides an iterative, three-stage workflow for generating, filtering, and deeply elaborating on concepts from a single prompt—persisting each versioned run in Elasticsearch so ideas can be searched and expanded across steps.

### Execution Sequence

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Network Ideas API<br/>(/api/network/ideas*)
    participant Service as Idea & Network Service
    participant Router as LlmRouter &<br/>EmbeddingService
    participant Ollama as Ollama Host<br/>(/v1/chat & /v1/embeddings)
    participant ES as Elasticsearch<br/>(Versioned Idea Store)

    %% Phase 1: Generate
    rect rgb(30, 41, 59)
        Note over Client,ES: Stage 1: Seed Idea Generation
        Client->>API: POST /api/network/ideas<br/>{"prompt": "...", "count": 10}
        API->>Service: Start generation run
        Service->>Router: Generate N distinct ideas
        Router->>Ollama: Chat completion (NETWORK_MODEL)
        Ollama-->>Router: Structured list of 10 ideas
        opt Vector Indexing
            Router->>Ollama: Generate embeddings (nomic-embed-text)
            Ollama-->>Router: Idea dense vectors
        end
        Service->>ES: Persist ideas under runVersion (e.g., v1)
        ES-->>Service: Stored run metadata
        Service-->>API: Return generated ideas & runVersion
        API-->>Client: 200 OK (runVersion: 1, ideas)
    end

    %% Phase 2: Search
    rect rgb(15, 23, 42)
        Note over Client,ES: Stage 2: Scoped Idea Retrieval
        Client->>API: POST /api/network/ideas/search<br/>{"prompt": "...", "runVersion": 1, "limit": 5}
        API->>Service: Query stored run
        opt Semantic / Hybrid Query
            Service->>Router: Embed search query
            Router->>Ollama: /v1/embeddings
            Ollama-->>Router: Query vector
        end
        Service->>ES: Search ideas filtered by runVersion=1
        ES-->>Service: Top 5 matching ideas
        Service-->>API: Ranked subset
        API-->>Client: 200 OK (hits)
    end

    %% Phase 3: Expand
    rect rgb(30, 41, 59)
        Note over Client,ES: Stage 3: Iterative Multi-Step Expansion
        Client->>API: POST /api/network/ideas/expand<br/>{"prompt": "...", "runVersion": 1, "steps": 100}
        API->>Service: Trigger expansion loop
        loop Across Requested Steps (up to steps: 100)
            Service->>ES: Fetch target ideas for runVersion=1
            Service->>Router: Elaborate & refine idea details
            Router->>Ollama: Chat completion (expansion prompt)
            Ollama-->>Router: Expanded action plan / manifest
            Service->>ES: Update idea & log expansion step
        end
        Service-->>API: Expansion summary & artifacts
        API-->>Client: 200 OK (Expanded Ideas / Project Manifests)
    end
```

---

## Scheduled Pipeline Execution Flow

**Pipelines** chain retrieval, reranking, LLM synthesis, and transformation steps into reproducible workflows. While any pipeline can be executed on demand (`POST /api/pipeline/{id}/run`), attaching a timer (`POST /api/pipeline/{id}/schedule`) runs the pipeline automatically in the background—such as the pre-seeded `embedding-benchmark` and `ollama-speed-test` pipelines that refresh endpoint rankings every hour.

### Execution & Scheduling Sequence

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Pipeline Controller<br/>(/api/pipeline/*)
    participant Sched as Pipeline Scheduler<br/>(Timer / Task Runner)
    participant Engine as Pipeline Execution Engine
    participant Services as Domain Services<br/>(Search, Rerank, LLM, Benchmark)
    participant Ollama as Ollama Host<br/>(/v1)
    participant ES as Elasticsearch<br/>(Pipeline Defs, Cores & Run Logs)

    %% Phase 1: Configure Schedule
    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 1: Schedule Registration (or Pre-Seeded Startup)
        Client->>API: POST /api/pipeline/{id}/schedule<br/>{"enabled": true, "everyMs": 3600000, "query": "..."}
        API->>ES: Persist schedule config on pipeline {id}
        API->>Sched: Register periodic task (interval: everyMs)
        Sched-->>API: Timer active
        API-->>Client: 200 OK (Schedule confirmed)
    end

    %% Phase 2: Execution (Timer Trigger or Manual Run)
    rect rgb(15, 23, 42)
        Note over Sched,ES: Phase 2: Step-by-Step Pipeline Execution
        alt Timer Triggered (everyMs elapsed)
            Sched->>Engine: Trigger scheduled run for {id} with stored query
        else On-Demand Trigger
            Client->>API: POST /api/pipeline/{id}/run<br/>{"query": "..."}
            API->>Engine: Trigger immediate run for {id}
        end

        Engine->>ES: Fetch pipeline definition & ordered steps
        ES-->>Engine: Steps list (e.g., search -> rerank -> llm -> transform)

        loop For Each Step in Pipeline
            Engine->>Services: Invoke component with query + prior step output
            alt Retrieval / Tag Step
                Services->>ES: Execute BM25, kNN, hybrid RRF, or tag aggregation
                ES-->>Services: Hits / tag counts
            else LLM / Benchmark / Embedding Step
                Services->>Ollama: Chat completion, embedding, or speed probe
                Ollama-->>Services: Model output / latency metrics
            end
            Services-->>Engine: Step result + execution duration (ms)
        end

        Engine->>ES: Persist run record & diff against previous run
        ES-->>Engine: Run history saved
    end

    %% Phase 3: Inspection & Cancellation
    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 3: Run History Diff & Schedule Management
        opt Manual Run Caller
            Engine-->>API: Full step-by-step JSON & timing breakdown
            API-->>Client: 200 OK (Result JSON)
        end

        Client->>API: GET /api/pipeline/{id}/runs?limit=5
        API->>ES: Query historical runs & run-to-run diffs
        ES-->>API: Stored runs + delta comparison
        API-->>Client: 200 OK (Run history)

        opt Disable Timer
            Client->>API: DELETE /api/pipeline/{id}/schedule
            API->>Sched: Cancel periodic task for {id}
            API->>ES: Mark schedule disabled
            API-->>Client: 200 OK
        end
    end
```
