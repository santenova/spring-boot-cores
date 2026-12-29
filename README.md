# tactical-core

Spring Boot port of the Tactical knowledge core: ingest documents out of Elasticsearch into vector
knowledge cores, search them with BM25, kNN or hybrid RRF, and synthesise cited answers through an
OpenAI-compatible Ollama endpoint. Chat takes a persona, a pipeline chains the same steps, and the
whole stack runs in Docker Compose behind nginx, with Keycloak and two tool containers beside it.

| Where | What |
| --- | --- |
| http://localhost:8080 | the API |
| http://localhost:8080/ | every endpoint as one table, a TEST link per row, and the live telemetry panel |
| http://localhost:8080/chat | the chat page: host, model, voice, thread |
| http://localhost:8080/api/help?format=text | every call of this page as a copy-paste curl sheet |
| https://localhost/ | the same API behind nginx, where a session is required |
| docs/endpoints/*.md | the API reference, one file per area |

## Contents

- [Quick start](#quick-start)
- [Requirements](#requirements)
- [Build and run](#build-and-run)
- [Docker Compose](#docker-compose)
- [Configuration](#configuration)
- [Project structure](#project-structure)
- [Scripts](#scripts)
- [Verify](#verify)
- [API](#api)
- [Recipes](#recipes)
- [Tool containers over HTTP](#tool-containers-over-http)
- [Pipelines](#pipelines)
- [Sample data](#sample-data)
- [Posting a file](#posting-a-file)
- [Troubleshooting](#troubleshooting)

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
| JDK 21 or newer | the pom targets 21; lower java.version for 17 | java -version |
| Maven 3.9 or newer | builds the jar | mvn -v |
| Ollama | chat and embeddings over its OpenAI-compatible API | curl http://localhost:11434/v1/models |
| One chat model, one embedding model | every ingest and answer calls both | ollama list |
| Elasticsearch 8.x | the source documents and the knowledge cores | curl http://localhost:9200 |

The API key is optional for a local Ollama, but the client always sends a Bearer token, so the
default is the placeholder "ollama". Any OpenAI-compatible key works the same way.

## Build and run

    mvn -q clean package                       # target/tactical-core-0.1.0.jar
    java -jar target/tactical-core-0.1.0.jar   # or: mvn spring-boot:run

    killall java                               # stop it again

Every setting comes from the environment, with a default in src/main/resources/application.yml:

    OLLAMA_BASE_URL=http://127.0.0.1:11434/v1 ES_URL=http://localhost:9200 \
      java -jar target/tactical-core-0.1.0.jar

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

    ./start.sh                  # the development stack
    ./start.sh --auth           # with the session gateway on
    ./start.sh --gpu --auth     # a card for Ollama, and the gateway
    ./start.sh --build --prod   # rebuilt, in the production shape
    ./start.sh --logs app       # follow one service
    ./start.sh --stop           # down, the volumes kept

| Overlay | Changes | Use it for |
| --- | --- | --- |
| docker/docker-compose.lan.yml | publishes Ollama on 0.0.0.0:11434 | another device on the network |
| docker/docker-compose.prod.yml | unpublishes the two wrappers and turns the gateway on | a deployment |
| docker/docker-compose.auth.yml | SESSION_ENABLED=true, SESSION_MODE from the shell | a session spent on login, sessions or the trail |
| docker/docker-compose.gpu.yml | hands the NVIDIA card to Ollama | a GPU host, Linux or WSL2 |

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
script. Switching back is ./start.sh without --auth.

### A slow model in the container

A container runs the model on the CPU unless it is given a card, and Docker Desktop on macOS cannot
give it one. Two ways out:

    ./start.sh --gpu                            # Linux or WSL2 with the NVIDIA driver
    # or point the app at the Ollama installed on this machine:
    OLLAMA_HOST_URL=http://host.docker.internal:11434/v1 LLM_ACTIVE=ollama-host ./start.sh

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
| ES_URL, ES_URL_2 | http://localhost:9200 | the clusters; ES_ACTIVE picks one |
| ES_USERNAME, ES_PASSWORD | empty | basic auth for a secured cluster |
| ES_INDEX_PREFIX | knowledge_core_ | the prefix every core index is named with |
| SECURITY_ENABLED | false | require an API key on /api |
| SECURITY_RATE_LIMIT | 120 | calls per key per minute, 0 for no limit |
| BUDGET_MODE, BUDGET_DAILY_TOKENS | warn, 0 | what the active endpoint may spend a day |
| SESSION_ENABLED, SESSION_MODE | false, enforce | the Keycloak gateway |
| INGEST_BATCH_SIZE | 10000 | records per bulk request on a file import |
| S3_DEFAULT_PROFILE, S3_MAX_OBJECTS | default, 100 | the tenant a request lands on, and the ceiling per call |
| TOOL_BASE_URL, TOOL_ES_CLI_URL | http://localhost:8080, http://es-cli-http:8090 | what the seeded tools call |
| THINK_OLLAMA_URL, THINK_FILE, THINK_TIMEOUT_MS | http://host.docker.internal:11434, /app/prompts.json, 900000 | the thinking CLI's own defaults; the Ollama address is this machine's daemon, and http://ollama:11434 names the stack's own |

## Project structure

    tactical-core/
      pom.xml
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
      docs/                           README.md and endpoints/*.md: the API reference in Markdown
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
| scripts/es-cli.sh | the schema-aware CLI through the stack | the CLI's own arguments |
| scripts/think.sh | the thinking CLI through the stack, starting it when needed | the CLI's own arguments |
| scripts/keycloak-seed.sh | the realm, client, roles and test user the gateway logs in with | - |
| scripts/curl-flow.sh | the whole login by curl, then the stack with test data | base URL |
| scripts/session-check.sh | the gateway end to end: refusal, login, key, rotation, revocation, audit | base URL |
| scripts/make-certs.sh | a self-signed pair for a local run | - |

Each one is self-contained: any of them runs on its own against a service that is already up.

## Verify

    scripts/verify.sh                                  # http://localhost:8080, core "verify"
    scripts/verify.sh http://host:8080 mycore
    VERIFY_QUERY="microplastics in marine food webs" scripts/verify.sh
    VERIFY_TIMEOUT=300 scripts/verify.sh               # per-request limit, 180s by default
    VERIFY_NETWORK_TIMEOUT=1800 scripts/verify.sh      # the bound on one network turn, 900s by default
    VERIFY_CLI_TIMEOUT=600 scripts/verify.sh           # the bound on one tool container run, 300s
    VERIFY_ES_CLI_URL=http://localhost:8090 VERIFY_THINK_URL=http://localhost:8091 scripts/verify.sh

Every check prints PASS or FAIL with its HTTP status, the time it took and a one-line digest of the
answer; each section closes with its own tally and the run ends with a table of the sections, the
total time, the request count and the slowest call. It stops at once when the service does not
answer, and its exit code is the number of failures. scripts/test.sh runs the same calls as plain
curl, one response per step, for reading a single step on its own or piping it into jq.

The last section runs the two tool containers: the schema-aware es-cli and the thinking CLI, each
through the HTTP wrapper the tool registry calls - their health, a real run per container, and the
flags each wrapper refuses. Inside the compose stack the wrappers answer as es-cli-http:8090 and
think-http:8091; run from the host, name their published ports instead, and a wrapper that does not
answer is skipped with a note rather than counted as a failure.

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
answers it as JSON, GET /api/help?format=text as a curl sheet, and docs/endpoints/*.md carries the
same reference in the project.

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
| Custom tools | GET,POST /api/tools, GET,DELETE /api/tools/{id}, POST /api/tools/{id}/run, POST /api/tools/es-cli/run |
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
| 502 naming the Elasticsearch URL | the cluster is unreachable, or ES_USERNAME is empty | check ES_URL and the credentials |
| Ingest returns 404 | no source indices exist yet | scripts/import-samples.sh |
| 413 on a file upload | the file is above the multipart limit | raise spring.servlet.multipart.max-file-size |
| A CSV refused as "no array in the posted JSON" | the body opens like JSON | the reader only treats a body as JSON when it opens with { or [ |
| Elasticsearch keeps restarting | on Linux vm.max_map_count is too low | sudo sysctl -w vm.max_map_count=262144 |
| 9200 answers nothing from the host | the container is down, or the port is taken | docker compose ps, docker compose logs elasticsearch |




# (`tactical-core`) Architecture Overview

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
- [Keycloak Session Gateway Flow](#keycloak-session-gateway-flow)
- [Persona Network Flow](#persona-network-flow)
- [Idea Pipeline Flow](#idea-pipeline-flow)
- [Scheduled Pipeline Execution Flow](#scheduled-pipeline-execution-flow)

### Design Principles

*   **OpenAI-Compatible Model Routing:** Decouples inference from specific providers by speaking standard `/v1` APIs, allowing `LlmRouter` and speed-test benchmarks to dynamically route requests across local, containerized, or proxied Ollama hosts.
*   **Unified Search & Pipeline Execution:** Combines lexical (BM25) and dense vector (kNN) retrieval in Elasticsearch using Reciprocal Rank Fusion (RRF), chaining retrieval, reranking, and LLM transforms into reproducible, scheduled pipelines.
*   **Zero-Trust Container Isolation:** Keeps model hosts (`ollama`) and CLI wrappers (`es-cli-http`, `think-http`) off public host ports in production, routing external traffic exclusively through `nginx` with optional `Keycloak` OIDC session validation and flag allowlisting.
*   **Self-Documenting & Observable:** Exposes live WebSocket telemetry (`/ws/telemetry`), token budget tracking, and an interactive endpoint catalog (`/`) directly from the core application without requiring external monitoring agents.

---

##### Topic Ingestion & Async Job Lifecycle

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant IngestAPI as Ingest & Jobs API<br/>(/api/ingest*)
    participant JobMgr as Background Job Runner<br/>(/api/ingest/jobs)
    participant SearchSvc as Query Expansion &<br/>Relevance Scorer
    participant EmbedSvc as EmbeddingService<br/>(Ollama /v1/embeddings)
    participant ES as Elasticsearch 8.x<br/>(Source Indices, Core & Logs)

    %% Phase 1: Submission
    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 1: Async Job Submission (or Sync POST /api/ingest)
        Client->>IngestAPI: POST /api/ingest/jobs<br/>{"queries": [...], "coreName": "...", "embed": true, "relevanceCheck": true}
        IngestAPI->>JobMgr: Queue background job & assign {id}
        JobMgr->>ES: Persist initial job state (status: queued)
        IngestAPI-->>Client: 202 Accepted {"id": "{id}", "status": "queued"}
    end

    %% Phase 2: Query Expansion, Filtering & Embedding
    rect rgb(15, 23, 42)
        Note over JobMgr,ES: Phase 2: Topic Search, Relevance Pass & Vector Cap (500 Hits)
        JobMgr->>ES: Update job status (running)
        JobMgr->>SearchSvc: Expand topic queries (expandQueries)
        loop For Each Expanded Term
            SearchSvc->>ES: Search across all existing source indices
            ES-->>SearchSvc: Candidate source documents
        end
        opt relevanceCheck = true
            SearchSvc->>SearchSvc: Merge hits & score against original query<br/>(Filter below relevanceThreshold, default 0.5)
        end
        opt embed = true
            Note right of SearchSvc: Stops collecting at 500 hits<br/>(1 model call per document)
            SearchSvc->>EmbedSvc: Generate dense vectors for surviving hits
            EmbedSvc-->>SearchSvc: Dense vectors attached
        end
        SearchSvc->>ES: Tag & bulk index into knowledge_core_{coreName}
        ES-->>SearchSvc: Indexed counts & knowledge_ingest_log entry
    end

    %% Phase 3: Polling & Cancellation
    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 3: Status Polling & Optional Cancellation
        loop Poll Until Terminal State
            Client->>IngestAPI: GET /api/ingest/jobs/{id}
            IngestAPI->>JobMgr: Fetch live counts & log lines
            JobMgr-->>IngestAPI: Status (running -> done / failed)
            IngestAPI-->>Client: 200 OK (Progress counts & filtered metrics)
        end
        opt Cancel Active Job
            Client->>IngestAPI: DELETE /api/ingest/jobs/{id}
            IngestAPI->>JobMgr: Abort worker & mark cancelled
            IngestAPI-->>Client: 200 OK
        end
    end
```

### S3 Multi-Tenant Streaming Ingestion

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant S3API as S3 Ingest & Profiles API<br/>(/api/ingest/s3*)
    participant S3Client as Custom S3 Request Signer<br/>(MinIO / Ceph / Wasabi / AWS)
    participant S3Bucket as S3-Compatible Bucket
    participant IngestSvc as Shaping & Mapping<br/>Pipeline
    participant ES as Elasticsearch 8.x<br/>(knowledge_s3_<tenant>_<name>)

    %% Phase 1: Tenant Profile Lookup
    rect rgb(30, 41, 59)
        Note over Client,ES: Phase 1: Tenant Profile Resolution
        opt Configure Tenant Profile (Optional)
            Client->>S3API: POST /api/ingest/s3/profiles<br/>{"id": "acme", "tenant": "acme", "bucket": "...", "endpoint": "..."}
            S3API->>ES: Store profile credentials (never returned in GET)
            S3API-->>Client: 200 OK
        end
        Client->>S3API: POST /api/ingest/s3?profile=acme&prefix=exports/&stream=true
        S3API->>ES: Resolve tenant profile & bucket config
        ES-->>S3API: Profile (tenant: acme, endpoint, keys)
        S3API-->>Client: SSE Frame [profile]: Resolved tenant & bucket
    end

    %% Phase 2: Per-Object Signed Fetch & Indexing
    rect rgb(15, 23, 42)
        Note over S3API,ES: Phase 2: Object Listing, Custom Signing & Streamed Indexing
        S3API->>S3Client: List matching objects (prefix / keys / limit)
        S3Client->>S3Bucket: Signed ListObjects request
        S3Bucket-->>S3Client: Matching object keys

        loop For Each S3 Object
            S3Client->>S3Bucket: Signed GetObject stream
            S3Bucket-->>S3Client: Object byte stream
            S3API-->>Client: SSE Frame [fetch]: Object key & byte size
            S3Client->>IngestSvc: Read array elements, shape fields, map & embed
            IngestSvc->>ES: Bulk index into knowledge_s3_{tenant}_{name}
            ES-->>IngestSvc: Indexed document count
            S3API-->>Client: SSE Frame [indexed]: Index name & record count
        end
    end

    %% Phase 3: Final Totals & Audit Log
    rect rgb(30, 41, 59)
        Note over S3API,ES: Phase 3: Ledger Logging & Stream Completion
        IngestSvc->>ES: Write audit entry to knowledge_ingest_log & import ledger
        S3API-->>Client: SSE Frame [done]: Total objects, records & indices created
    end
```


### File & HTTP Record Shaping Pipeline

```mermaid
flowchart LR
    %% Dark-slate & vibrant accent palette matching README.md
    classDef input fill:#1e293b,stroke:#38bdf8,stroke-width:2px,color:#f8fafc
    classDef shape fill:#0f172a,stroke:#a855f7,stroke-width:1.5px,color:#f3e8ff
    classDef gate fill:#1e1b4b,stroke:#f59e0b,stroke-width:2px,color:#fef3c7
    classDef store fill:#064e3b,stroke:#10b981,stroke-width:2px,color:#ecfdf5

    subgraph Sources["1. Input Sources"]
        direction TB
        F_Multi["Multipart / Piped File<br/>(POST /api/ingest/file)"]:::input
        F_HTTP["Remote URL Stream<br/>(POST /api/ingest/http)<br/><i>SSE every 0.5 MB if stream=true</i>"]:::input
    end

    subgraph Shaping["2. Record Parsing & Shaping"]
        direction TB
        Step1["<b>Parse & Extract</b><br/>mode: auto | blocks | lines | file<br/>array: extract nested array<br/>flatten: flatten nested objects"]:::shape
        Step2["<b>Filter & Identity</b><br/>include / exclude (prefix*)<br/>idField & idMode=create<br/><i>(Rejects existing IDs)</i>"]:::shape
        Step3["<b>Schema & Vectors</b><br/>Inferred or custom mapping<br/>embed: field list -> densevector"]:::shape
    end

    subgraph Decision["3. Execution Mode"]
        direction TB
        Dry{"dryRun=true?"}:::gate
        DryOut["Return Inferred Mapping<br/><i>(0 documents written)</i>"]:::input
    end

    subgraph Targets["4. Persistence & Audit"]
        direction TB
        Idx["<b>Elasticsearch Index</b><br/>knowledge_file_&lt;stem&gt;_&lt;stamp&gt;<br/>or named index (recreate / append)"]:::store
        Ledger["<b>Audit & Ledger</b><br/>knowledge_ingest_log<br/>/api/ingest/imports"]:::store
    end

    F_Multi & F_HTTP --> Step1 --> Step2 --> Step3 --> Dry
    Dry -->|"Yes"| DryOut
    Dry -->|"No"| Idx --> Ledger
```
  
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

