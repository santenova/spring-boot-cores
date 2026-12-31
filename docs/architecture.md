# tactical-core architecture

How the pieces fit, one diagram per area, each followed by the table that carries what a picture
cannot. Read it top to bottom, or jump to the one you need.

A solid arrow is a call the caller waits for, a dotted arrow is a side effect or a reference, and a
cylinder is a store.

## Contents

| Diagram | The question it answers |
| --- | --- |
| [System architecture](#system-architecture) | which process talks to which, and over what |
| [Search and ingest](#search-and-ingest) | how a document becomes a vector, and a query becomes a cited answer |
| [LLM routing and telemetry](#llm-routing-and-telemetry) | which host answers, and who records what it cost |
| [Tool containers](#tool-containers) | how a CLI runs behind an allowlist |
| [Compose overlays](#compose-overlays) | what each start.sh flag changes |
| [Session gateway](#session-gateway) | how a request is let in, and as whom |
| [Persona network](#persona-network) | how one prompt becomes a plan, subtasks and one answer |
| [Idea pipeline](#idea-pipeline) | how ideas are generated, searched and expanded |
| [Scheduled pipelines](#scheduled-pipelines) | how a pipeline runs on a timer and keeps its history |

---

## System architecture

One Spring Boot service owns every behaviour. The stack around it adds what a process cannot do for
itself: a proxy that terminates TLS, an identity provider, the two dependencies and the tool
containers.

```mermaid
graph TB
    subgraph client["Client and UI"]
        UI["Web UI<br/>/ and /chat"]
        CLI["Shell scripts and curl<br/>scripts/tactical"]
        WS["Telemetry dashboard"]
    end

    subgraph edge["Edge (Docker Compose)"]
        Nginx["nginx<br/>:80 / :443"]
        Keycloak["Keycloak OIDC<br/>:8081"]
    end

    subgraph app["Spring Boot 3 / Java 21"]
        KeyFilter["ApiKeyFilter<br/>keys and per-minute limits"]
        SessionFilter["SessionFilter<br/>enforce or observe"]
        Controllers["Controllers<br/>/api/*"]
        Socket["TelemetrySocket<br/>WS /ws/telemetry"]
        Services["Services<br/>Search, RAG, Ingest, Cores, Pipeline, Network"]
        Router["LlmRouter and PersonaService"]
    end

    subgraph infra["Data, models and tools"]
        ES[("Elasticsearch 8<br/>BM25, kNN vectors, logs")]
        Ollama["Ollama host<br/>OpenAI-compatible /v1"]
        Tools["Tool wrappers<br/>es-cli-http:8090, think-http:8091"]
    end

    UI --> Nginx
    CLI --> Nginx
    Nginx <-->|"session check"| Keycloak
    Nginx -->|"/v1/*"| Ollama
    Nginx -->|"/*"| KeyFilter --> SessionFilter --> Controllers
    WS <--> Socket
    Controllers --> Services
    Services --> Router
    Services --> ES
    Services --> Tools
    Router --> Ollama
    Socket -.->|"live events"| Services
```

One call, end to end: nginx asks Keycloak whether the session still holds, then proxies on. The API
key filter admits the key and limits it per minute, the session filter refuses a call with no session
when the gateway is enforced, and only then does the controller run. The controller asks a service,
the service asks Elasticsearch, the tool registry or the router, and the router spends the call on
the fastest host, recording its tokens.

| Layer | Owns | Never does |
| --- | --- | --- |
| nginx | TLS, the edge check against /internal/session/validate, the /v1 route to Ollama | business logic, or a call of its own |
| Keycloak | who a person is, the roles, when the session expires | store what the app searched |
| The service | every behaviour: ingest, search, RAG, personas, the network, pipelines, keys, usage | hold model weights |
| Elasticsearch | documents, vectors, the network trail, ideas, usage records, keys, sessions | call a model |
| Ollama (or any /v1 host) | completions and embeddings | know what a document is |
| Tool containers | the two CLIs, behind HTTP wrappers the registry calls | open a port to the network |

---

## Search and ingest

Ingest turns four kinds of source into vector-enabled knowledge cores (`knowledge_core_*`): existing
Elasticsearch indices, uploaded files (CSV, NDJSON, JSON), remote URLs and S3 object profiles.
Search reads them back with BM25, kNN, or both fused by Reciprocal Rank Fusion.

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant IngestAPI as Ingest and Cores API<br/>/api/ingest*, /api/cores*
    participant SearchAPI as Search and RAG API<br/>/api/search, /api/rag/*
    participant IngestSvc as IngestService and IndexService
    participant EmbedSvc as EmbeddingService
    participant SearchSvc as SearchService and RagService
    participant Ollama as Ollama host<br/>/v1/embeddings, /v1/chat
    participant ES as Elasticsearch<br/>knowledge_core_*

    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 1 - ingest and index
        Client->>IngestAPI: POST /api/ingest, or /file, /http, /s3, /jobs
        IngestAPI->>IngestSvc: parse records, infer the mapping, shape the fields<br/>array, idField, include, exclude, dryRun
        opt not a dry run
            IngestSvc->>ES: ensure the index and its dense_vector field
            opt embed=true
                IngestSvc->>EmbedSvc: batch the text (INGEST_BATCH_SIZE, 10000)
                EmbedSvc->>Ollama: POST /v1/embeddings, nomic-embed-text
                Ollama-->>EmbedSvc: dense vectors, 768 dimensions by default
                EmbedSvc-->>IngestSvc: vectors attached to the records
            end
            IngestSvc->>ES: bulk index into knowledge_core_{name}
            ES-->>IngestSvc: bulk status, and one line in /api/ingest/log
        end
        IngestSvc-->>IngestAPI: mapping and import summary
        IngestAPI-->>Client: 200, the records indexed or the schema a dry run inferred
    end

    rect rgb(15, 23, 42)
        Note over Client,ES: Phase 2 - retrieve, fuse, cite
        Client->>SearchAPI: POST /api/rag/chat, or /api/search<br/>query, mode=hybrid, k=5, persona
        SearchAPI->>SearchSvc: run the retrieval in the mode asked for
        par lexical, BM25
            SearchSvc->>ES: match and multi-match text query
            ES-->>SearchSvc: top-k lexical hits
        and semantic, kNN
            SearchSvc->>EmbedSvc: embed the query
            EmbedSvc->>Ollama: POST /v1/embeddings
            Ollama-->>EmbedSvc: the query vector
            SearchSvc->>ES: approximate kNN vector search
            ES-->>SearchSvc: top-k vector hits
        end
        SearchSvc->>SearchSvc: fuse both rankings with Reciprocal Rank Fusion
        opt RAG synthesis, /api/rag/chat or /synthesize
            SearchSvc->>Ollama: POST /v1/chat/completions<br/>persona instructions and the numbered chunks
            Ollama-->>SearchSvc: a grounded answer citing the hits it used
        end
        SearchSvc-->>SearchAPI: ranked hits and the synthesized answer
        SearchAPI-->>Client: 200, the answer, the citations, the hit metadata
    end
```

| Concern | Where it is set | What it does |
| --- | --- | --- |
| Source | /api/ingest, /ingest/file, /ingest/http, /ingest/s3, /ingest/jobs | topic queries over existing indices, multipart or raw files, remote URLs, S3 tenant profiles, and background jobs |
| Shaping | dryRun, array, idField, include, exclude, idMode=create, recreate | infers the mapping on the fly; dryRun=true answers the schema and writes nothing |
| Retrieval | mode: text, knn, hybrid | hybrid runs the two queries and fuses the rankings, so no score normalization is needed |
| Analytics | /api/search/tags, /summary, /keywords, /questions, /gaps, /inventory | tag drilldowns, corpus coverage gaps, and the export at GET /api/export/cores/{name} |

---

## LLM routing and telemetry

Four services decide which host answers and what the answer cost: `LlmEndpoints` holds the registry,
`LlmSpeedTest` ranks it, `LlmRouter` spends a call on it, and `TokenUsage` records it.

```mermaid
flowchart LR
    subgraph registry["Endpoint registry (LlmEndpoints)"]
        EP1["ollama-host<br/>host.docker.internal:11434"]
        EP2["ollama-docker<br/>ollama:11434"]
        EP3["ollama-proxy, ollama-ngrok<br/>external /v1 URLs"]
    end

    subgraph control["Routing and governance"]
        Speed["LlmSpeedTest<br/>POST /api/llm/speed-test"]
        Bench["Embedding benchmark<br/>POST /api/llm/embeddings/benchmark"]
        Router["LlmRouter<br/>POST /api/llm/route"]
        Budget["TokenUsage and budget<br/>BUDGET_MODE: warn or enforce"]
    end

    subgraph observe["Live telemetry"]
        Feed["TelemetryFeed"]
        Socket["WS /ws/telemetry<br/>GET /api/telemetry"]
        Usage["GET /api/llm/usage"]
    end

    Speed -->|"probes and ranks"| registry
    Bench -->|"times each embedding model"| registry
    registry -->|"active or fastest host"| Router
    Router --> Budget
    Budget -->|"prompt and completion tokens"| Usage
    Router -.->|"one event per call"| Feed
    Feed --> Socket
```

| Piece | What it decides | Where you read it |
| --- | --- | --- |
| Registry | which hosts exist, which one is active, its daily cap | GET /api/llm/endpoints |
| Speed test | the ranking, fastest probe first, kept between runs | GET /api/llm/fastest |
| Router | the host a call goes to now, with a fallback per failed host | the answer of any model call |
| Budget | warn, or refuse with 429 once the day's tokens are spent | /api/llm/usage and /api/telemetry |

---

## Tool containers

Two CLI containers sit beside the stack: **es-cli**, the schema-aware Elasticsearch CLI, and **think**,
the prompt-driven reasoning CLI. Each is reachable only through a small HTTP wrapper on loopback, so
the tool registry and the persona network can call it without a shell of their own.

```mermaid
flowchart LR
    Client["Client or persona network"] -->|"POST /api/tools/{id}/run"| Registry["Tool registry<br/>custom tools controller"]
    Registry -->|"http://es-cli-http:8090/run"| ESWrap["es-cli-http<br/>127.0.0.1:8090"]
    Registry -->|"http://think-http:8091/run"| ThinkWrap["think-http<br/>127.0.0.1:8091"]

    subgraph guard["Wrapper security boundary"]
        ESWrap -->|"allowlist"| ESCheck{"safe flags?<br/>--es-url refused"}
        ThinkWrap -->|"allowlist"| ThinkCheck{"safe flags?<br/>--interactive refused"}
    end

    ESCheck -->|"valid"| ESCLI["es-cli process"]
    ESCLI --> ES[("stack Elasticsearch")]
    ESCheck -->|"400"| Reject1["refused before it runs"]

    ThinkCheck -->|"valid"| ThinkCLI["think process"]
    ThinkCLI --> Ollama["Ollama host"]
    ThinkCheck -->|"400"| Reject2["refused before it runs"]
```

| Boundary | Refuses | Why |
| --- | --- | --- |
| es-cli-http | --es-url, and any flag it does not list | a run must read this stack's cluster, never another |
| think-http | --interactive, --save, --es-url | a person at a terminal, or a session and a cluster, are not a tool call |
| Both | a body that is not JSON, and no arguments at all | the answer names the shape to send instead of starting a process |

---

## Compose overlays

The base stack runs the app, Elasticsearch, Ollama, Keycloak and the two wrappers on an internal
network. `./start.sh` layers one overlay per variation on top of it.

```mermaid
graph TB
    subgraph external["Host and external network"]
        HostUser["Local host, browser"]
        LAN["LAN devices<br/>0.0.0.0"]
        HostOllama["Local Ollama<br/>127.0.0.1:11434"]
        GPU["NVIDIA card<br/>Linux or WSL2"]
    end

    subgraph base["Base stack (docker/docker-compose.yml)"]
        Nginx["nginx<br/>host 80, 443"]
        App["app: tactical-core<br/>host 8080"]
        ES[("elasticsearch<br/>host 9200, es-data volume")]
        KC["keycloak<br/>host 8081, keycloak-data volume"]
        Ollama["ollama<br/>internal :11434, ollama volume"]
        Wrappers["tool wrappers<br/>es-cli-http:8090, think-http:8091"]
        OneShot["one-shot jobs<br/>certs, ollama-pull"]
    end

    subgraph overlays["Overlays (./start.sh flags)"]
        OAuth["--auth<br/>docker-compose.auth.yml"]
        OGPU["--gpu<br/>docker-compose.gpu.yml"]
        OLAN["--lan<br/>docker-compose.lan.yml"]
        OProd["--prod<br/>docker-compose.prod.yml"]
    end

    HostUser -->|"80, 443"| Nginx
    HostUser -.->|"8080, 9200, 8081<br/>direct in development"| App
    Nginx -->|"/v1/*"| Ollama
    Nginx -->|"/*"| App
    App --> ES
    App --> Ollama
    App --> Wrappers
    App -.->|"host.docker.internal:11434"| HostOllama
    OneShot -.->|"TLS pair, pulled models"| Nginx
    Nginx <-->|"auth subrequest"| KC

    OAuth ==>|"SESSION_ENABLED=true<br/>and SESSION_MODE"| App
    OGPU ==>|"passes the card through"| Ollama
    GPU -.-> Ollama
    OLAN ==>|"publishes 0.0.0.0:11434"| Ollama
    LAN -.->|"direct, unauthenticated"| Ollama
    OProd ==>|"gateway on, !reset<br/>unpublishes 8090 and 8091"| Wrappers
```

| Flag | File | What it changes | Use it for |
| --- | --- | --- | --- |
| none | docker-compose.yml | ollama stays on internal DNS, so a local Ollama keeps 11434; the two wrappers bind to 127.0.0.1 | development, and verify.sh from the host |
| --auth | docker-compose.auth.yml | SESSION_ENABLED=true, SESSION_MODE from the shell (enforce or observe) | Keycloak login, key rotation, the audit trail |
| --gpu | docker-compose.gpu.yml | the host's NVIDIA reservation on the ollama service | a GPU host, Linux or WSL2 |
| --lan | docker-compose.lan.yml | publishes ollama on 0.0.0.0:11434 | sharing the container's daemon on a trusted network |
| --prod | docker-compose.prod.yml | gateway on, and !reset tags (Compose 2.24+) take the wrapper ports away | a deployment where every way in is nginx over HTTPS |

---

## Session gateway

With `--auth` or `--prod` on, nginx authenticates before it proxies, for the API and for Ollama's
`/v1` alike. It asks the app at `GET /internal/session/validate` and delegates the login to Keycloak.

```mermaid
sequenceDiagram
    autonumber
    actor User as client or browser
    participant Nginx as nginx<br/>:80, :443
    participant App as Spring Boot<br/>session controller
    participant KC as Keycloak OIDC<br/>:8081
    participant ES as Elasticsearch<br/>sessions, audit trail
    participant Ollama as Ollama host<br/>/v1

    rect rgb(30, 41, 59)
        Note over User,ES: Phase 1 - the first request, and the subrequest that decides
        User->>Nginx: HTTPS request
        Nginx->>App: auth_request GET /internal/session/validate
        App->>ES: look the session up, read SESSION_MODE
        alt no valid session, and enforce
            ES-->>App: missing or invalid
            App-->>Nginx: 401
            Nginx-->>User: 302 to /api/session/login
        else observe
            ES-->>App: anonymous identity
            App->>ES: write the request to the audit trail
            App-->>Nginx: 200, let it through
        end
    end

    rect rgb(15, 23, 42)
        Note over User,ES: Phase 2 - the Keycloak handshake
        User->>Nginx: GET /api/session/login
        Nginx->>App: forward the login
        App-->>User: 302 to the Keycloak endpoint
        User->>KC: authenticate
        KC-->>User: 302 to /api/session/callback?code=...
        User->>Nginx: GET /api/session/callback?code=...
        Nginx->>App: forward the callback
        App->>KC: exchange the code for tokens
        KC-->>App: identity, roles, expiry
        App->>ES: create the session and its audit entry
        ES-->>App: stored
        App-->>User: 302 to /, with the session cookie
    end

    rect rgb(30, 41, 59)
        Note over User,Ollama: Phase 3 - authenticated traffic
        User->>Nginx: an authenticated request, /api/* or /v1/*
        Nginx->>App: GET /internal/session/validate
        App->>ES: verify the session, log the event
        ES-->>App: valid
        App-->>Nginx: 200
        alt the path starts with /v1/
            Nginx->>Ollama: proxy to the model host
            Ollama-->>Nginx: the model response
        else every other path
            Nginx->>App: proxy to the service
            App-->>Nginx: the API or UI response
        end
        Nginx-->>User: 200
    end
```

| Path | Who may call it | What it does |
| --- | --- | --- |
| /api/session/login, /callback | anyone | starts and finishes the OIDC login; a stale or reused state is refused with 401 |
| /api/session/status | the caller | who you are, the roles, the expiry, the csrf token and the mode; never the key |
| /internal/session/validate | nginx, with X-Internal-Token | the decision nginx proxies on; nginx answers 404 for /internal from outside |
| /api/session/sessions, /audit | administrators | the sessions and the trail, filterable by user and outcome |

---

## Persona network

`POST /api/network/chat` decomposes a prompt into a plan, routes each subtask to the persona fitted to
it, lets it read the cores or call a tool, and merges the answers into one cited response.

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Network controller<br/>/api/network/chat
    participant Net as Network orchestrator
    participant ES as Elasticsearch<br/>cores, state, logs
    participant Tools as Tool containers<br/>es-cli-http, think-http
    participant Router as LlmRouter and PersonaService
    participant Ollama as Ollama host<br/>/v1/chat/completions

    Client->>API: POST /api/network/chat<br/>prompt, conversationId, endpoint
    API->>Net: start the turn

    opt a conversation that already exists
        Net->>ES: load its state
        ES-->>Net: the earlier turns
    end

    rect rgb(30, 41, 59)
        Note over Net,Ollama: Phase 1 - plan
        Net->>Router: ask for an execution plan (NETWORK_MODEL)
        Router->>Ollama: decompose the prompt, assign personas
        Ollama-->>Router: subtasks, tools, personas
        Router-->>Net: the plan
        Net->>ES: one plan entry in /api/network/log
    end

    rect rgb(15, 23, 42)
        Note over Net,Ollama: Phase 2 - one subtask at a time
        loop each subtask of the plan
            opt it needs evidence
                Net->>ES: hybrid RRF search
                ES-->>Net: ranked chunks
            end
            opt it is bound to a tool
                Net->>Tools: POST /run
                Tools-->>Net: the CLI's output
            end
            Net->>Router: answer it in that persona's voice
            Router->>Ollama: chat completion, pinned or fastest host
            Ollama-->>Router: the subtask answer and its citations
            Router-->>Net: the result
        end
    end

    rect rgb(30, 41, 59)
        Note over Net,Ollama: Phase 3 - merge, and keep the trail
        Net->>Router: merge the subtask answers
        Router->>Ollama: synthesize one cited answer
        Ollama-->>Router: the merged answer
        Router-->>Net: the final output
        Net->>ES: conversation state, and any project manifests
    end

    Net-->>API: the answer, with its telemetry metadata
    API-->>Client: 200, the answer, the citations, the conversation id
```

| Rule | What it means |
| --- | --- |
| The vital list | the personas nearest the request, up to tactical.network.vital-list (100 by default), at least two |
| The host | the fastest host the speed test found, never a slow one just because it is active; endpoint pins a turn to one host |
| The pass | a persona that lacks the expertise or the evidence ends with a PASS line naming the voice that should take it; a short answer to a complex step is passed on, at most tactical.network.max-passes times, never back to the voice that just answered |
| The version | prompt_fingerprint, run_version and evolution_generation name the generation a turn belongs to; a turn that wrote manifests opens a new run version |

---

## Idea pipeline

Three stages over one prompt: generate a list, search the list, expand what is worth expanding. Every
record is filed under the run version of that prompt, so a rerun adds a generation instead of
overwriting one.

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Ideas controller<br/>/api/network/ideas*
    participant Service as Idea and network service
    participant Router as LlmRouter and EmbeddingService
    participant Ollama as Ollama host<br/>/v1/chat, /v1/embeddings
    participant ES as Elasticsearch<br/>versioned idea store

    rect rgb(30, 41, 59)
        Note over Client,ES: Stage 1 - generate
        Client->>API: POST /api/network/ideas<br/>prompt, count (100 by default)
        API->>Service: open a run
        Service->>Router: ask for N distinct ideas, in batches
        Router->>Ollama: chat completion (NETWORK_MODEL)
        Ollama-->>Router: the ideas
        opt vector indexing
            Router->>Ollama: POST /v1/embeddings
            Ollama-->>Router: the idea vectors
        end
        Service->>ES: file each batch as it is written, under runVersion
        ES-->>Service: stored
        Service-->>API: the ideas, and the run version
        API-->>Client: 200, runVersion and the ideas
    end

    rect rgb(15, 23, 42)
        Note over Client,ES: Stage 2 - search that run
        Client->>API: POST /api/network/ideas/search<br/>prompt, runVersion, limit
        API->>Service: query the stored run
        opt semantic or hybrid query
            Service->>Router: embed the query
            Router->>Ollama: POST /v1/embeddings
            Ollama-->>Router: the query vector
        end
        Service->>ES: search the ideas of that runVersion
        ES-->>Service: the matching ideas
        Service-->>API: the ranked subset, filed as a search record
        API-->>Client: 200, the hits
    end

    rect rgb(30, 41, 59)
        Note over Client,ES: Stage 3 - expand
        Client->>API: POST /api/network/ideas/expand<br/>prompt, runVersion, steps (100 by default)
        API->>Service: open the expansion loop
        loop each idea without an expansion, up to steps
            Service->>ES: read the idea
            Service->>Router: write it out
            Router->>Ollama: chat completion (expansion prompt)
            Ollama-->>Router: the manifest, its requirements and its plan
            Service->>ES: file the expansion under the idea id
        end
        Service-->>API: the summary and the artifacts
        API-->>Client: 200, the expanded ideas and the manifests
    end
```

| Record | Written by | Read back with |
| --- | --- | --- |
| run | a generate call | GET /api/network/ideas?recordType=run, and /api/network/ideas/versions for the lineage |
| idea | a generate call, one per idea | GET /api/network/ideas/{id}, which carries the run it belongs to |
| search | a search call, beside the ideas it matched | the same list, filtered by record type |
| expansion | an expand call, one per idea | the idea's own record |

An idea that already has an expansion is skipped unless replace is true, so a large set is resumed
rather than repeated. The Idea family tree on the documentation page draws the versions this store
holds.

---

## Scheduled pipelines

A pipeline chains retrieval, reranking, an LLM step and a transform into one stored definition. It runs
on demand, or on a timer: the two benchmark pipelines are seeded with an hourly schedule already on,
which is what keeps the endpoint ranking fresh.

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Pipeline controller<br/>/api/pipeline/*
    participant Sched as Pipeline scheduler
    participant Engine as Execution engine
    participant Services as Domain services<br/>search, rerank, llm, benchmark
    participant Ollama as Ollama host<br/>/v1
    participant ES as Elasticsearch<br/>definitions, cores, run log

    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 1 - register the schedule
        Client->>API: POST /api/pipeline/{id}/schedule<br/>enabled, everyMs, query
        API->>ES: store the schedule on the pipeline
        API->>Sched: register the periodic task
        Sched-->>API: the timer is live
        API-->>Client: 200, the next run is due
    end

    rect rgb(15, 23, 42)
        Note over Sched,ES: Phase 2 - one run, step by step
        alt the timer elapsed
            Sched->>Engine: run {id} with the stored query
        else someone asked
            Client->>API: POST /api/pipeline/{id}/run<br/>query
            API->>Engine: run {id} now
        end
        Engine->>ES: read the definition and its ordered steps
        ES-->>Engine: search, rerank, llm, transform
        loop each step
            Engine->>Services: call the component with the query and the step before
            alt a retrieval or tag step
                Services->>ES: BM25, kNN, hybrid RRF or a tag aggregation
                ES-->>Services: hits, or tag counts
            else an LLM, embedding or benchmark step
                Services->>Ollama: a completion, an embedding or a probe
                Ollama-->>Services: the output, or the timings
            end
            Services-->>Engine: the step result, and how long it took
        end
        Engine->>ES: store the run, diffed against the one before
    end

    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 3 - read the history, or switch the timer off
        opt the run was asked for by hand
            Engine-->>API: every step output and its time
            API-->>Client: 200, the result
        end
        Client->>API: GET /api/pipeline/{id}/runs?limit=5
        API->>ES: the stored runs and their diffs
        ES-->>API: the history
        API-->>Client: 200, the runs
        opt switch the timer off
            Client->>API: DELETE /api/pipeline/{id}/schedule
            API->>Sched: cancel the task
            API->>ES: mark the schedule off, keep the runs
            API-->>Client: 200
        end
    end
```

| Call | What it does |
| --- | --- |
| POST /api/pipeline/{id}/run | one run now, answered with every step output and its time |
| POST /api/pipeline/{id}/schedule | the same run on a timer: enabled, everyMs, the query and its next slot |
| GET /api/pipeline/{id}/runs | the stored runs, each diffed against the run before it |
| DELETE /api/pipeline/{id}/schedule | the timer off; the runs it already made stay |

---

Back to the [documentation index](README.md), or the [project README](../README.md).
