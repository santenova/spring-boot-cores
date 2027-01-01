# tactical-core

Spring Boot port of the Tactical knowledge core: ingest documents out of Elasticsearch into vector
knowledge cores, search them with BM25, kNN or hybrid RRF, and synthesise cited answers through an
OpenAI-compatible Ollama endpoint. Chat takes a persona, a pipeline chains the same steps, and the
whole stack runs in Docker Compose behind nginx, with Keycloak and two tool containers beside it.

| Where | What |
| --- | --- |
| http://localhost:8080 | the API |
| http://localhost:8080/ | every endpoint as one table, a TEST link per row, the live telemetry card at the top with the service cards beside it, and the button that puts those cards away |
| http://localhost:8080/chat | the chat page: host, model, voice, thread |
| http://localhost:8080/swagger-ui.html | the API as Swagger UI: every operation with its parameters and a TRY IT OUT button |
| http://localhost:8080/api/help?format=text | every call of this page as a copy-paste curl sheet |
| https://localhost/ | the same API behind nginx, where a session is required |
| docs/README.md | the documentation menu: one link per area, and the reference in one file |
| docs/architecture.md | the architecture diagrams: the stack, search and ingest, routing, the tools, the overlays, the session gateway, the network, ideas and pipelines |
| docs/use-cases.md | the business use cases the service fits: who it is for, the job it replaces, the calls that carry it and what each one needs before it ships |
| docs/endpoints/*.md | the API reference, one file per area |
| docs/endpoints/full-api-reference.md | every call, the conventions and the at-a-glance table in one file |

## Menu

Four ways in: bring it up, understand it, call it, keep it running.

| Start here | Understand it | Call it | Operate it |
| --- | --- | --- | --- |
| [Quick start](#quick-start)<br/>[Requirements](#requirements)<br/>[Build and run](#build-and-run)<br/>[The Gradle build chain](#the-gradle-build-chain)<br/>[Docker Compose](#docker-compose)<br/>[Configuration](#configuration) | [System architecture](#system-architecture)<br/>[Key concepts](#key-concepts)<br/>[Key features](#key-features)<br/>[Project structure](#project-structure)<br/>[Architecture diagrams](docs/architecture.md)<br/>[Use cases](docs/use-cases.md) | [API](#api)<br/>[Recipes](#recipes)<br/>[Pipelines](#pipelines)<br/>[Tool containers over HTTP](#tool-containers-over-http)<br/>[Seed the network](#seed-the-network) | [Scripts](#scripts)<br/>[Verify](#verify)<br/>[Sample data](#sample-data)<br/>[Posting a file](#posting-a-file)<br/>[Troubleshooting](#troubleshooting) |

## System architecture

One Spring Boot service owns every behaviour, and the stack around it adds what a process cannot
do for itself: a proxy that terminates TLS, an identity provider, the two dependencies, and the
tool containers. The diagram is the whole deployment - what talks to what, and over which port.

```mermaid
graph TB
    subgraph Client["Client and UI"]
        UI["Web UI<br/>/ API catalog · /chat"]
        CLI["Shell scripts and curl<br/>scripts/tactical · think.sh · es-cli.sh"]
        WSC["Telemetry dashboard<br/>(live tokens)"]
    end

    subgraph Edge["Edge (Docker Compose)"]
        Nginx["nginx<br/>:80 / :443"]
        Keycloak["Keycloak OIDC<br/>:8081"]
    end

    subgraph App["Spring Boot 3 / Java 21"]
        KeyFilter["ApiKeyFilter<br/>keys · per-minute limits"]
        SessionFilter["SessionFilter<br/>enforce or observe"]
        Controllers["Controllers<br/>/api/*"]
        Socket["TelemetrySocket<br/>WS /ws/telemetry"]
        Services["Services<br/>Search · RAG · Ingest · Cores · Pipeline · Network"]
        Router["LlmRouter + LlmEndpoints<br/>fastest host · pins · daily caps"]
        Usage["TokenUsage<br/>one record per call"]
    end

    subgraph Data["Data, models and tools"]
        ES[("Elasticsearch 8<br/>BM25 · kNN vectors · logs · ideas")]
        Ollama["Ollama or any OpenAI-compatible host<br/>/v1"]
        Registry["Tool registry<br/>custom HTTP tools"]
        EsCli["es-cli-http :8090"]
        Think["think-http :8091"]
    end

    UI --> Nginx
    CLI --> Nginx
    WSC <--> Socket
    Nginx <-->|"/api/session/*, validate"| Keycloak
    Nginx -->|"/v1/*"| Ollama
    Nginx -->|"/*"| KeyFilter --> SessionFilter --> Controllers
    Controllers --> Services
    Services --> Router
    Router --> Ollama
    Router --> Usage
    Usage -.->|live events| Socket
    Services --> ES
    Services --> Registry
    Registry --> EsCli
    Registry --> Think
    EsCli --> ES
    Think --> Ollama
    Think --> ES
```

The same diagram and eight more - search and ingest, routing and telemetry, the tool containers, the
overlays, the session gateway, the network, ideas and the pipelines - are in
[docs/architecture.md](docs/architecture.md), each with the table that carries the detail.

**One call, end to end.** A request reaches nginx, which asks Keycloak whether the session is still
valid and proxies on. In the service the API key filter admits the key and limits it per minute, the
session filter refuses a call with no session when the gateway is enforced, and only then does the
controller run. The controller asks a service, the service asks Elasticsearch, the tool registry or
the router, and the router spends the call on the fastest host the speed test found, recording its
input and output tokens. That record is both the usage log behind /api/llm/usage and the frame the
WebSocket pushes to the dashboard.

**What each layer owns.**

| Layer | Owns | Never does |
| --- | --- | --- |
| nginx | TLS, the certificate, the edge check against /internal/session/validate, the /v1 route to Ollama | business logic, or a call of its own |
| Keycloak | who a person is, the roles, the session's expiry | store what the app searched |
| The service | every behaviour: ingest, search, RAG, personas, the network, pipelines, keys, usage | hold model weights |
| Elasticsearch | documents, vectors, the network trail, ideas, usage records, keys, sessions | call a model |
| Ollama (or any /v1 host) | completions and embeddings | know what a document is |
| Tool containers | the two CLIs, behind HTTP wrappers the registry calls | open a port to the network |

**The same shape without Docker.** Run the jar, point OLLAMA_BASE_URL and the Elasticsearch endpoints
in application.yml at whatever serves them, and every box except nginx, Keycloak and the tool
containers still applies; the two filters are off by default there.

## Key concepts

Eight words carry the whole design. Learn these and every endpoint reads as one of them.

```mermaid
graph TB
    subgraph Knowledge["Knowledge"]
        DOC["Document<br/>title · url · snippet · tags"]
        VEC["Vector<br/>dense_vector · cosine"]
        CORE["Core<br/>knowledge_core_NAME"]
        DOC --> CORE
        VEC --> CORE
    end

    subgraph Voices["Voices"]
        PER["Persona<br/>name · instruction · directive"]
        TURN["Network turn<br/>plan · handoffs · merge"]
        PER --> TURN
    end

    subgraph Motion["Work"]
        ING["Ingest<br/>expand · search · tag · embed"]
        PIPE["Pipeline<br/>steps · schedule"]
        ING --> CORE
        PIPE --> ING
    end

    subgraph Spend["Cost"]
        EP["Endpoint<br/>host · models · daily cap"]
        USE["Usage record<br/>operation · tokens · key"]
        EP --> USE
    end

    CORE --> TURN
    TURN --> EP
    PIPE --> EP
```

| Concept | What it is | Where it lives |
| --- | --- | --- |
| Document | one unit of knowledge: a title, a url, a snippet and the tags it matched | inside a core |
| Vector | the document's embedding, written into the core's dense_vector field | inside a core |
| Core | an index of documents built for one subject, named knowledge_core_NAME | Elasticsearch |
| Persona | a voice with an instruction: the Marine Biologist, the coordinator | knowledge_personas |
| Network turn | one request planned into subtasks, answered by personas, merged into one answer | knowledge_network_log |
| Pipeline | a stored chain of steps - search, rerank, llm, transform - run on demand or on a timer | knowledge_pipelines |
| Endpoint | an OpenAI-compatible host with a chat model, an embedding model and a daily cap | the endpoint index |
| Usage record | one line per model call: operation, model, key, input and output tokens | the usage log |

Two more, once access is on: a **key** (who may call, and how often) and a **session** (who a person
is, for how long).

## Key features

Everything the service does, grouped by the job it does for you.

```mermaid
graph TB
    ROOT["tactical-core"]
    ROOT --> A["Retrieval<br/>BM25 · kNN · hybrid RRF<br/>tag navigation · inventory"]
    ROOT --> B["Answering<br/>RAG with citations<br/>personas · chat · streaming"]
    ROOT --> C["Orchestration<br/>persona network<br/>pipelines and schedules"]
    ROOT --> D["Ideas<br/>batched generation · search<br/>expansion · versioned lineage"]
    ROOT --> E["Ingestion<br/>Elasticsearch · files · URLs · S3<br/>background jobs · relevance pass"]
    ROOT --> F["Operations<br/>endpoint index and speed test<br/>usage · telemetry socket · budgets"]
    ROOT --> G["Access<br/>API keys and per-minute limits<br/>Keycloak sessions · CSRF"]
    ROOT --> H["Developer surface<br/>API page · Markdown reference<br/>Swagger UI · curl sheet · CLIs"]
```

| Feature | What you get |
| --- | --- |
| Hybrid retrieval | one call searches BM25, kNN or both with RRF, scoped by tags or by core |
| Cited answers | RAG over the retrieved documents, every claim naming the id it came from |
| Persona network | a prompt planned into bounded subtasks, each answered by the persona best fitted to it, then merged |
| Versioned ideas | ideas generated in batches, searched, expanded into plans, and filed under a run version with its lineage |
| Pipelines | the same steps as one stored chain, run on demand or every hour, with each run diffed against the one before |
| Ingestion | a core built from indices, uploaded files, URLs or S3 objects, with a relevance pass and resumable jobs |
| Cost control | per-key limits, a daily cap per endpoint, and the tokens of every call in one log |
| Access | API keys for machines, Keycloak sessions for people, both enforced in front of every /api path |
| Developer surface | the API page, the Markdown reference, Swagger UI, the curl sheet and the two CLI containers |

## Quick start

    # 1  the two dependencies
    ollama serve &
    ollama pull llama3
    ollama pull nomic-embed-text

    mkdir -p ./es-data
    docker run --rm -p 9200:9200 -e discovery.type=single-node -e xpack.security.enabled=false \
      -v "$PWD/es-data:/usr/share/elasticsearch/data" \
      docker.elastic.co/elasticsearch/elasticsearch:8.15.0 &

    # 2  build and run
    mvn -q clean package
    java -jar target/tactical-core-0.1.0.jar &

    # 3  documents and personas, so there is something to search and someone to answer as
    scripts/import-samples.sh

    # 4  the whole pipeline, one PASS or FAIL per step
    scripts/verify.sh

Or the whole stack in one command, which pulls the models itself:

    ./start.sh --build
    curl -s http://localhost:8080/api/health
    open http://localhost:8080

## Requirements

| What | Why | Check |
| --- | --- | --- |
| JDK 21 or newer | both builds target 21; lower java.version and languageVersion for 17 | java -version |
| Maven 3.9 or newer, or Gradle 8.7 or newer | either one builds the jar; one of the two is enough | mvn -v or gradle -v |
| Ollama | chat and embeddings over its OpenAI-compatible API | curl http://localhost:11434/v1/models |
| One chat model, one embedding model | every ingest and answer calls both | ollama list |
| Elasticsearch 8.x | the source documents and the knowledge cores | curl http://localhost:9200 |

The API key is optional for a local Ollama, but the client always sends a Bearer token, so the
default is the placeholder "ollama". Any OpenAI-compatible key works the same way.

## Build and run

Maven and Gradle both build it, from the same sources, to the same jar:

    mvn -q clean package                       # target/tactical-core-0.1.0.jar
    mvn spring-boot:run                        # the service on :8080

    gradle build                               # build/libs/tactical-core-0.1.0.jar
    gradle bootRun                             # the same service, the same jar
    gradle test                                # the same test suite

    java -jar target/tactical-core-0.1.0.jar   # either jar runs the same way
    killall java                               # stop it again

`pom.xml` and `build.gradle` declare the same thing: the dependencies and their versions, Java 21,
the two resource roots (`src/main/resources` and `sample-data`), the compiler's parameter names and
the executable jar. A dependency added to one belongs in the other, and the Docker image keeps
building with Maven, so the stack is unchanged either way. No wrapper jar is shipped: run
`gradle wrapper` once if you want a `./gradlew` of your own, or keep using the installed `gradle`.

Every setting comes from the environment, with a default in src/main/resources/application.yml:

    OLLAMA_BASE_URL=http://127.0.0.1:11434/v1 ES_URL=http://localhost:9200 \
      java -jar target/tactical-core-0.1.0.jar

### The Gradle build chain

A clean checkout to a running jar is six tasks, and each one has the Maven goal it replaces beside
it, so a machine with either tool walks the same chain to the same artifact.

```mermaid
graph LR
    CLEAN["clean<br/>build/ removed"] --> COMPILE["compileJava"]
    COMPILE --> RES["processResources<br/>+ sample-data"]
    RES --> TEST["test<br/>build/reports/tests"]
    TEST --> JAR["bootJar<br/>build/libs/tactical-core-0.1.0.jar"]
    JAR --> RUN["bootRun<br/>the service on :8080"]
    JAR --> JAVA["java -jar<br/>the same artifact"]
    TEST -.->|a failure stops the jar| STOP["no artifact written"]
```

| Step | Gradle | Maven | What it leaves behind |
| --- | --- | --- | --- |
| clean | gradle clean | mvn clean | build/ removed |
| compile | gradle compileJava | mvn compile | build/classes/java/main |
| resources | gradle processResources | mvn process-resources | the classes, and sample-data/ in the jar's input |
| test | gradle test | mvn test | build/reports/tests/test/index.html, one page per class |
| package | gradle bootJar | mvn package | build/libs/tactical-core-0.1.0.jar, executable |
| run | gradle bootRun | mvn spring-boot:run | the service on :8080 |

    gradle clean build                          # compile, resources, test, bootJar - the whole chain
    gradle build -x test                        # the jar without waiting for the suite
    gradle build --continue                     # every task that can run, the failures collected at the end
    gradle test --tests '*SearchServiceTest'    # one class of the suite
    gradle tasks --all                          # every task this build declares, with its description
    gradle bootJar                              # the jar alone, when the tests already passed
    open build/reports/tests/test/index.html    # the failures, per test

`build` depends on `test`, so a failing test stops it before the jar is written; `bootJar` is the
packaging step on its own, and `java -jar build/libs/tactical-core-0.1.0.jar` runs exactly what the
chain produced. Two things the chain sets for you: `options.parameters = true` in build.gradle, since
Spring reads parameter names off the bytecode and the pom turns the same flag on, and the second
resource root, `sample-data/`, which lands in the jar under its own name so
`classpath:sample-data/personas-export.json` resolves. `gradle.properties` keeps the daemon at 1g of
heap with the build cache on, so a second build redoes only what changed.

## Docker Compose

docker/docker-compose.yml is the development stack. Everything the stack needs lives in docker/,
the sources stay at the root, and one .env at the root overrides any value below.

| Service | Host port | What it is |
| --- | --- | --- |
| app | 8080 | the jar from docker/Dockerfile, both dependencies reached by service name |
| elasticsearch | 9200 | a single node with security off, indices in the es-data volume |
| ollama | - | the model host, its OpenAI-compatible API at /v1, models in the ollama volume; no host port, so an Ollama installed here keeps 11434 |
| ollama-pull | - | a one-shot job that runs before ollama: fills the model volume, then exits |
| nginx | 80, 443 | one HTTPS door: /v1 to Ollama, everything else to the service, HTTP redirected |
| certs | - | a one-shot job: writes a self-signed pair into docker/nginx/certs when there is none |
| keycloak | 8081 | Keycloak in dev mode, admin console at /admin, the realm in the keycloak-data volume |
| es-cli | - | the schema-aware Elasticsearch CLI, kept up for docker compose exec (profile cli) |
| es-cli-http | 127.0.0.1:8090 | that CLI behind a small HTTP endpoint, which the seeded es-cli tool calls |
| think | - | the prompt-driven thinking CLI in docker/think, run with docker compose exec (profile cli) |
| think-http | 127.0.0.1:8091 | the same CLI behind POST /run, for the tool registry |

    ./start.sh --up             # the development stack
    ./start.sh --auth           # with the session gateway on
    ./start.sh --gpu --auth     # a card for Ollama, and the gateway
    ./start.sh --build --prod   # rebuilt, in the production shape
    ./start.sh --logs app       # follow one service
    ./start.sh --stop           # down, the volumes kept
    ./start.sh --scripts        # the scripts of scripts/, one line each
    ./start.sh --run verify     # one of them, its own arguments passed through

With no argument at all start.sh prints that menu instead of starting anything.

| Overlay | Changes | Use it for |
| --- | --- | --- |
| docker/docker-compose.lan.yml | publishes Ollama on 0.0.0.0:11434 | another device on the network |
| docker/docker-compose.prod.yml | unpublishes the two wrappers and turns the gateway on | a deployment |
| docker/docker-compose.auth.yml | SESSION_ENABLED=true, SESSION_MODE from the shell | a session spent on login, sessions or the trail |
| docker/docker-compose.gpu.yml | hands the NVIDIA card to Ollama and to the two thinking-CLI containers; needs the NVIDIA Container Toolkit beside the driver | a GPU host, Linux or WSL2 |

The stack's Ollama has no host port, so it runs beside the Ollama installed on this machine without
a collision: the app calls the container by service name, and 11434 on the host still belongs to the
local install - which is also what the seeded ollama-host endpoint reaches from inside a container.
Nothing reaches the container from the host except through nginx, where a session is required; the
lan overlay is the one way to publish 11434, and it is an exposure, since Ollama has no
authentication of its own.

The prod overlay needs Compose 2.24 or newer for its !reset tags, which take the wrapper mappings
back out; an older release refuses the tag instead of ignoring it.

    docker compose ps
    docker compose logs -f app
    docker compose down            # keeps both volumes, so indices and models stay

### Session gateway

Keycloak is in the stack already; the gateway is one overlay away.

    scripts/keycloak-seed.sh                    # once: the realm, client, role and test user
    ./start.sh --auth                           # or docker compose -f docker/docker-compose.yml \
                                                #    -f docker/docker-compose.auth.yml up -d
    open https://localhost/                     # redirected to the Keycloak login
    scripts/session-check.sh                    # refusals, the redirect, the key, the trail
    scripts/curl-flow.sh                        # the whole login by curl, then real calls

SESSION_MODE=enforce refuses a call without a session; observe lets every call through and writes
it to the trail with whatever identity it presented. The seeded test user is printed by the seed
script. Switching back is ./start.sh --up without --auth.

### A slow model in the container

A container runs the model on the CPU unless it is given a card, and Docker Desktop on macOS cannot
give it one. Two ways out:

    ./start.sh --gpu                            # Linux or WSL2 with the driver and the toolkit
    # or point the app at the Ollama installed on this machine:
    OLLAMA_HOST_URL=http://host.docker.internal:11434/v1 LLM_ACTIVE=ollama-host ./start.sh --up

The card needs two things, and the driver is only the first: Docker reaches it through the NVIDIA
Container Toolkit, and without the toolkit `./start.sh --gpu` cannot pass it on. start.sh checks for
it and, when it is missing, prints the install lines and starts the stack on the CPU instead of
failing. Installing it on a Debian or Ubuntu host:

    curl -fsSL https://nvidia.github.io/libnvidia-container/gpgkey \
      | sudo gpg --dearmour -o /usr/share/keyrings/nvidia-container-toolkit-keyring.gpg
    curl -s -L https://nvidia.github.io/libnvidia-container/stable/deb/nvidia-container-toolkit.list \
      | sed 's#deb https://#deb [signed-by=/usr/share/keyrings/nvidia-container-toolkit-keyring.gpg] https://#g' \
      | sudo tee /etc/apt/sources.list.d/nvidia-container-toolkit.list
    sudo apt-get update && sudo apt-get install -y nvidia-container-toolkit
    sudo nvidia-ctk runtime configure --runtime=docker
    sudo systemctl restart docker

    # Fedora, RHEL
    sudo dnf install -y nvidia-container-toolkit
    sudo nvidia-ctk runtime configure --runtime=docker
    sudo systemctl restart docker

A daemon that hands devices over through CDI needs one more thing: a spec describing this machine's
card. Without it the run answers `failed to discover GPU vendor from CDI: no known GPU vendor found`,
which is the toolkit installed and nothing generated yet:

    sudo nvidia-ctk cdi generate --output=/etc/cdi/nvidia.yaml
    nvidia-ctk cdi list          # has to name nvidia.com/gpu=0
    sudo systemctl restart docker

Then check the whole road, which has to print the card:

    docker run --rm --gpus all nvidia/cuda:12.4.0-base-ubuntu22.04 nvidia-smi
    ./start.sh --gpu
    docker compose -f docker/docker-compose.yml exec ollama nvidia-smi

On Windows every one of those runs inside WSL2, with Docker Desktop's WSL integration on; macOS
cannot pass a card through at all.

## Configuration

Every value has a default in application.yml and can be set from the shell or a .env at the root.
The full list, with a comment each, is .env.example.

| Variable | Default | What it does |
| --- | --- | --- |
| OLLAMA_BASE_URL | http://127.0.0.1:11434/v1 | the model host |
| OLLAMA_CHAT_MODEL | llama3:latest | the chat model every call starts from |
| OLLAMA_EMBED_MODEL | nomic-embed-text | the embedding model |
| OLLAMA_PROXY_URL / OLLAMA_DOCKER_URL / OLLAMA_HOST_URL / OLLAMA_NGROK_URL | - | the same host by the other roads, one endpoint each |
| LLM_ACTIVE | ollama-host | the endpoint every model call goes to; the seed marks only the this-machine entry active |
| NETWORK_MODEL | llama3:latest,qwen3:0.6b | the model a /api/network turn asks for, first one the host serves wins |
| LLM_TEMPERATURE | 0.7 | the sampling of every completion; lower is more focused, higher is more creative |
| LLM_TOP_P | 0.9 | the nucleus the host samples from, so a smaller value keeps the answer on the likely tokens |
| LLM_MAX_TOKENS | 512 | the ceiling on one answer, in tokens |
| ES_URL, ES_URL_2 | http://localhost:9200 | the clusters; ES_ACTIVE picks one |
| ES_USERNAME, ES_PASSWORD | empty | basic auth for a secured cluster |
| ES_INDEX_PREFIX | knowledge_core_ | the prefix every core index is named with |
| SECURITY_ENABLED | false | require an API key on /api |
| SECURITY_RATE_LIMIT | 120 | calls per key per minute, 0 for no limit |
| BUDGET_MODE, BUDGET_DAILY_TOKENS | warn, 0 | what the active endpoint may spend a day |
| SESSION_ENABLED, SESSION_MODE | false, enforce | the Keycloak gateway |
| INGEST_BATCH_SIZE | 10000 | records per bulk request on a file import |
| INGEST_EMBED_CONCURRENCY | 4 | embedding calls of one batch in flight at once |
| VIRTUAL_THREADS | true | one virtual thread per request, so a slow dependency holds no pool thread |
| S3_DEFAULT_PROFILE, S3_MAX_OBJECTS | default, 100 | the tenant a request lands on, and the ceiling per call |
| TOOL_BASE_URL, TOOL_ES_CLI_URL | http://localhost:8080, http://es-cli-http:8090 | what the seeded tools call |
| WEBSEARCH_PROVIDER, WEBSEARCH_MAX_RESULTS | auto, 5 | which web search provider answers first, and the ceiling on one call |
| OLLAMA_WEBSEARCH_URL, OLLAMA_WEBSEARCH_KEY | https://ollama.com/api/web_search, empty | ollama.com's free web search, and the key it needs; without one DuckDuckGo answers |
| THINK_OLLAMA_URL, THINK_FILE, THINK_TIMEOUT_MS | http://host.docker.internal:11434, /app/prompts.json, 900000 | the thinking CLI's own defaults; the Ollama address is this machine's daemon, and http://ollama:11434 names the stack's own |

## Project structure

    tactical-core/
      pom.xml                         the Maven build
      build.gradle                    the same build in Gradle, either one makes the jar
      settings.gradle                 the project name both builds carry
      gradle.properties               the Gradle daemon's own settings
      .env.example                    every setting, with a comment each
      .dockerignore                   what the build context leaves out
      start.sh                        the stack with the overlays named: --auth, --gpu, --lan, --prod
      docker/
        Dockerfile                    the service image: Maven builds the jar, a JRE runs it
        docker-compose.yml            the stack, and one overlay per variation beside it
        nginx/templates/              the nginx config, rendered with OLLAMA_SERVER_NAME on start
        nginx/certs/                  fullchain.pem and privkey.pem, mounted into nginx
        npm/                          the schema-aware Elasticsearch CLI as an image, and its wrapper
        think/                        the thinking CLI: src/thinking.ts, prompts, image and wrapper
      scripts/                        the shell tools, one per table row below
      sample-data/                    documents.ndjson, quotes.csv, personas-export.json, wikipedia/
      docs/                           README.md is the menu; architecture.md the diagrams;
                                      use-cases.md what the service is good for;
                                      endpoints/*.md the reference, one file per area, and
                                      endpoints/full-api-reference.md all of it at once
      postman/                        every endpoint as an importable collection
      src/main/resources/application.yml
      src/main/java/com/tactical/core/
        api/        Dtos, ApiException, ErrorHandler
        config/     TacticalProperties, WebConfig
        service/    EsClient, OllamaClient, EmbeddingService, IndexService, SearchService, RagService,
                    IngestService, PersonaService, ConversationService, LlmEndpoints, TokenUsage,
                    TelemetryFeed, LlmSpeedTest, LlmRouter, Session*, and the rest of the domain
        web/        one controller per area, plus ApiDocs, ChatPage, Help and TelemetrySocket

## Scripts

| Script | What it does | Arguments and variables |
| --- | --- | --- |
| scripts/verify.sh | every pipeline, PASS or FAIL, exit code = the number of failures | base URL, core name; VERIFY_QUERY, VERIFY_TIMEOUT, VERIFY_CLI_TIMEOUT, VERIFY_ES_CLI_URL, VERIFY_THINK_URL |
| scripts/test.sh | the same calls as plain curl, every response printed in full | base URL, core name; TEST_QUERY, TEST_TIMEOUT |
| scripts/test-pipelines.sh | the sample pipelines only: no ingest, no personas, no fixtures | base URL; PIPELINE_QUERY, PIPELINE_TIMEOUT |
| scripts/import-personas.sh | imports a persona export and prints the registry | the file, then the base URL |
| scripts/seed-network.sh | the example use cases of /api/network, one turn each, then the trail read back | base URL; SEED_NETWORK_TIMEOUT, SEED_ONLY |
| scripts/import-samples.sh | loads the documents, the quotes and the persona export | base URL, source index name |
| scripts/import-wikipedia.sh | posts every file of sample-data/wikipedia into one index | base URL, index name; WIKI_DIR |
| scripts/tactical | the API from the shell, one command per task | --base, --key, --json; TACTICAL_BASE, TACTICAL_KEY |
| scripts/es-cli.sh | the schema-aware CLI, on either road: the es-cli container, or this machine directly | the CLI's own arguments; --local, --docker, --where; ES_CLI_MODE, ES_CLI_DIR |
| scripts/think.sh | the thinking CLI the same two ways, starting the container when it takes that road | the CLI's own arguments; --local, --docker, --where; THINK_MODE |
| scripts/keycloak-seed.sh | the realm, client, roles and test user the gateway logs in with | - |
| scripts/curl-flow.sh | the whole login by curl, then the stack with test data | base URL |
| scripts/session-check.sh | the gateway end to end: refusal, login, key, rotation, revocation, audit | base URL |
| scripts/verify-es-cli.sh | the es-cli CLI on both roads: real runs, then the container or the checkout and its cluster, then the HTTP wrapper | --docker, --local, --both; ES_CLI_INDEX, ES_CLI_DIR, ES_CLI_TIMEOUT, ES_CLI_NO_WRAPPER |
| scripts/verify-think-cli.sh | the same for the thinking CLI: --help and one real prompt per road, the mount or the checkout, the wrapper | --docker, --local, --both; THINK_VERIFY_MODEL, THINK_VERIFY_TIMEOUT, THINK_SKIP_PROMPT, THINK_NO_WRAPPER |
| scripts/make-certs.sh | a self-signed pair for a local run | - |

Each one is self-contained: any of them runs on its own against a service that is already up.

They are also reachable through start.sh, which lists what scripts/ holds and runs one for you with
its arguments passed through: `./start.sh --scripts` prints the list, `./start.sh --run verify` runs
`scripts/verify.sh`, and `./start.sh` alone prints the menu. A script dropped into scripts/ appears
there without an edit.

## Verify

    scripts/verify.sh                                  # http://localhost:8080, core "verify"
    scripts/verify.sh http://host:8080 mycore
    VERIFY_QUERY="microplastics in marine food webs" scripts/verify.sh
    VERIFY_TIMEOUT=300 scripts/verify.sh               # per-request limit, 180s by default
    VERIFY_NETWORK_TIMEOUT=1800 scripts/verify.sh      # the bound on one network turn, 900s by default
    VERIFY_CLI_TIMEOUT=600 scripts/verify.sh           # the bound on one tool container run, 300s
    VERIFY_ES_CLI_URL=http://localhost:8090 VERIFY_THINK_URL=http://localhost:8091 scripts/verify.sh
    VERIFY_TEMPERATURE=0.2 VERIFY_TOP_P=0.8 VERIFY_MAX_TOKENS=256 scripts/verify.sh
                                                       # the sampling every call of the run carries

Every check prints PASS or FAIL with its HTTP status, the time it took and a one-line digest of the
answer; each section closes with its own tally and the run ends with a table of the sections, the
total time, the request count and the slowest call. It stops at once when the service does not
answer, and its exit code is the number of failures. scripts/test.sh runs the same calls as plain
curl, one response per step, for reading a single step on its own or piping it into jq.

Every request the run sends also carries its sampling: temperature, top-p and the token ceiling, as
the X-Model-Temperature, X-Model-Top-P and X-Model-Max-Tokens headers. They override the service's
own settings for that one call, so a run can answer at 0.2 and 256 tokens without a restart, and the
run opens by printing the three it uses. Unset, they are the service's defaults: 0.7, 0.9 and 512,
which are LLM_TEMPERATURE, LLM_TOP_P and LLM_MAX_TOKENS in its own environment.

On a terminal the run is coloured: PASS green, FAIL red, SKIP yellow, and every timing by its own
speed - green at or under VERIFY_FAST seconds, red at or over VERIFY_SLOW, yellow between the two -
so the slow calls stand out from the fast ones. Piped it prints plain, and VERIFY_COLOR=0 or 1
decides either way. The run opens with the configuration it uses (host, core, index, query, the three
timeouts, the session, the colour), so a run aimed at the wrong cluster says so on its first lines.
Every section then repeats one anchor line - the LLM host, the chat and embedding models, the
Elasticsearch host, and the device the model runs on.

That device is asked of the host rather than guessed from the hardware: Ollama reports the share of
each loaded model that sits in VRAM, so the line reads `GPU (100% in VRAM)`, `GPU (48% in VRAM)` or
`CPU (all in RAM)`. A card outside a container proves nothing about the card inside it, so a host
without the NVIDIA Container Toolkit reports CPU even when nvidia-smi answers on the machine. When
the active endpoint is the stack's own Ollama, which publishes no host port, it is asked inside its
container instead. Nothing is loaded before the first model call, so the line is read again at each
section until the host answers; until then it reads `not loaded yet`.

The two CLI verification scripts print the same way, over the road, index, wrapper and timeouts they
run with.

The last section runs the two tool containers: the schema-aware es-cli and the thinking CLI, each
through the HTTP wrapper the tool registry calls - their health, a real run per container, and the
flags each wrapper refuses. Inside the compose stack the wrappers answer as es-cli-http:8090 and
think-http:8091; run from the host, name their published ports instead, and a wrapper that does not
answer is skipped with a note rather than counted as a failure. A container on its own is
scripts/verify-es-cli.sh or scripts/verify-think-cli.sh, which check nothing else.

## Seed the network

    scripts/seed-network.sh                            # http://localhost:8080
    scripts/seed-network.sh http://host:8080
    SEED_NETWORK_TIMEOUT=1800 scripts/seed-network.sh  # the bound on one turn, 900s by default
    SEED_ONLY=projects scripts/seed-network.sh         # one example, by name

One turn per example use case of POST /api/network/chat: a plain question, a question the cores
answer so a persona cites a document, a tool bound to a single subtask, the same question pinned to
one host, a win-win request that writes three manifests of twenty actions, the same request with its
categories and goals sent as fields, and a follow-up on the conversation the first turn opened. Each
turn is reported on its own with the fields it was meant to demonstrate, and the run ends by reading
the trail back from /api/network/log, the state of that conversation and the stored projects - so
the network indices, and the dashboard panel that lists them, have something to show.

## API

The service documents itself: GET / is the whole catalog with a TEST link per row, GET /api/help
answers it as JSON, GET /api/help?format=text as a curl sheet, and the same reference is in the
project as Markdown: docs/README.md is the menu, docs/endpoints/<area>.md one file per area, and
docs/endpoints/full-api-reference.md every call in one file.

| Area | Paths |
| --- | --- |
| Installation | GET /api/health, /api/models, /api/help, /api/telemetry, WS /ws/telemetry, GET /chat |
| LLM endpoints | GET,POST /api/llm/endpoints, POST /api/llm/endpoints/{id}/activate, DELETE /api/llm/endpoints/{id}, POST /api/llm/speed-test, POST /api/llm/route, POST /api/llm/embeddings/benchmark, GET /api/llm/usage |
| Keys | GET,POST /api/keys, DELETE /api/keys/{id} |
| Personas | GET,POST /api/personas, GET,DELETE /api/personas/{id}, POST /api/personas/import, POST /api/personas/route |
| Chat | POST /api/chat, POST /api/chat/stream |
| Conversations | POST,GET /api/chat/conversation, GET,POST,DELETE /api/chat/conversation/{id} |
| Persona network | POST /api/network/chat, GET /api/network/state/{conversation}, GET /api/network/log, GET /api/network/genomes |
| Text | GET /api/text/modes, POST /api/text/transform |
| Prompt | GET /api/prompt/styles, POST /api/prompt/enhance, POST /api/prompt/expand |
| Solution | POST /api/solution |
| Search | POST /api/search, /api/search/tags, /summary, /keywords, /questions, /gaps, /inventory |
| Queue | GET,POST /api/queue, GET,DELETE /api/queue/{id}, POST /api/queue/{id}/run, GET /api/queue/{id}/runs |
| Session | GET /api/session/login, /callback, /status, /sessions, /audit, POST /api/session/logout, /key/rotate, DELETE /api/session/sessions/{id}, GET /internal/session/validate |
| Custom tools | GET,POST /api/tools, GET,DELETE /api/tools/{id}, POST /api/tools/{id}/run, POST /api/tools/es-cli/run, POST /api/tools/websearch/run |
| Web search | POST /api/websearch, GET /api/websearch/providers |
| Cores | GET /api/cores, GET,POST /api/cores/{name}/mapping, DELETE /api/cores/{name} |
| Prompt versions | GET,POST /api/prompts, GET,PUT,DELETE /api/prompts/{id}, GET,POST /api/prompts/{id}/versions, GET /api/prompts/{id}/versions/{version}, GET /api/prompts/{id}/active, POST /api/prompts/{id}/activate |
| Scrolling | POST /api/scroll, /api/scroll/next, /api/scroll/clear |
| Ingest | POST /api/ingest, POST,GET /api/ingest/jobs, GET,DELETE /api/ingest/jobs/{id}, GET /api/ingest/log, POST /api/ingest/file, POST /api/ingest/http, GET /api/ingest/imports, POST /api/ingest/s3, GET,POST /api/ingest/s3/profiles, DELETE /api/ingest/s3/profiles/{id} |
| RAG | POST /api/rag/synthesize, POST /api/rag/chat |
| Pipelines | GET,POST /api/pipeline, GET /api/pipeline/components, POST /api/pipeline/seed, GET,PUT,DELETE /api/pipeline/{id}, POST,DELETE /api/pipeline/{id}/steps, POST /api/pipeline/{id}/run, POST,DELETE /api/pipeline/{id}/schedule, GET /api/pipeline/{id}/runs, GET /api/pipeline/runs |
| Export and reports | GET /api/export/cores/{name}, GET /api/reports/overview |
| Samples | POST /api/samples/import, POST /api/samples/import-quotes |

## Recipes

    B=http://localhost:8080

    # health, models, the endpoint index and what the calls have spent
    curl -s $B/api/health
    curl -s $B/api/models
    curl -s $B/api/llm/endpoints
    curl -s $B/api/llm/usage

    # personas: the shipped export, then one defined inline
    curl -s -X POST $B/api/personas/import -H "Content-Type: application/json" \
      -d '{"path":"classpath:sample-data/personas-export.json"}'
    curl -s -X POST $B/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Marine Biologist","instructions":"You are a marine biologist.","tone":"Precise","category":"science","expertise_areas":["Marine Biology"]}'

    # one answer, one stream, one conversation turn
    curl -s -X POST $B/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Name one species that ingests microplastics, in one word.","persona":"marine-biologist"}'
    curl -s -N -X POST $B/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Summarise how microplastics enter the marine food web."}'
    curl -s -X POST $B/api/chat/conversation -H "Content-Type: application/json" \
      -d '{"messages":[{"role":"user","content":"How deep does that exposure reach?"}]}'

    # the three retrievals, then a cited answer over the hybrid hits
    curl -s -X POST $B/api/search -H "Content-Type: application/json" \
      -d '{"query":"microplastics","mode":"text","k":5}'
    curl -s -X POST $B/api/search -H "Content-Type: application/json" \
      -d '{"query":"microplastics","mode":"knn","k":5}'
    curl -s -X POST $B/api/search -H "Content-Type: application/json" \
      -d '{"query":"microplastics","mode":"hybrid","k":5}'
    curl -s -X POST $B/api/rag/chat -H "Content-Type: application/json" \
      -d '{"query":"microplastics","mode":"hybrid","k":5,"persona":"marine-biologist"}'

    # ingest a core from a topic, and the same as a background job
    curl -s -X POST $B/api/ingest -H "Content-Type: application/json" \
      -d '{"queries":["microplastics"],"coreName":"verify","embed":true}'
    curl -s -X POST $B/api/ingest/jobs -H "Content-Type: application/json" \
      -d '{"queries":["microplastics"],"coreName":"verify"}'

    # rank the Ollama hosts on one probe each, or only the subset the ids name
    curl -s -X POST $B/api/llm/speed-test -H "Content-Type: application/json" \
      -d '{"ids":["ollama-host","ollama-docker"],"runs":1}'

    # route one prompt to the fastest working host, and time every embedding model
    curl -s -X POST $B/api/llm/route -H "Content-Type: application/json" \
      -d '{"prompt":"Answer with the single word: ready","refresh":true}'
    curl -s -X POST $B/api/llm/embeddings/benchmark -H "Content-Type: application/json" -d '{"runs":1}'

    # the persona network: a plan, the persona calls behind it, one merged answer
    curl -s -X POST $B/api/network/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Design a monitoring plan for microplastics in a marine protected area."}'

    # the same endpoint's example use cases, seeded one turn each: a plain question, a cited
    # document, a bound tool, a pinned host, a manifest request and a follow-up on its conversation
    scripts/seed-network.sh
    SEED_ONLY=projects scripts/seed-network.sh

    # one pipeline, and every seeded one in turn
    curl -s -X POST $B/api/pipeline/hybrid-cited-answer/run -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs"}'
    scripts/test-pipelines.sh

    # a pipeline on a timer - the two benchmarks are seeded with this already on - and its runs
    curl -s -X POST $B/api/pipeline/embedding-benchmark/schedule -H "Content-Type: application/json" \
      -d '{"everyMs":3600000,"query":"microplastics in marine food webs"}'
    curl -s "$B/api/pipeline/embedding-benchmark/runs?limit=5"

    # the idea pipeline: the list of one prompt, a search of that run, then every idea expanded
    curl -s -X POST $B/api/network/ideas -H "Content-Type: application/json" \
      -d '{"prompt":"win-win situations that support ocean cleanup","count":10}'
    curl -s -X POST $B/api/network/ideas/search -H "Content-Type: application/json" \
      -d '{"prompt":"win-win situations that support ocean cleanup","runVersion":1,"limit":5}'
    curl -s -X POST $B/api/network/ideas/expand -H "Content-Type: application/json" \
      -d '{"prompt":"win-win situations that support ocean cleanup","runVersion":1,"steps":100}'

    # the manifests a project request wrote, and the plan the network logged for its turn
    curl -s "$B/api/projects?limit=5"
    curl -s "$B/api/network/log?kind=plan&limit=5"

    # the newest model calls, and the ranking the last speed test left
    curl -s "$B/api/telemetry?limit=5"
    curl -s $B/api/llm/fastest

    # a core as a file, and the whole installation as one report
    curl -s "$B/api/export/cores/verify?format=ndjson&limit=100"
    curl -s $B/api/reports/overview

    # an API key, then the same call with it
    curl -s -X POST $B/api/keys -H "Content-Type: application/json" -d '{"name":"local"}'
    curl -s $B/api/health -H "X-API-Key: <the key the answer returned>"

## Tool containers over HTTP

Both CLI containers publish a wrapper on the loopback address, which is the same endpoint the tool
registry calls inside the stack. es-cli-http answers the schema-aware CLI, think-http the thinking
CLI; nginx routes to neither, and neither accepts a flag that would take a run off this stack.

Web search is the fifth seeded tool and needs no container: it is part of the service, and both of
its providers are outbound HTTPS calls - ollama.com's free endpoint when OLLAMA_WEBSEARCH_KEY is
set, DuckDuckGo's HTML endpoint otherwise. POST /api/websearch takes a query, and provider or limit
when a run wants to pin them; GET /api/websearch/providers says which one is tried first and
whether the key is there.

    curl -s -X POST $B/api/websearch -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs","limit":5}'
    curl -s -X POST $B/api/tools/websearch/run -H "Content-Type: application/json" \
      -d '{"args":{"query":"microplastics","provider":"duckduckgo"}}'

    # the wrapper itself: its limits, and the flags a run may use
    curl -s http://localhost:8090/health
    curl -s http://localhost:8091/health

    # one run of the schema-aware CLI, as a command string and as an argument array
    curl -s -X POST http://localhost:8090/run -H "Content-Type: application/json"       -d '{"command":"-i _all --list-fields"}'
    curl -s -X POST http://localhost:8090/run -H "Content-Type: application/json"       -d '{"args":["-i","knowledge_core_verify","-n","3"]}'

    # the same two shapes for the thinking CLI: --help starts no model, the prompt does
    curl -s -X POST http://localhost:8091/run -H "Content-Type: application/json"       -d '{"args":["--help"]}'
    curl -s -X POST http://localhost:8091/run -H "Content-Type: application/json"       -d '{"command":"--prompt \"Answer with the single word: ready\" --think"}'

    # refused before anything runs: --es-url would reach another cluster, --interactive needs a person
    curl -s -X POST http://localhost:8090/run -H "Content-Type: application/json"       -d '{"args":["-i","_all","--es-url","http://elsewhere:9200"]}'
    curl -s -X POST http://localhost:8091/run -H "Content-Type: application/json"       -d '{"args":["--interactive"]}'

    # the same two wrappers by their service names, from inside the stack
    docker compose exec app curl -s http://es-cli-http:8090/health
    docker compose exec app curl -s http://think-http:8091/health

    # and the es-cli one through the tool registry, which is the way in when the port is closed
    curl -s -X POST $B/api/tools/es-cli/run -H "Content-Type: application/json"       -d '{"args":{"args":"-i _all --list-fields"}}'

A run answers ok, the exit code, how long it took and its output; a flag the wrapper does not offer
answers 400 with the flags it does, before anything is started.

Both images carry bash and ca-certificates on top of node:22-alpine, so a shell inside a container
is the shell the scripts here are written for - and a TLS cluster or model host verifies without an
extra install:

    docker compose -f docker/docker-compose.yml exec es-cli bash
    docker compose -f docker/docker-compose.yml exec think bash

The es-cli image is built in two stages: the repository is cloned and its dependencies installed in a
builder, and only the finished /app is copied into the image that runs. git and the npm cache stay in
the builder, so the image a container starts from is smaller and carries nothing it does not use at
runtime. The think image installs its runner (tsx and typescript) the same way, its npm cache dropped
in the layer that filled it.

### Two roads for each CLI

Both CLIs run either inside their container or on this machine directly, from the same wrapper and
with the same arguments. The wrapper picks the road itself: the container when docker and
docker/docker-compose.yml are here, this machine otherwise.

| Road | What runs | Needs |
| --- | --- | --- |
| docker | the es-cli or think container, one exec per command | docker with the compose plugin |
| local | es-cli checked out in .es-cli and run with npx tsx, or npx tsx docker/think/src/thinking.ts | node, npm and (for es-cli) git on the host |

    scripts/es-cli.sh --where                       # which road it takes
    scripts/es-cli.sh --local -i _all --list-fields # this machine, no container
    scripts/es-cli.sh --docker -i _all --list-fields
    scripts/think.sh --local --prompt "what is 2 * 3" --think
    ES_CLI_MODE=local THINK_MODE=local scripts/...  # or fix the road for a shell

On the local road the es-cli checkout is made once and the dependencies are installed once per
package.json, so a second run starts at the query. ES_CLI_DIR points at a checkout you already have.
The cluster is ES_URL, which defaults to localhost:9200 on this machine and to the stack's
elasticsearch in the container; think fills its two addresses the same way.

### Checking one CLI on its own

verify.sh runs the two containers as its last section, and skips them when the wrappers are not
reachable. These two do the opposite: one CLI, on both roads it can take, and no model call of the
API in between - so the road a laptop or a server uses is proven before anything is built on it.

    scripts/verify-es-cli.sh                        # the road the wrapper takes
    scripts/verify-think-cli.sh
    scripts/verify-es-cli.sh --both                 # both roads, one after the other
    scripts/verify-es-cli.sh --local                # this machine only
    scripts/verify-es-cli.sh --docker               # the container only
    scripts/verify-es-cli.sh --local http://localhost:8090   # also the HTTP wrapper
    ES_CLI_INDEX=knowledge_core_verify scripts/verify-es-cli.sh
    THINK_VERIFY_MODEL=qwen3:0.6b scripts/verify-think-cli.sh
    THINK_SKIP_PROMPT=1 scripts/verify-think-cli.sh  # every check except the model call
    ES_CLI_NO_WRAPPER=1 THINK_NO_WRAPPER=1 scripts/...  # the CLI only, no wrapper section

Both print one PASS or FAIL per check with its status and time, name the reason a check failed, and
exit with the number of failures, so a pipeline can gate on either of them. Each road runs the CLI
for real - es-cli the schema of an index, three documents and a quoted query; think --help and then
one real prompt - and then checks what that road needs: the container up with its healthcheck, or
node, npx, the checkout, its dependencies and a cluster or model host that answers. The HTTP wrapper
is checked separately and skipped with a note when nothing answers, so a laptop run stays green
without a stack.

### Any host, the same image and the same source

Both CLI containers take their endpoints from the environment, so moving to another machine is a
change of variables, never a rebuild and never an edit to the source:

| Variable | What it sets | Default |
| --- | --- | --- |
| `THINK_OLLAMA_URL` | the Ollama the thinking CLI thinks with | `http://host.docker.internal:11434` |
| `THINK_ES_URL` | the cluster the thinking CLI reads | `http://elasticsearch:9200` |
| `ES_CLI_ES_URL` | the cluster es-cli reads | `http://elasticsearch:9200` |
| `THINK_FILE` | the prompt file a batch run reads when it names none | `/app/prompts.json` |
| `THINK_TIMEOUT_MS`, `THINK_MAX_OUTPUT` | one wrapper run's limits | `900000`, `20000` |
| `ES_CLI_TIMEOUT_MS`, `ES_CLI_MAX_OUTPUT` | the same limits for es-cli | `60000`, `20000` |

Set them in `.env` (copied from `.env.example`) or on the command line, then start the profile:

    THINK_OLLAMA_URL=http://192.168.1.20:11434 THINK_ES_URL=http://192.168.1.20:9200 \
      docker compose --profile cli up -d think
    docker compose exec think think --prompt "what is 2 * 3" --think

Inside a container `localhost` is that container, so the host machine is `host.docker.internal`
(the compose file maps it on Linux too) or its LAN address. A run may still name `-o` or
`--es-url` itself; the environment only fills in what the run leaves out.

## Pipelines

A pipeline is a stored chain of steps - search, rerank, llm, transform - run in one call, with the
output of each step available to the next. The seeded ones:

| # | id | What one run answers |
| --- | --- | --- |
| 1 | hybrid-cited-answer | hybrid search, then a cited answer: the shortest useful run |
| 2 | bm25-brief | keyword search, then a written brief over the six hits |
| 3 | semantic-keywords | vector search, then five terms to try next, as JSON |
| 4 | tag-drilldown | the query used as a tag path, then a cited answer from inside it |
| 5 | tag-landscape | tag counts and hits, then the themes and the gap they leave |
| 6 | full-spectrum | BM25 then hybrid, then one cited answer over both |
| 7 | tags-only | tag counts alone: no search, no model call, the cheapest smoke test |
| 8 | retrieval-only | BM25 and kNN side by side, no completion |
| 9 | wide-cited-answer | a 25 hit hybrid net, answered from the twelve best sources |
| 10 | single-hit-brief | one kNN hit, three sentences: the smallest model call worth making |
| 11 | tag-scoped-answer | tag counts, tag scoped kNN, then a cited answer |
| 12 | comparison-table | where the sources agree and differ, as a JSON table |
| 13 | evidence-json | each claim with the hit number it came from, as JSON |
| 14 | executive-summary | three sentences of findings, then one next action |
| 15 | question-set | five questions these sources can already answer, as JSON |
| 16 | full-audit | BM25, kNN, hybrid and a cited answer in one four step run |
| 17 | embedding-benchmark | every embedding model of the LLM endpoint index timed: the fastest first |
| 18 | ollama-speed-test | the Ollama endpoints of the index pinged and scored against their real call times, with the model list each serves |
| 19 | embed-then-ingest | the fastest embedding model activated, then two cores built from topics |
| 20 | reranked-cited-answer | a 20 hit hybrid net, reordered on the query terms, answered from the best eight |
| 21 | reranked-brief | a 25 hit keyword net, reordered, then a brief over the six best |
| 22 | rerank-only | one wide search and the reorder alone: no model call, no embedding |
| 23 | deep-audit | BM25, kNN, hybrid, the reranker, then a cited answer: five steps |
| 24 | enhanced-brief | the query sharpened into a brief, a hybrid search, then the answer |
| 25 | expertise-panel | the query sharpened, the expertise ranked, then a critique in that voice |
| 26 | tag-questions | tag counts, a search inside the tag path, then five questions, as JSON |
| 27 | risk-register | every risk with a severity, its evidence and a mitigation, as JSON |
| 28 | timeline-brief | the events the hits carry, as one timeline, oldest first |
| 29 | gap-analysis | tag counts and hits, then what the corpus never covers |
| 30 | reranked-digest | tag counts, a wide net, the reranker, then a one page digest |
| 31 | next-actions | a cited answer, then the five actions it implies, as JSON |

    GET  /api/pipeline                      every stored pipeline
    GET  /api/pipeline/components           the components a pipeline is built from
    POST /api/pipeline/{id}/run             {"query":"..."} - one result JSON, every step and its time
    POST /api/pipeline/{id}/steps           {"component":"llm.brief"} - append a component
    POST /api/pipeline/{id}/schedule        {"enabled":true,"everyMs":900000,"query":"..."}

The two benchmark pipelines, embedding-benchmark and ollama-speed-test, are seeded with that
schedule already switched on at one hour, so the embedding and endpoint timings are refreshed on
their own; DELETE /api/pipeline/{id}/schedule switches either of them off again.
    GET  /api/pipeline/{id}/runs            the stored runs, each diffed against the one before

## Sample data

| File | What it is |
| --- | --- |
| sample-data/documents.ndjson | 27 source documents, one per line |
| sample-data/quotes.csv | 36,937 quotes with author and tags |
| sample-data/personas-export.json | 415 personas, imported at startup when PERSONA_AUTO_IMPORT is true |
| sample-data/wikipedia/ | Wikipedia exports, imported when they are wanted |

    scripts/import-samples.sh
    scripts/import-wikipedia.sh

## Posting a file

One file, records read, mapping inferred, index written in batches. A dry run answers the mapping
and writes nothing.

    curl -s -X POST "$B/api/ingest/file?dryRun=true" -F "file=@sample-data/quotes.csv"

    # the array elements, the id from "sku", and the index knowledge_file_verify
    curl -s -X POST "$B/api/ingest/file?index=verify&array=records&idField=sku" \
      -F "file=@records.json"

    # a CSV piped as the body, and a file that already lives at a url
    curl -s -X POST "$B/api/ingest/file?index=quotes" -H "Content-Type: text/csv" \
      --data-binary @sample-data/quotes.csv
    curl -s -X POST "$B/api/ingest/http?url=https://example.org/records.json&stream=false"

The shaping options, in one line each: array names the list to import, idField the id, include and
exclude pick the fields, embed and densevector add a vector per record, append adds to an index that
is already there, recreate=false refuses to replace one, idMode=create rejects ids already stored.
A JSON body with no array answers 400, and every import lands in GET /api/ingest/imports.

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| "Unknown persona 'x'" | nothing was imported, or the id is wrong | POST /api/personas/import, then GET /api/personas |
| "No core in scope has a vector field" | the core was ingested with embed false | POST /api/cores/{name}/mapping, then re-ingest |
| "Query vector is 768d but the cores store 384d" | the embedding model changed | delete the core and ingest it again |
| "The model host returned no vector" | the embedding model is not pulled | ollama pull nomic-embed-text |
| Model calls far slower in the stack | the container runs the model on the CPU | ./start.sh --gpu, or activate the ollama-host endpoint |
| "could not select device driver "nvidia" with capabilities: [[gpu]]" | the driver is installed, but the NVIDIA Container Toolkit that Docker talks to is not, so the daemon has no nvidia runtime | install nvidia-container-toolkit, run sudo nvidia-ctk runtime configure --runtime=docker, then sudo systemctl restart docker; the check is docker run --rm --gpus all nvidia/cuda:12.4.0-base-ubuntu22.04 nvidia-smi |
| --gpu prints the toolkit lines and starts on the CPU | start.sh found no nvidia runtime, so it left the overlay out rather than failing | install the toolkit as above; nothing else in the stack changes |
| "failed to discover GPU vendor from CDI: no known GPU vendor found" | the toolkit is installed and the daemon resolves devices through CDI, but no NVIDIA spec describing this card was generated | sudo nvidia-ctk cdi generate --output=/etc/cdi/nvidia.yaml, then sudo systemctl restart docker; nvidia-ctk cdi list has to name nvidia.com/gpu=0 |
| verify.sh reports "device CPU" although the card is installed | the card went to the ollama container, but the active endpoint is the Ollama on this machine - two different processes | activate the endpoint of the host that has the card, or run the model there; the device line names whichever host is active |
| 502 naming the Elasticsearch URL | the cluster is unreachable, or ES_USERNAME is empty | check ES_URL and the credentials |
| Ingest returns 404 | no source indices exist yet | scripts/import-samples.sh |
| 413 on a file upload | the file is above the multipart limit | raise spring.servlet.multipart.max-file-size |
| A CSV refused as "no array in the posted JSON" | the body opens like JSON | the reader only treats a body as JSON when it opens with { or [ |
| Elasticsearch keeps restarting | on Linux vm.max_map_count is too low | sudo sysctl -w vm.max_map_count=262144 |
| 9200 answers nothing from the host | the container is down, or the port is taken | docker compose ps, docker compose logs elasticsearch |
