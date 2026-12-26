# tactical-core

Spring Boot port of the Tactical knowledge core: ingest documents out of Elasticsearch into
vector knowledge cores, search them with BM25, kNN or hybrid RRF, and synthesise cited answers
through an OpenAI-compatible Ollama endpoint. Chat takes an optional persona, imported from a
JSON file, so one body field switches the voice of the answer.

What it does:

- **Core ingestion** - a topic is expanded by the model into 10 to 14 terms, every expanded term
  is searched on its own across every source index, each document is tagged with the keywords its
  own snippet yields, embedded and bulk indexed into a knowledge core. The optional relevance pass
  scores the merged matches against the topic as it was asked - never against an expanded term -
  and keeps only what clears the threshold, so a term that strays is filtered before it is indexed.
- **Retrieval** - BM25 full text, dense vector kNN, and a hybrid that runs both and fuses the
  ranks with reciprocal rank fusion. Tag navigation is a kNN search restricted to the documents
  carrying a tag path.
- **RAG synthesis** - every hit is traced back to the document it came from, the model reads the
  full source rather than the stored snippet, and the answer cites its sources by number.
- **Operations** - the whole RAG turn behind one call, ingestion as a pollable background job
  that can also run on a timer, a core exported as NDJSON or CSV, and one overview report.
- **Insight** - the hits summarised into themes, and the keywords the findings never carried,
  each one completion over the titles and snippets already in hand.
- **Files** - a text, JSON, JSONL or CSV file posted in becomes its own index in a single call,
  with no model involved.
- **S3** - objects imported out of any S3-compatible bucket through one profile per tenant, with
  the tenant micro id in every index name; profiles listed, defined and removed while it runs.
- **Pipelines** - a pipeline is a JSON document in knowledge_pipelines: an ordered list of
  searches, tag counts, cited answers and model passes, listed, created, edited, run and deleted
  over /api/pipeline, and built from the component list the service publishes.
- **Schedules** - a timer per pipeline, each run stored in knowledge_pipeline_runs with a diff
  against the run before it: the hits, the timing and whether the answer moved.
- **Access** - a key per client over /api/keys, a call limit per key a minute, and the key id on
  every usage record, so the telemetry reads per client as well as per model.
- **Budgets** - a daily token cap per endpoint that warns or blocks, counted from the same usage
  log, and shown beside the totals in the live telemetry panel.
- **Reranking** - a pipeline step that reorders the hits on the query's own terms before the
  cited answer reads them, with no model call.
- **Incremental ingest** - every document is hashed on the way in, so a rebuilt core re-embeds
  only what changed instead of the whole wide net.

Two local services are all it needs: Ollama on http://localhost:11434 with its
OpenAI-compatible API at /v1, and Elasticsearch on http://localhost:9200. No cloud account and
no vendor SDK: the Elasticsearch calls are the same JSON the browser app sends, and every model
call uses the OpenAI wire format, so pointing a property at another OpenAI-style host is the
only change needed to swap providers.

## Contents

- [Quick start](#quick-start)
- [Requirements](#requirements)
- [Start the dependencies](#start-the-dependencies)
- [Build and run](#build-and-run)
- [Run it with Docker Compose](#run-it-with-docker-compose)
- [Configuration](#configuration)
- [Project structure](#project-structure)
- [Verify the installation](#verify-the-installation)
- [Postman](#postman)
- [The CLI](#the-cli)
- [Endpoints](#endpoints)
- [API reference in Markdown](#api-reference-in-markdown)
- [Sample data](#sample-data)
- [Personas](#personas)
- [Posting a file](#posting-a-file)
- [Pipelines](#pipelines)
- [Automation, export and reporting](#automation-export-and-reporting)
- [Troubleshooting](#troubleshooting)
- [Works for me](#works-for-me)

## Quick start

Four steps from a cold machine to a searched, cited answer:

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

The service answers on http://localhost:8080. GET /api/help answers every call in this README as
JSON, already addressed to the host you asked it from; format=text prints the curl sheet instead.

## Requirements

| What | Why | Check |
| --- | --- | --- |
| JDK 21 or newer | the pom targets 21; lower java.version for 17 | java -version |
| Maven 3.9 or newer | builds the jar | mvn -v |
| Ollama | chat and embeddings over its OpenAI-compatible API | curl http://localhost:11434/v1/models |
| One chat model, one embedding model | every ingest and answer calls both | ollama list |
| Elasticsearch 8.x | the source documents and the knowledge cores | curl http://localhost:9200 |

The API key is optional for a local Ollama, but the client always sends a Bearer token, so the
default is the placeholder value "ollama". Any OpenAI-compatible key works the same way.

## Start the dependencies

    ollama serve
    ollama pull llama3
    ollama pull nomic-embed-text

Elasticsearch, if you do not already run one:

    mkdir -p ./es-data
    docker run --rm -p 9200:9200 -e discovery.type=single-node -e xpack.security.enabled=false \
      -v "$PWD/es-data:/usr/share/elasticsearch/data" \
      docker.elastic.co/elasticsearch/elasticsearch:8.15.0

A single-node cluster with security off is the development setup the defaults expect. The
./es-data directory holds the indices, so the mount keeps them across container restarts. For a
secured cluster, set ES_USERNAME and ES_PASSWORD.

## Build and run

    mvn -q clean package

The jar lands in target/tactical-core-0.1.0.jar.

    java -jar target/tactical-core-0.1.0.jar

or during development, with hot reload of static resources:

    mvn spring-boot:run

The API answers on http://localhost:8080. A model stream can run for minutes, so the servlet
async timeout is raised to ten minutes in application.yml.

## Run it with Docker Compose

The whole stack is in docker/docker-compose.yml: the API built from docker/Dockerfile, Elasticsearch
with a named volume for its indices, Ollama with a named volume for its models, nginx in front of
Ollama, a one-shot job that pulls the models, and Keycloak for identity. No local JDK, Maven,
Elasticsearch, Ollama or Keycloak is needed for this path.

Everything the stack needs is in docker/, next to each other and away from the sources: the image,
the compose files and their overlays, the nginx template with its certs, and the CLI's images.
Compose resolves the paths inside those files against that folder, so the commands below go through
start.sh - or set COMPOSE_FILE once (a .env copied from .env.example carries it) and a plain
docker compose command from the project root works as written:

    ./start.sh --build

The jar is built when the image is built, so the app container only starts it: it runs in the
background with its output in /app/tactical.log, and the entrypoint waits for /api/health before
it reports ready - the same two steps the [Works for me](#works-for-me) block runs by hand, in
scripts/entrypoint.sh. Start it with REBUILD=true to have mvn package run again on the sources in
the image. The log is followed afterwards, so docker compose logs -f app shows the service's own
lines.

The whole scripts folder is in the image at /app/scripts, so the commands below run from inside the
stack, where the Compose service names resolve:

    docker compose exec app scripts/verify.sh http://localhost:8080 verify
    docker compose exec app scripts/import-personas.sh
    docker compose exec app ls /app            # pom.xml sample-data scripts src target

    ./start.sh --build

    # ollama-pull pulls the models named in docker/docker-compose.yml once ollama is healthy
    # (qwen3:0.6b and qwen3:latest by default); anything else is pulled the same way
    docker compose logs ollama-pull
    docker compose exec ollama ollama pull llama3
    docker compose exec ollama ollama pull nomic-embed-text

    # the API, the documentation page and the chat page
    curl -s http://localhost:8080/api/health
    open http://localhost:8080

    # the stack, and what each service is doing
    docker compose ps
    docker compose logs -f app
    docker compose down            # keeps both volumes, so indices and models stay

| Service | Host port | What it is |
| --- | --- | --- |
| app | 8080 | the jar from the Dockerfile, ES_URL and OLLAMA_BASE_URL pointed at the two services below |
| elasticsearch | 9200 | a single node with security off, indices in the es-data volume; 9200 answers on the host |
| ollama | 11434 | the model host, its OpenAI-compatible API at /v1, models in the ollama volume; bound to 127.0.0.1 in development |
| ollama-pull | - | a one-shot job: pulls the models docker/docker-compose.yml names once ollama is healthy, then exits |
| nginx | 80, 443 | one HTTPS door for the whole stack: /v1 to Ollama, everything else to the service, HTTP redirected to HTTPS |
| certs | - | a one-shot job: writes a self-signed pair into docker/nginx/certs when the folder holds none, then exits |
| keycloak | 8081 | Keycloak in dev mode, admin console at /admin, the realm in the keycloak-data volume |
| es-cli-http | - | the schema-aware CLI behind a small HTTP endpoint, which is what the seeded es-cli tool calls; on the stack network only |

Inside the stack every address is a Compose service name, never localhost: the app reaches
http://elasticsearch:9200 and http://ollama:11434/v1, and nginx reaches http://ollama:11434. A
container's own loopback is itself, which is why the nginx upstream is the service name and not
127.0.0.1.

Elasticsearch publishes 9200, so the cluster answers from the host directly - curl localhost:9200,
a browser, or a tool that talks to Elasticsearch on its own. Ollama publishes 127.0.0.1:11434 in this
development file, so the daemon answers this machine directly too, while /v1 through nginx stays the
door for everything else and that path needs a session. Neither is what the app waits on: it
reaches both by service name on the stack's own network, where no published port is involved. The
app also does not wait for Elasticsearch to be healthy or for the models to be pulled - it starts
as soon as the containers exist, and /api/health reports both dependencies, so a slow or broken one
shows in that answer instead of in a container that never comes up.

    curl -s "localhost:9200/_cluster/health?pretty"
    curl -s "localhost:9200/_cat/indices?v"      # every core and every imported file index
    docker compose exec elasticsearch curl -s localhost:9200   # the same, from inside the stack

### Development and production

docker/docker-compose.yml is the development file, and it publishes Ollama on the loopback address,
which is the one the service and .env.example already point at - so the plain command is all a local
session needs:

    ./start.sh --build
    curl -s http://127.0.0.1:11434/api/tags
    curl -s http://127.0.0.1:11434/v1/models

The binding is 127.0.0.1, not 0.0.0.0, so only this machine reaches it. Inside the stack the app
keeps calling http://ollama:11434/v1, and every outside caller still goes through nginx. Two overlays
change the port mapping:

| Overlay | Binds 11434 | Use it for |
| --- | --- | --- |
| docker/docker-compose.lan.yml | 0.0.0.0:11434 | another device on the network - a phone, a tablet, a second computer |
| docker/docker-compose.prod.yml | nothing | a deployment: the mapping is reset, so /v1 through nginx is the only door |

    # another device on the same network, by this machine's own address
    ./start.sh --lan
    curl -s http://<this-machine>:11434/api/tags

    # the production shape: nothing published for Ollama
    ./start.sh --prod

start.sh puts that list together, so the overlays are named once and in the right order:

    ./start.sh                  # the development stack
    ./start.sh --auth           # with the session gateway on
    ./start.sh --gpu --auth     # a card for Ollama, and the gateway
    ./start.sh --build --prod   # rebuilt, in the production shape
    ./start.sh --logs app       # follow one service
    ./start.sh --stop           # down, the volumes kept

Both overlays need Compose 2.24 or newer: !override and !reset are what change a mapping the main
file already declares, and an older release refuses them instead of quietly ignoring them. The lan
overlay is an exposure - while it runs, anyone who can route to the machine reaches a daemon that has
no authentication of its own, so keep it to a network you trust and take it down when the other
device is done. A host that must answer other machines with the session in place is served by nginx
itself, at https://<server name>/v1.

### When the container is slower than a local install

A model served from the ollama container can be a hundred times slower than the same model served by
an Ollama installed on the machine itself, and the cause is the card, not the network. A container
runs the model on the CPU unless a GPU is handed to it, and that is the whole gap: Metal on a Mac, or
CUDA on a card, against plain CPU inference. Docker Desktop on macOS cannot pass a GPU into a
container at all; on Linux, and on Windows through WSL2, the GPU overlay does it, with the NVIDIA
driver installed:

    ./start.sh --gpu
    docker compose exec ollama nvidia-smi        # the card, as the container sees it

Where the card cannot be passed in, keep the models on the host install and the rest of the stack in
Docker. The app reaches it through the seeded ollama-host endpoint, which points at
host.docker.internal - the name Docker Desktop gives the machine the containers run on, and the one
extra_hosts in docker-compose.yml adds on Linux:

    # the same two models the container pulls, on the host install
    ollama pull llama3 && ollama pull nomic-embed-text

    # the Ollama installed on this machine, with its own Metal or CUDA acceleration
    curl -s http://host.docker.internal:11434/api/tags
    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama-host/activate
    curl -s http://localhost:8080/api/llm/endpoints

Compare the two before blaming the network: one chat call timed on each endpoint says it in seconds.

    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama-docker/activate
    time curl -s -X POST http://localhost:8080/api/chat -H 'Content-Type: application/json' -d '{"prompt":"Say one word."}'
    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama-host/activate
    time curl -s -X POST http://localhost:8080/api/chat -H 'Content-Type: application/json' -d '{"prompt":"Say one word."}'

The first call on either endpoint pays for loading the model; OLLAMA_KEEP_ALIVE in docker-compose.yml
keeps the container's copy resident for half an hour after that, so the second call is the one to
compare. A script that walks the whole API - scripts/verify.sh - makes hundreds of calls, which is
why it feels the difference most. A Docker Desktop VM also has fewer cores than the machine unless
they are raised in its settings, and that shows up in the same place.

### The nginx proxy in front of Ollama and the service

nginx/templates/default.conf.template is the config, rendered into /etc/nginx/conf.d on start with
three values from the environment:

| Variable | Default | What it does |
| --- | --- | --- |
| OLLAMA_SERVER_NAME | localhost | the server_name of both server blocks, and the name the certificate must cover |
| OLLAMA_UPSTREAM | ollama:11434 | what /v1 proxies to; the Ollama service, port 11434 |
| APP_UPSTREAM | app:8080 | what everything else proxies to; the service itself |

The two server blocks are the ones the stack ships with: port 80 answers every request with a 301
to the same path over https, and port 443 terminates TLS and splits the traffic in two. /v1 is
Ollama, passed through unchanged. Everything else is the service - the documentation page at /,
the chat page at /chat, every /api call and the telemetry socket at /ws/telemetry - so one
certificate covers the whole stack and the API answers at the same address as the models. Both
locations carry the settings a stream needs: HTTP/1.1 with the Upgrade and Connection headers for
WebSockets, proxy_buffering off so tokens and SSE frames are not held back, and 3600 second read
and send timeouts so a long generation is not cut at sixty seconds. IP rate limiting and Basic Auth
are in the file, commented out, for an edge that is reachable from outside.

Ollama's own /api paths - /api/generate, /api/chat, /api/tags - stay on the daemon port 11434,
because /api through the proxy is the service's. Its OpenAI-compatible /v1 surface is the one the
proxy carries, and it is what the service itself uses for every model call:

    # the service, through the proxy instead of port 8080
    curl -sk https://localhost/api/health
    curl -sk https://localhost/api/models
    curl -sk https://localhost/api/cores
    open https://localhost/                     # the documentation page
    open https://localhost/chat                 # the chat page
    websocat -k wss://localhost/ws/telemetry    # the same telemetry socket, over TLS

The /v1 path is passed through unchanged, so the OpenAI-compatible surface answers through the
proxy exactly as it does on the daemon:

    # docker/nginx/certs starts empty, so the certs job in docker/docker-compose.yml writes a pair
    # for OLLAMA_SERVER_NAME into it before nginx starts; scripts/make-certs.sh does the same by
    # hand, and docker compose logs certs says which of the two happened
    docker compose logs certs

    # https://localhost/ is the default, and the self-signed pair covers localhost and 127.0.0.1,
    # so -k is the only thing the certificate asks for
    curl -sk https://localhost/v1/models
    curl -sk https://localhost/v1/chat/completions \
      -H "Content-Type: application/json" \
      -d '{"model":"llama3","messages":[{"role":"user","content":"One word: ocean."}],"stream":true}'

    # the same proxy by address
    curl -sk https://127.0.0.1/v1/models

    # the HTTP listener is a redirect, not a proxy
    curl -sI http://localhost | head -1

For a real name and a real certificate, mount the pair instead of generating it: put fullchain.pem
and privkey.pem in docker/nginx/certs (a symlink to /etc/letsencrypt/live/<name>/ works too), and set
OLLAMA_SERVER_NAME to that name - in a .env file at the project root, which start.sh passes to
compose, or in your shell before ./start.sh. The two ssl_certificate lines in the template name the
paths inside the container, so a different layout means editing those two lines as well.

The app itself talks to Ollama directly over the Compose network rather than through nginx: the
proxy is the door for clients outside the stack, and routing the service's own model calls through
TLS would add a certificate to trust for no gain.

### Keycloak, and the test set it is seeded with

The stack carries Keycloak in dev mode on http://localhost:8081: one container, no external
database, the realm in the keycloak-data volume. The admin console is at /admin and signs in with
the bootstrap admin of docker-compose.yml (KEYCLOAK_ADMIN and KEYCLOAK_ADMIN_PASSWORD, admin and
admin by default). Because the issuer of a token has to match the address it was fetched from,
KC_HOSTNAME is set to http://localhost:8081 as well; change it with KEYCLOAK_HOSTNAME when the
console is reached by another name.

scripts/keycloak-seed.sh creates the test set through kcadm.sh inside the container, so nothing has
to be installed on the host:

| What | Default | Where it is used |
| --- | --- | --- |
| realm | tactical | its own namespace, so the master realm stays untouched |
| client | tactical-api, secret tactical-api-secret | confidential, browser flow and password grant on, service account on, redirect to http://localhost:8080/* |
| realm role | analyst | a plain realm role, granted to the test user |
| user | test.user / test1234 | enabled, email verified, with the analyst role |

    ./start.sh keycloak                 # just that service, out of the same compose files
    scripts/keycloak-seed.sh

    # every object it created, read back from the admin API
    docker compose exec -T keycloak /opt/keycloak/bin/kcadm.sh get clients -r tactical
    docker compose exec -T keycloak /opt/keycloak/bin/kcadm.sh get users -r tactical

    # a token for the test user
    curl -s -X POST http://localhost:8081/realms/tactical/protocol/openid-connect/token       -d grant_type=password -d client_id=tactical-api       -d client_secret=tactical-api-secret       -d username=test.user -d password=test1234

The script is safe to run again: a realm, client, role or user that is already there is left alone,
and the role is granted whether the user was created now or earlier, so a partial run ends complete.
Every name and secret above is an environment variable of the script - KC_CLIENT, KC_CLIENT_SECRET,
KC_ROLE, KC_USER, KC_USER_PASSWORD, KC_URL, KC_ADMIN and KC_PASSWORD - and a first argument renames
the realm: scripts/keycloak-seed.sh myrealm.

### Enforcing, or only observing

tactical.session.mode (SESSION_MODE) picks what the check does, and neither choice needs an endpoint
opened by hand:

| Mode | What happens to a call without a session |
| --- | --- |
| enforce | refused with 401 and the way back to a login; the default |
| observe | let through, and written to the trail with the user it named, or anonymous |

Observe is how Keycloak sees all of the traffic without standing in front of it. The app resolves
whatever credential a call carried, records REQUEST with the route, the verb and the user, and then
answers exactly as it would have. Nothing is refused, so no line of code and no client has to be
opened up first. /api/session/status reports the mode it is in, which is why scripts/session.sh and
the CLI skip their login while the gateway only watches, and the trail is read as always:

    SESSION_MODE=observe ./start.sh app
    curl -sk https://localhost/api/session/status          # {"enabled":true,"mode":"observe",...}
    curl -sk https://localhost/api/session/audit           # the REQUEST lines, user or anonymous

A call to /v1 never reaches the app at all - nginx hands it to Ollama - so the edge records those
through /internal/session/validate, which in observe mode answers 200 with the user or anonymous
instead of 401. The liveness probe and the login bar's own poll of /api/session/status are not
recorded, because they would drown the trail without saying anything.

Switch back with SESSION_MODE=enforce (the default) once every client can log in: the same trail then
carries the refusals, and every call needs a session again.

### Turning the session gateway on

The development file leaves the gateway off: SESSION_ENABLED is false, so every call answers without
a login, nothing is refused and nothing reaches the trail. That is the shape a session on search,
ingest or pipelines wants. For work on the login, the session surface or the audit trail,
docker/docker-compose.auth.yml turns it on:

    scripts/keycloak-seed.sh                # once, if it was never seeded
    ./start.sh --auth                       # the stack, gated by the Keycloak login
    open https://localhost/                 # redirected to the Keycloak login

docker/docker-compose.prod.yml turns it on as well, so a deployment is gated whatever the development
default is. SESSION_MODE still picks what the gateway does there - enforce refuses a call without a
session, observe lets it through and writes it to the trail - and the switch back is the same
command without the overlay. The realm lives in its volume, so the seeded client and test user are
still there.

### The whole login, driven by curl

scripts/curl-flow.sh does what a browser does, without one: it reads the login form Keycloak
renders, takes its action URL, posts the test user's credentials, follows the redirect to
/api/session/callback and keeps the session key the callback sets. Then it uses that key to walk
the stack with real test data - the health of both dependencies, the cores, one small file ingested
and searched, the custom tools, Ollama's OpenAI surface through the same edge, the session list and
the audit trail - and ends with a key rotation, a logout, and the same anonymous answer it started
with:

    {"enabled":true,"authenticated":false,"login":"/api/session/login","reason":"Not logged in"}

    scripts/curl-flow.sh                     # https://localhost, the seeded test user
    scripts/curl-flow.sh https://my-host
    FLOW_QUERY="marine microplastics" scripts/curl-flow.sh
    FLOW_KEEP=1 scripts/curl-flow.sh         # keep the test index it writes

Every name it uses is an environment variable as well: KC_USER, KC_USER_PASSWORD, KC_CLIENT,
KC_CLIENT_SECRET, KC_REALM, KEYCLOAK_URL, FLOW_CORE and FLOW_QUERY. The key is carried as a bearer
token, so the writes need no CSRF token; the one write it makes with the cookie instead sends the
CSRF token from /api/session/status, and the same write without it is shown being refused.

The login itself lives in scripts/session.sh, which is sourced rather than run:

    . "$(dirname "$0")/session.sh"
    session_login "$BASE" || exit 1
    curl -sS "${AUTH[@]}" "$BASE/api/cores"

It probes /api/session/status first: with the gateway off it does nothing and AUTH stays empty, so
the same script works either way. Every script that talks to the API uses it - scripts/verify.sh,
scripts/test.sh, scripts/import-personas.sh and scripts/tactical, which logs in on its first call
unless a key or a session was given. scripts/session-check.sh drives the gateway itself.

## Configuration

Every setting has an environment variable with a localhost default in
src/main/resources/application.yml:

| Property | Environment variable | Default | Meaning |
| --- | --- | --- | --- |
| tactical.ollama.base-url | OLLAMA_BASE_URL | http://localhost:11434/v1 | OpenAI-compatible base URL |
| tactical.ollama.api-key | OLLAMA_API_KEY | ollama | Bearer token sent to the host |
| tactical.ollama.chat-model | OLLAMA_CHAT_MODEL | llama3:latest | model for chat, expansion and synthesis |
| tactical.ollama.embedding-model | OLLAMA_EMBED_MODEL | nomic-embed-text | model behind the vectors |
| tactical.llm.active | LLM_ACTIVE | ollama | the endpoint every model call goes to |
| tactical.llm.endpoints[0].id | - | ollama | the local host, always in the index |
| tactical.llm.endpoints[0].chat-model | OLLAMA_CHAT_MODEL | llama3:latest | its chat model |
| tactical.llm.endpoints[1].id | - | openai | a hosted provider in the same index |
| tactical.llm.endpoints[1].api-key | OPENAI_PROJECT_API_KEY | (empty) | its bearer token, read from the environment |
| tactical.llm.endpoints[1].chat-model | OPENAI_CHAT_MODEL | gpt-4o-mini | its chat and embedding models |
| tactical.llm.endpoints[2].id | - | ollama-https | the same Ollama behind the nginx proxy, over TLS |
| tactical.llm.endpoints[2].base-url | OLLAMA_PROXY_URL | https://localhost:443/v1 | where that proxy answers |
| tactical.llm.endpoints[2].insecure | - | true | accepts the stack's self-signed certificate |
| tactical.llm.endpoints[3].id | - | ollama-docker | Ollama by its compose service name |
| tactical.llm.endpoints[3].base-url | OLLAMA_DOCKER_URL | http://ollama:11434/v1 | reachable from inside the stack only |
| tactical.llm.endpoints[4].id | - | ollama-ngrok | the same Ollama behind an ngrok tunnel |
| tactical.llm.endpoints[4].base-url | OLLAMA_NGROK_URL | https://christy-ramentaceous-verbatim.ngrok-free.dev/v1 | where that tunnel answers |
| tactical.llm.endpoints[5].id | - | ollama-host | the Ollama installed on this machine |
| tactical.llm.endpoints[5].base-url | OLLAMA_HOST_URL | http://host.docker.internal:11434/v1 | reachable from inside a container |
| tactical.elastic.active | ES_ACTIVE | local | which endpoint below is used |
| tactical.elastic.index-prefix | ES_INDEX_PREFIX | knowledge_core_ | core index naming |
| tactical.elastic.endpoints[0].url | ES_URL | http://localhost:9200 | first cluster |
| tactical.elastic.endpoints[0].username | ES_USERNAME | (blank) | basic auth for that cluster |
| tactical.elastic.endpoints[0].password | ES_PASSWORD | (blank) | basic auth for that cluster |
| tactical.elastic.endpoints[1].url | ES_URL_2 | http://localhost:9201 | second cluster |
| tactical.search.default-top-k | - | 10 | hits per search when k is not sent |
| tactical.search.max-top-k | - | 200 | hard ceiling on k |
| tactical.search.wide-net-limit | - | 10000 | documents pulled per ingest query |
| tactical.search.rrf-k | - | 60 | fusion constant |
| tactical.rag.source-limit | - | 50 | sources handed to the model |
| tactical.rag.max-chars-per-source | - | 2500 | characters read from each original |
| tactical.rag.max-sentences | - | 6 | sentences kept per source |
| tactical.security.enabled | SECURITY_ENABLED | false | require an API key on every /api call |
| tactical.security.rate-limit-per-minute | SECURITY_RATE_LIMIT | 120 | calls a minute one key may make, 0 is no limit |
| tactical.security.header | SECURITY_HEADER | X-API-Key | the header a key travels in |
| tactical.budget.mode | BUDGET_MODE | warn | warn logs a spent cap, block refuses the call with 429 |
| tactical.budget.daily-tokens | BUDGET_DAILY_TOKENS | 0 | tokens the active endpoint may spend a day, 0 is no cap |
| tactical.pipeline.schedule.tick-ms | - | 30000 | how often the pipeline timer looks for due schedules |
| tactical.pipeline.schedule.initial-delay-ms | - | 30000 | wait before the timer first looks |
| tactical.personas.sample-file | PERSONA_SAMPLE_FILE | classpath:sample-data/personas-export.json | JSON imported at startup |
| tactical.personas.auto-import | PERSONA_AUTO_IMPORT | false | load that file on boot, which embeds every persona |
| tactical.personas.default-persona | PERSONA_DEFAULT | (empty) | persona used when a chat body names none |
| tactical.ingest.batch-size | INGEST_BATCH_SIZE | 10000 | records per bulk request on a file import |
| tactical.ingest.auto.enabled | INGEST_AUTO_ENABLED | false | switch for timed re-ingestion |
| tactical.ingest.auto.delay-ms | INGEST_AUTO_DELAY_MS | 900000 | pause between scheduled runs |
| tactical.ingest.auto.initial-delay-ms | INGEST_AUTO_INITIAL_DELAY_MS | 60000 | wait before the first run |
| tactical.ingest.auto.core-name | INGEST_AUTO_CORE | scheduled | core the schedule rebuilds |
| tactical.ingest.auto.embed | INGEST_AUTO_EMBED | true | embed the documents a timed run indexes |
| tactical.ingest.auto.queries | - | (empty) | topics that core is built from |
| server.port | SERVER_PORT | 8080 | HTTP port |
| spring.servlet.multipart.max-file-size | - | 2GB | largest file POST /api/ingest/file takes (max-request-size matches) |
| tactical.s3.default-profile | S3_DEFAULT_PROFILE | default | the profile a request lands on when it names none |
| tactical.s3.max-objects | S3_MAX_OBJECTS | 100 | ceiling on the objects one S3 call imports |
| tactical.s3.profiles[0].id | - | default | the profile name a request selects |
| tactical.s3.profiles[0].tenant | S3_TENANT | default | the tenant micro id every index of that profile is named with |
| tactical.s3.profiles[0].endpoint | S3_ENDPOINT | http://localhost:9000 | any S3-compatible host |
| tactical.s3.profiles[0].region | S3_REGION | us-east-1 | the region the signature is scoped to |
| tactical.s3.profiles[0].access-key | S3_ACCESS_KEY | minioadmin | the key that reads the bucket |
| tactical.s3.profiles[0].secret-key | S3_SECRET_KEY | minioadmin | the secret that signs the request |
| tactical.s3.profiles[0].bucket | S3_BUCKET | documents | the bucket that profile reads |
| tactical.s3.profiles[0].prefix | S3_PREFIX | (empty) | the key prefix a call imports when it names none |
| tactical.s3.profiles[0].path-style | S3_PATH_STYLE | true | true for MinIO and Ceph, false for AWS |

A copy of the variables with their defaults is in .env.example.

### Multiple Elasticsearch endpoints

Endpoints are a list, not a single URL. Add as many as you run, give each a label, and pick one
with ES_ACTIVE. A label that matches nothing falls back to the first entry, so a typo never
takes the service down. Each entry carries its own optional basic auth credentials:

    tactical:
      elastic:
        active: cluster-b
        endpoints:
          - label: cluster-a
            url: http://localhost:9200
            username: ""
            password: ""
          - label: cluster-b
            url: http://localhost:9201
            username: elastic
            password: secret

## Project structure

    tactical-core/
      pom.xml
      .env.example
      README.md
      .dockerignore                   what the build context leaves out
      start.sh                        the stack with the overlays named: --auth, --gpu, --lan, --prod
      docker/                         everything the stack needs to run, out of the way of the sources
        Dockerfile                    the service image: Maven builds the jar, a JRE runs it
        docker-compose.yml            the stack: app, Elasticsearch, Ollama, nginx, Keycloak
        docker-compose.lan.yml        overlay: publishes Ollama on every interface, for another device
        docker-compose.prod.yml       overlay: the production shape, nothing published for Ollama
        docker-compose.auth.yml       overlay: the session gateway on, for a login or the trail
        docker-compose.gpu.yml        overlay: gives the Ollama container an NVIDIA card, on Linux
        nginx/templates/default.conf.template  the nginx config, rendered with OLLAMA_SERVER_NAME
                                      and OLLAMA_UPSTREAM on start
        nginx/certs/                  fullchain.pem and privkey.pem, mounted into nginx
        npm/Dockerfile                the schema-aware Elasticsearch CLI as an image of its own
        npm/Dockerfile.http           the same CLI behind the HTTP endpoint the tool registry calls
      scripts/make-certs.sh           a self-signed pair for a local run
      scripts/keycloak-seed.sh        the Keycloak test set: realm, client, role and user
      scripts/curl-flow.sh            the whole login by curl, then the stack with test data
      scripts/session-check.sh        the session gateway on its own: refusals, the redirect, the trail
      scripts/entrypoint.sh           the container's start: run the built jar, wait for health,
                                      then follow tactical.log
      docs/README.md                  the API reference: every area, and every endpoint at a glance
      docs/endpoints/*.md             one file per area: the calls as a table, then as curl
      scripts/verify.sh               every pipeline, PASS or FAIL, exit code = failures
      scripts/test.sh                 the same calls as plain curl pipelines
      scripts/test-pipelines.sh       the thirty-one sample pipelines only, PASS or FAIL
      scripts/import-personas.sh      imports a persona file into a running service
      scripts/import-samples.sh       loads every file in sample-data into the cluster
      scripts/import-wikipedia.sh     every wikipedia chunk of sample-data/wikipedia into one index
      scripts/tactical                the REST API from the shell, one command per task
      sample-data/documents.ndjson    27 source documents, one per line
      sample-data/quotes.csv          36,937 quotes with author and tags
      sample-data/personas-export.json 415 personas, imported at startup
      postman/tactical-core.postman_collection.json  every endpoint as an importable collection
      src/main/resources/application.yml
      src/main/java/com/tactical/core/
        TacticalCoreApplication.java
        api/        Dtos, ApiException, ErrorHandler
        config/     TacticalProperties, WebConfig
        service/    EsClient, OllamaClient, EmbeddingService, IndexService, Keywords,
                    SearchService, RagService, IngestService, PersonaService, RagChatService,
                    IngestJobService, IngestAutomation, ExportService, ReportService,
                    InsightService, SampleService, FileRecords, FileMapping, FileIngestService,
                    TextTransformService, PromptEnhanceService, PersonaRouter,
                    ExpertiseRanker, SolutionService, PipelineService, PipelineRunner,
                    PipelineComponents, PipelineSamples, ConversationService, LlmEndpoints,
                    EmbeddingBenchmark, TokenUsage, TelemetryFeed
                    web/        Chat, Conversation, Persona, PersonaRoute, Solution, Search, Core, Rag, RagChat, LlmEndpoint,
                            Embedding, Usage, Telemetry,
                            Ingest, IngestJobs, Export, Report, System, Insight, Sample, File, Text, Prompt,
                            Pipeline, Help, Favicon controllers, TelemetrySocket

## Verify the installation

One script runs every pipeline below in order and prints PASS or FAIL with the HTTP status, the
time the request took and a one-line digest of the answer it got back:

    scripts/verify.sh                                  # http://localhost:8080, core "verify"
    scripts/verify.sh http://host:8080 mycore
    VERIFY_QUERY="microplastics in marine food webs and marine conservation" scripts/verify.sh
    VERIFY_TIMEOUT=300 scripts/verify.sh               # per-request limit, 180s by default

It stops at once when the service does not answer at all, bounds every request, closes every
section with its own tally, and ends with a table of the sections, the total time, the request
count and the slowest call, then the list of every failed check. Its exit code is the number of
failures. The file ingest
endpoint is covered as well: the dry run writes nothing, a wrapped array is imported by its
elements only, the shaping options and two CSV shapes are checked, recreate=false is refused
with 409, append=true adds a second file to an index that is already there and keeps the first
file's documents (only the fields the index does not have yet are added, so a field the first
file typed differently keeps its type instead of failing the append), idMode=create rejects the
ids already stored, a JSON body without an array has
to answer 400, and the import ledger is read back. Every file in sample-data is posted at the
endpoint too: the 27 NDJSON documents are indexed, the 415 entry persona export is trimmed to
three fields and
indexed, and the 36,937 row quote corpus is parsed by a dry run.
The four text passes are checked too: correction, translation, improvement and variation each
answer, a named pass answers on its own, and a translate with no target or an unknown focus has
to be refused with 400. The pipeline endpoints are
covered as well: the samples are listed, the component list is read, the seeded
embedding-benchmark pipeline is run so every embedding model of the endpoint index is timed, a
pipeline is created, a component is appended to it, it is run, renamed, stripped of a step and
deleted. Conversations
are checked with several user turns in one body: the thread is read back in the order it was
sent, the last user turn is answered and appended, and a follow-up posting the new turn alone
lands on the same thread.

scripts/test.sh is the same pipeline as plain curl calls: it counts nothing and prints every
response as it arrives with its HTTP status, so one step can be read on its own or piped into jq:

    scripts/test.sh                                    # http://localhost:8080, core "verify"
    scripts/test.sh http://host:8080 mycore
    TEST_QUERY="microplastics in marine food webs and marine conservation" scripts/test.sh
    TEST_TIMEOUT=300 scripts/test.sh                   # per-request limit, 180s by default

### The same pipelines by hand

In the order they should pass:

    # 1  service up, both dependencies reachable
    curl -s http://localhost:8080/api/health
    curl -s http://localhost:8080/api/models

    # 2  personas: import the shipped export, then read the registry
    curl -s -X POST http://localhost:8080/api/personas/import -H "Content-Type: application/json" \
      -d '{"path":"classpath:sample-data/personas-export.json"}'
    curl -s http://localhost:8080/api/personas

    # 3  define the Marine Biologist inline: every persona call below names it, so it stays
    curl -s -X POST http://localhost:8080/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'
    curl -s http://localhost:8080/api/personas/marine-biologist

    # 3b define a second one, read it back by its id, then remove it
    curl -s -X POST http://localhost:8080/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Reviewer","instructions":"List the three weakest points of the microplastic monitoring plan.","tone":"Blunt"}'
    curl -s http://localhost:8080/api/personas/reviewer
    curl -s -X DELETE http://localhost:8080/api/personas/reviewer

    # 4  a complete answer, then a streamed one - with and without a persona
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Name one species that ingests microplastics, in one word."}'
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Name one species that ingests microplastics, in one word.","persona":"marine-biologist"}'
    curl -sN -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web."}'
    curl -sN -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web.","persona":"marine-biologist"}'

    # 4b the four text passes, and one named pass of each - correct, translate, improve, variation
    curl -s http://localhost:8080/api/text/modes
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"The survey relies on manpower to cover the reef.","mode":"correct","focus":"bias"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Every beach tells the same story.","mode":"translate","focus":"transcreation","target":"German"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Our survey covers twelve beaches.","mode":"improve","focus":"seo","keywords":"microplastics, marine conservation"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Microplastics are in every sample we took.","mode":"variation","focus":"hooks","count":4}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"their going too survey the reef tommorow","mode":"correct"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"The microplastic survey covers twelve beaches in the marine protected area.","mode":"translate","target":"German"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Microplastic concentrations are highest inside the marine protected area.","mode":"variation","count":3,"tone":"formal"}'

    # 4c one rough prompt rewritten, one fragment expanded, then a blank prompt refused
    curl -s http://localhost:8080/api/prompt/styles
    curl -s -X POST http://localhost:8080/api/prompt/enhance -H "Content-Type: application/json" \
      -d '{"prompt":"write about our microplastic monitoring programme","style":"detailed","audience":"the marine conservation board"}'
    curl -s -X POST http://localhost:8080/api/prompt/expand -H "Content-Type: application/json" \
      -d '{"prompt":"microplastics in the North Sea","audience":"the marine conservation board"}'

    # 4d which imported persona should answer this prompt, then that answer
    curl -s -X POST http://localhost:8080/api/personas/route -H "Content-Type: application/json" \
      -d '{"prompt":"which marine species take up microplastics fastest?"}'

    # 5  no cores yet on a fresh install
    curl -s http://localhost:8080/api/cores

    # 6  every shipped sample file in one run: documents, quotes and personas
    scripts/import-samples.sh
    #    the documents on their own, into a source index of your own naming
    curl -s -X POST http://localhost:8080/api/samples/import -H "Content-Type: application/json" \
      -d '{"index":"knowledge_source_mine"}'
    #    the quote corpus on its own
    curl -s -X POST http://localhost:8080/api/samples/import-quotes -H "Content-Type: application/json" \
      -d '{}'

    # 7  ingest a core: expand, one search per term, tag, bulk index (embed off, so the run is fast)
    curl -s -X POST http://localhost:8080/api/ingest -H "Content-Type: application/json" \
      -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":false}'
    #    the same with the relevance pass on: the merged matches are scored against the topic as it
    #    was asked, and everything below 0.4 is filtered before it is tagged
    curl -s -X POST http://localhost:8080/api/ingest -H "Content-Type: application/json" \
      -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":false,"resultLimit":20,"relevanceCheck":true,"relevanceThreshold":0.4}'

    # 8  the core exists, and its vector field is readable
    curl -s http://localhost:8080/api/cores/verify/mapping
    #    repair a core whose mapping predates embeddings
    curl -s -X POST http://localhost:8080/api/cores/verify/mapping

    # 9  BM25, kNN and hybrid - one body, three modes
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","mode":"text","k":5}'
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","mode":"knn","k":5}'
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","mode":"hybrid","k":5}'

    # 10 tag scoped kNN, then the tag counts behind the navigation
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"tags":["microplastics in marine food webs and marine conservation"],"cores":["knowledge_core_verify"]}'
    curl -s -X POST http://localhost:8080/api/search/tags -H "Content-Type: application/json" \
      -d '{"cores":["knowledge_core_verify"]}'

    # 11 what the hits say, the keywords to try next, the questions they leave open, the evidence
    #    they lack, then the inventory of what was retrieved - each searches itself on hits:[]
    curl -s -X POST http://localhost:8080/api/search/summary -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'
    curl -s -X POST http://localhost:8080/api/search/keywords -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'
    curl -s -X POST http://localhost:8080/api/search/questions -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'
    curl -s -X POST http://localhost:8080/api/search/gaps -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'
    curl -s -X POST http://localhost:8080/api/search/inventory -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'

    # 12 RAG - paste the hits array of the hybrid response into the body
    curl -s -X POST http://localhost:8080/api/rag/synthesize -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'

    # 13 the same ingest as a background job: submit, list, read by id, cancel
    curl -s -X POST http://localhost:8080/api/ingest/jobs -H "Content-Type: application/json" \
      -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":false}'
    curl -s http://localhost:8080/api/ingest/jobs
    curl -s http://localhost:8080/api/ingest/jobs/{id}
    curl -s -X DELETE http://localhost:8080/api/ingest/jobs/{id}

    # 14 the whole RAG turn in one call, answered as a persona
    curl -s -X POST http://localhost:8080/api/rag/chat -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","mode":"hybrid","k":5,"persona":"marine-biologist"}'

    # 15 both export formats, then the installation's own report
    curl -s "http://localhost:8080/api/export/cores/verify?format=ndjson&limit=5"
    curl -s "http://localhost:8080/api/export/cores/verify?format=csv&limit=5"
    curl -s http://localhost:8080/api/reports/overview

    # 16 drop the test core
    curl -s -X DELETE http://localhost:8080/api/cores/knowledge_core_verify

Modes are text (BM25), knn (dense vectors) and hybrid (both, fused with RRF); a search body
carrying tags becomes the tag-scoped kNN search. Each stream frame is an SSE data line with
either a delta or a final done event carrying the token count and the persona.

### Every endpoint as JSON

GET /api/help answers the whole scripted sequence itself, as JSON: twenty-one numbered blocks, each
with the calls it makes, and each call with its command, its verb and its path, already addressed
to the host you ask it from. Block 15 runs all thirty-one seeded pipelines, one command each.

    curl -s http://localhost:8080/api/help | jq '.blocks[] | .title'
    curl -s "http://localhost:8080/api/help?core=news&query=risk" | jq '.blocks[4].calls[].command'
    curl -s "http://localhost:8080/api/help?format=text" > endpoints.sh && bash endpoints.sh

The order is the order scripts/verify.sh uses, so the sheet that format=text answers also runs top
to bottom as a shell script; the last line, which deletes the core, is marked destructive.

## API reference in Markdown

The same catalog the documentation page and the copy-paste sheet are built from is also written out
as Markdown, so an editor, a wiki or a code review can read the API without a running service:

    docs/README.md                  the conventions, the areas, and every endpoint at a glance
    docs/endpoints/install.md       one file per area: a table of its calls, then the calls as curl

There are fourteen area files - install, keys, llm, pipeline, ingest, search, rag, chat, text,
prompt, solution, prompts, scroll and cores - and the index lists every call with the area it
belongs to, so a search for a path lands on the file that documents it. This README, the page at
the root and the sheet at /api/help are generated from that one list, so an endpoint is documented
in all of them or in none.

## Postman

The whole API also ships as a Postman collection,
postman/tactical-core.postman_collection.json: fifteen folders, one request per endpoint, every
body already written, and the values a run needs held in collection variables instead of typed
into each request.

1. **Import it.** In Postman, Import > File, then choose
   postman/tactical-core.postman_collection.json. The collection opens as fifteen folders, in the
   order this guide and /api/help use.
2. **Point it at your service.** Open the collection, tab Variables, and check baseUrl: it is
   http://localhost:8080, the port the jar listens on. Every other variable already holds a usable
   value; edit core and query to work on your own topic.
3. **Send 1 Installation > Health.** It answers ollama and Elasticsearch reachability, the core
   count and the persona count, so a missing dependency shows up here instead of in a later
   request.
4. **Make the voice the later calls name.** 3 Personas > Import the shipped export loads the 415
   personas, and 3 Personas > Define Marine Biologist defines the persona the chat, conversation,
   RAG and solution requests send as persona={{persona}}.
5. **Build the core the reads depend on.** 11 Ingestion > Core from topics indexes {{core}}, which
   the search, RAG, core and export requests all read. The pipeline requests need that core and the
   thirty samples the service writes at startup.
6. **Copy ids forward.** Create a conversation and its conv_ id goes into conversationId, which the
   read, append and delete requests use; submit an ingest job and its id goes into jobId, which the
   job read and cancel requests use.
7. **Keep the hosted token out of the file.** openaiKey is empty on purpose: the token lives in
   OPENAI_PROJECT_API_KEY, never in the collection. Paste it into openaiKey, then send 2 LLM
   endpoints > Define OpenAI and > Activate an endpoint. Left empty, ollama answers and the openai
   entry carries no token.

The variables, all editable on the collection Variables tab:

| Variable | Default | What it is |
| --- | --- | --- |
| baseUrl | http://localhost:8080 | the service |
| core | verify | the core the ingest and core requests build and read |
| coreIndex | knowledge_core_verify | that core as an index name |
| query | microplastics in marine food webs and marine conservation | the topic every search, ingest and pipeline run uses |
| persona | marine-biologist | the persona a chat turn is answered in |
| llmEndpoint | openai | the endpoint 2 LLM endpoints defines and activates |
| openaiKey | (empty) | the hosted token, never stored in the file |
| conversationId | (empty) | the id a create-conversation request fills in from the conversation it just created |
| jobId | (empty) | the id the ingest job submit prints |
| pipelineId | hybrid-cited-answer | a seeded pipeline |
| remoteUrl | https://example.com/data.json | the file 11 Ingestion > Import a url fetches |
| s3Profile | default | the S3 profile a bucket import uses |
| localFile | sample-data/quotes.csv | the file the multipart uploads post |

A request whose description says it is destructive deletes something: the core, a persona, a
conversation, a pipeline, an ingest job or an S3 profile. Every other request only reads or adds.
The collection is the same ground the copy-paste sheet covers, so a request that fails can be
compared with its curl line from /api/help.

## The CLI

The API is complete, but a task needs two or three calls in the right order, with the ids of the
first pasted into the second. scripts/tactical does that ordering once, and takes the shortest
route the API offers for each task:

| Command | What it does | Calls it saves |
| --- | --- | --- |
| scripts/tactical health | both dependencies, the core count, the persona count | - |
| scripts/tactical cores | every core with its documents and its vectors | - |
| scripts/tactical search "query" | one retrieval: --mode text, knn or hybrid, --k, --tags | - |
| scripts/tactical ask "question" | retrieval and a cited answer | one request instead of a search whose hits are pasted into a synthesis |
| scripts/tactical chat "prompt" | one chat turn: --persona | - |
| scripts/tactical route "prompt" | the persona that should answer, and its answer | - |
| scripts/tactical pipeline list | the stored pipelines | - |
| scripts/tactical pipeline run id [query] | the whole multi-step run | one request for every step of the run |
| scripts/tactical ingest "topic" | build a core, synchronously: --core, --relevance, --threshold | no job to poll |
| scripts/tactical ingest "topic" --watch | the same work as a job, followed until it ends | the submit, the poll and the read, with a progress meter |
| scripts/tactical jobs | every ingest job: show id, cancel id | - |
| scripts/tactical import url url | fetch and index a file: --index, --id-field, --dry-run | the streamed import, with a progress bar |
| scripts/tactical import s3 | index a bucket: --profile, --prefix, --keys, --limit | the streamed bucket import, one bar over the objects |
| scripts/tactical queue list | every stored queue: show id, run id, delete id | - |
| scripts/tactical queue new name | define one: --prompt "text", --items a,b,c or --items @file | - |
| scripts/tactical export core | the whole index as NDJSON | pages of /api/scroll, so the 10,000 document export cap never applies |
| scripts/tactical usage | the counters, the per-model split and the daily budget | - |
| scripts/tactical keys | every key with its rate and its spend | - |
| scripts/tactical keys new name | create a key: --per-minute | - |
| scripts/tactical personas | the registry | - |

Configure it once, in your shell or in ~/.bashrc:

    export TACTICAL_BASE=http://localhost:8080
    export TACTICAL_KEY=tac_...        # only when tactical.security.enabled=true

    scripts/tactical ask "which species take up microplastics fastest?" --persona marine-biologist
    scripts/tactical pipeline run reranked-cited-answer "microplastics in marine food webs"
    scripts/tactical search "microplastics" --mode knn --k 5
    scripts/tactical export verify --out verify.ndjson --size 1000

Every command also takes --base, --key and --json: --json prints the answer exactly as it
arrived, so a pipe into another tool gets the wire format instead of the table. scripts/tactical
--help prints the same list.

Output is coloured when it goes to a terminal (TACTICAL_COLOR=auto, always or never, or
--no-color), and a long call draws a tqdm-shaped progress bar on stderr (TACTICAL_PROGRESS=auto,
always or never, or --no-progress): the pages of an export, the objects of a bucket import, the
megabytes of a url import, the indexed count of a job. The bar goes to stderr, so the answer on
stdout is never polluted for a pipe into jq or a file.

Nothing beyond curl, sed, awk and python3 is needed: the tables are printed by one small Python
program inside the script, so the same file runs unchanged on a bare machine. A command that
fails exits non-zero, which is what a script or a CI step checks.

## Custom tools

The registry is a small set of named HTTP requests the API can make on its behalf: a method, a
url, a few headers and a body, each able to carry a {{placeholder}} a run fills from its args. Four
tools are seeded, in this order:

| Tool | What a run does |
| --- | --- |
| curl | the generic request: pass url, and method, headers or body when the request needs them |
| service-health | reads the service's own /api/health: both dependencies and the core count |
| recent-telemetry | reads /api/telemetry: the newest model calls, and pass limit to cap how many |
| es-cli | runs the schema-aware Elasticsearch CLI through its HTTP wrapper, with the CLI's own arguments |

An arg a tool does not name in a placeholder is appended to the url as a query parameter, which is
how recent-telemetry takes an optional limit. A seeded tool cannot be deleted; a name that is
already stored is replaced instead of added twice.

    curl -s http://localhost:8080/api/tools
    curl -s -X POST http://localhost:8080/api/tools/service-health/run       -H 'Content-Type: application/json' -d '{}'
    curl -s -X POST http://localhost:8080/api/tools/recent-telemetry/run       -H 'Content-Type: application/json' -d '{"args":{"limit":5}}'
    curl -s -X POST http://localhost:8080/api/tools/es-cli/run       -H 'Content-Type: application/json' -d '{"args":{"args":"-i _all --list-fields"}}'

The two operational tools ask the service itself, so a run forwards the caller's own session cookie
or bearer key: the same check that let the caller in lets the tool through, and no path is opened
up to make them work. Under the compose stack the session gateway therefore applies to them exactly
as it applies to every other call.

The es-cli tool calls es-cli-http, the CLI behind a small HTTP endpoint (docker/npm/server.mjs,
docker/npm/Dockerfile.http), because a shell command is not something the registry can make. That wrapper
accepts the CLI's read-only flags only, refuses --es-url so it stays pinned to this stack's cluster,
runs nothing through a shell, and holds each run to a timeout (ES_CLI_TIMEOUT_MS, 60s by default)
and an output cap (ES_CLI_MAX_OUTPUT, 20000 characters). The app container reaches it as
http://es-cli-http:8090 on the stack network. The development file also publishes it on
127.0.0.1:8090, so it can be tried from this machine - curl localhost:8090/health - while
docker/docker-compose.prod.yml resets that mapping, so a deployment opens no port for it.

## Endpoints

Open http://localhost:8080 in a browser and the root answers with the whole catalog as one HTML
page: every endpoint grouped in a table, with the copy-paste sheet one link away. Every GET path is
a link that opens its answer in a new tab, and every row carries a TEST link that loads the request
into the tester at the top of the page - edit the body there, press SEND, and the status and the
answer are printed underneath, with the method, the full address it went to and the answer itself.
The arguments box takes a JSON object such as {"limit": 5} or a plain query string such as
limit=5: a GET, DELETE or WS call appends them to the address as query parameters, and a POST or
PUT sends the object as the JSON body, so the same box works for both kinds of call.
Under the tester sits the Live telemetry panel: it reads the newest
records from /api/telemetry on load, subscribes to ws://localhost:8080/ws/telemetry, and puts every
completed model call on top of its list as it happens, with the running call and token totals beside
it, so a call made in another shell shows up without a reload. It is the service's own ApiDocs
controller, so the page is built from the same list this table follows and needs no build step.

### The chat page

http://localhost:8080/chat is the same service with a face: one selector for the LLM endpoint index,
where changing the selection activates that host, and one thread. Every turn is posted to
POST /api/chat/conversation, so the thread is stored in knowledge_conversations, the reply comes
back as its last turn, and a follow-up continues the same conversation by its id. The THREAD picker
lists the stored conversations - the first user turn of each is its label - so an earlier thread is
read back in full by choosing it, and NEW starts a conversation that is stored with its first turn.
The newest conversation is opened again on load, so a reload continues where it left off.
The voice comes from a second selector over /api/personas: its first option is the default voice,
the rest are the imported personas by name, and the picker follows the thread's own voice when one
is opened. Every turn streams from POST /api/chat/stream, so each delta is printed as it arrives,
and the finished pair is then stored by POST /api/chat/conversation with reply=false - the thread
is kept without a second model call. The page is a single HTML document with no build step, so it
ships inside the jar as it is.

| Method | Path | Body | Returns |
| --- | --- | --- | --- |
| GET | / | - | the API documentation page: every endpoint as one HTML table, each row with a TEST link that sends the request from the page and prints the answer beside it, and the Live telemetry panel that subscribes to /ws/telemetry and shows each completed model call as it arrives |
| GET | /chat | - | the chat page: one endpoint selector, a picker over the stored conversations and a new button, every turn stored by POST /api/chat/conversation |
| GET | /api/help | optional core and query | every scripted call as one copy-paste curl command |
| GET | /api/health | - | ollama and elasticsearch reachability, core count, persona count |
| GET | /api/models | - | the model ids the host serves |
| GET | /api/llm/endpoints | - | the active id, and every endpoint: id, label, baseUrl, both model names, whether a token is set, active |
| POST | /api/llm/endpoints | id (or label), baseUrl, chatModel, embeddingModel, apiKey, optional active | the stored endpoint, its token reported as set |
| POST | /api/llm/endpoints/{id}/activate | - | the endpoint every model call now goes to |
| DELETE | /api/llm/endpoints/{id} | - | the id that was removed and the new active one; the last entry cannot go |
| POST | /api/llm/embeddings/benchmark | optional text, runs, models, activate | every model of the index whose id carries "embed" plus each endpoint's configured model timed on one probe, fastest first, with the winner, the same rows as a plain-text table, and the endpoint activated when activate is true |
| GET | /api/llm/usage | query: limit | the model calls the API made with their user prompts, the input and output tokens over all of them, the per-model and per-key breakdowns, the newest calls and the budget of the active endpoint |
| GET | /api/keys | - | whether a key is required, the header it travels in, and every key with its rate, its calls and its tokens |
| POST | /api/keys | name, optional perMinute | the created key, its secret shown once, and the header to send it in |
| DELETE | /api/keys/{id} | - | the id that was removed and how many keys are left |
| GET | /api/telemetry | query: limit | the newest usage records as an OpenAI-style list (object, data, totals, models, has_more), the live subscriber count and the subscription path |
| WS | /ws/telemetry | - | a subscription: one telemetry.event frame per completed model call, carrying the connection, the model, the prompt and the OpenAI usage object |
| GET | /api/personas | - | id, name, directive and source of every imported persona |
| GET | /api/personas/{id} | - | one persona by id or name, 404 when unknown |
| POST | /api/personas | name, instructions, optional description, tone, category, icon, expertise_areas, tags | the stored persona, with the directive built from it |
| POST | /api/personas/import | optional path (classpath: or absolute) | total, created, skipped, log, and every persona written to knowledge_personas with a vector from its expertise areas and tags |
| DELETE | /api/personas/{id} | - | the id that was removed |
| POST | /api/personas/route | prompt, optional model | the persona id that should answer, chosen by vector similarity to the persona index, why, the two runners-up, the answer itself, model, timeMs |
| POST | /api/solution | task, optional style (balanced, concise, detailed, technical, creative - the enhancement, not a translation), top and model | the task, its enhancement, expertise_areas ranked across the registry, the personas behind them, the solution, its ten point agenda and tookMs - the run trace is not returned |
| POST | /api/chat | prompt or messages, optional model, optional persona | answer, model, persona, timeMs |
| POST | /api/chat/stream | prompt or messages, optional persona | SSE frames: delta, then done with tokens and persona |
| POST | /api/chat/conversation | optional metadata, messages (items is accepted too), persona, model, reply | the created conversation with persona, persona_name, persona_reason, model, and the answer appended as the last turn; the persona instructions element is the system message of that answer |
| GET | /api/chat/conversation | query: limit | object list, data, first_id, last_id, has_more |
| GET | /api/chat/conversation/{id} | - | one conversation, 404 in the OpenAI error envelope |
| POST | /api/chat/conversation/{id} | optional metadata, messages, persona, model, reply | the conversation, with the turns the body carried appended to the stored thread and a new user turn answered in the voice already recorded |
| DELETE | /api/chat/conversation/{id} | - | id, object conversation.deleted, deleted true |
| POST | /api/queue | name, prompt, items, optional model | the stored queue: its slug id, prompt, model, item count and every string |
| GET | /api/queue | query: limit | every stored queue, newest change first, with the counts of its last run |
| GET | /api/queue/{id} | - | one queue, 404 when unknown |
| POST | /api/queue/{id}/run | - | queue, run, model, items, ok, failed, tookMs and one row per string (n, item, answer, ok, error) |
| GET | /api/queue/{id}/runs | query: limit | the stored runs of that queue, newest first, each with every answer it got |
| DELETE | /api/queue/{id} | - | id, deleted true; the runs already made stay in the log |
| POST | /api/text/transform | text, mode (correct, translate, improve, variation), optional focus, target, tone, count, audience, format, keywords, model | mode, focus, the transformed text, alternatives, notes, model, timeMs |
| GET | /api/text/modes | - | the four modes, what each does, whether it needs a target language, its default pass and every named pass it carries |
| POST | /api/prompt/enhance | prompt, optional style (balanced, concise, detailed, technical, creative), audience, model | the rewritten prompt, what was added, style, model, timeMs |
| POST | /api/prompt/expand | prompt, optional audience and model | the expanded prompt as a complete brief, what was added, style "expanded", model, timeMs |
| GET | /api/prompt/styles | - | the five rewrite styles and what each one changes |
| POST | /api/search | query, mode, k, cores, tags | hits, total, tookMs, scopeNote |
| POST | /api/search/tags | cores | tag and count pairs |
| POST | /api/search/summary | query, optional hits, limit and model | summary, model, results, tookMs - the search runs first when the body carries no hits |
| POST | /api/search/keywords | query, known, hits, optional limit and model | keywords (term, why), model - an empty hits array runs the search first |
| POST | /api/search/questions | query, optional hits, limit and model | questions (question, why), model, results, tookMs - an empty hits array runs the search first |
| POST | /api/search/gaps | query, optional hits, limit and model | gaps (gap, why, nextQuery), model, results, tookMs - an empty hits array runs the search first |
| POST | /api/search/inventory | query, optional hits, limit | query, total, sources (source, count), tags (tag, count), entries (id, title, source, tags, chars) - no model call |
| GET | /api/cores | - | index, label, documents, hasVectors, dims |
| GET | /api/cores/{name}/mapping | - | the vector field, or 404 |
| POST | /api/cores/{name}/mapping | - | adds the vector field, reports the accepted form |
| DELETE | /api/cores/{name} | - | deletes the core index |
| POST | /api/scroll | index, optional query or esQuery, size, ttl | scroll_id, the first page, returned, total, hasMore, done |
| POST | /api/scroll/next | scrollId, optional ttl | the next page of the open cursor |
| POST | /api/scroll/clear | scrollId | the id that was released, and whether the cluster still had it |
| GET | /api/prompts | - | index, count and every stored prompt: id, name, description, category, tags, its version count, the active one and a preview of it |
| GET | /api/prompts/{id} | - | one prompt with every revision it ever had, 404 when unknown |
| POST | /api/prompts | name (or id), content, optional description, category, tags, note | the stored prompt with its first version; 409 when the id already exists |
| PUT | /api/prompts/{id} | any of name, description, category, tags | the updated prompt, its versions untouched |
| DELETE | /api/prompts/{id} | - | the id that was removed, every revision with it |
| GET | /api/prompts/{id}/versions | - | every revision, newest first, each with its text, its note and the second it was added |
| POST | /api/prompts/{id}/versions | content, optional note and activate | the new version number, the active one and how many there are now |
| GET | /api/prompts/{id}/versions/{version} | - | one revision by its number, 404 when the prompt has no such version |
| GET | /api/prompts/{id}/active | - | the revision a caller uses when it names none: the active one, its text included |
| POST | /api/prompts/{id}/activate | version | the prompt pointed back at that revision, without writing to the history |
| POST | /api/ingest | queries, coreName, expandQueries, embed, resultLimit, skipSingleTag, relevanceCheck, relevanceThreshold | log lines, indexed, failed, vectors, filtered; with embed on, collection stops at 500 hits |
| POST | /api/ingest/file | multipart file, optional index, mode, array, include, exclude, flatten, idField, idMode, mapping, recreate, append, dryRun | importId, index, documents, indexed, failed, mapping, settings, samples, warnings, failures, provenance, log |
| POST | /api/ingest/http | url, plus every file ingest option; stream=true for SSE frames | the result with source, url, filename, contentType and bytes, or the frames (fetch, download, read, done with the import result) |
| GET | /api/ingest/imports | optional limit | imports, count |
| GET | /api/ingest/log | optional limit | index, count, log: every successful ingest with its request and its summary |
| POST | /api/ingest/s3 | profile, prefix, keys, limit, plus every file ingest option; stream=true for SSE frames | the totals: profile, tenant, objects, documents, indexed, failed, indices, results, errors, log, or the frames (profile, fetch, indexed, done) |
| GET | /api/ingest/s3/profiles | - | default and every configured profile: id, tenant, endpoint, region, bucket, prefix, pathStyle |
| POST | /api/ingest/s3/profiles | id, tenant, endpoint, region, accessKey, secretKey, bucket, prefix, pathStyle | the stored profile, credentials left out |
| DELETE | /api/ingest/s3/profiles/{id} | - | the id that was removed; the last profile cannot go |
| POST | /api/rag/synthesize | query, hits, optional limit | answer, sources, note |
| POST | /api/rag/chat | query, mode, k, cores, persona, model, limit | answer, sources, hits, persona, model, note, tookMs |
| POST | /api/ingest/jobs | queries, coreName, embed, expandQueries | 202 with the job: id, status, counts, log |
| GET | /api/ingest/jobs | - | every job, newest first |
| GET | /api/ingest/jobs/{id} | - | one job, 404 when the id is unknown |
| DELETE | /api/ingest/jobs/{id} | - | cancels the job and reports the state it ended in |
| GET | /api/export/cores/{name} | query: format (ndjson or csv), limit | the core as a downloadable file |
| GET | /api/reports/overview | - | cores, documents, vectors, personas and ingest totals |
| POST | /api/samples/import | optional index | index, total, indexed, failed, log |
| POST | /api/samples/import-quotes | optional index | the same shape, for sample-data/quotes.csv |
| GET | /api/pipeline | - | index, count and every stored pipeline, newest change first |
| GET | /api/pipeline/components | - | step types, placeholders and every component, each with the endpoint it mirrors |
| POST | /api/pipeline/seed | optional replace | created, updated, skipped and the ids of the samples |
| GET | /api/pipeline/{id} | - | one pipeline, the whole JSON definition, 404 when unknown |
| POST | /api/pipeline | name (or id), description, tags, steps | the stored pipeline |
| PUT | /api/pipeline/{id} | any of name, description, tags, steps, persona, model | the updated pipeline |
| DELETE | /api/pipeline/{id} | - | the id that was removed |
| POST | /api/pipeline/{id}/steps | component (a key from the component list) or endpoint, params, optional id | the pipeline and the step ids that were added |
| DELETE | /api/pipeline/{id}/steps/{stepId} | - | the pipeline without that step |
| POST | /api/pipeline/{id}/run | query, optional model and persona | ok, every step with its output and ms, the result of the last step, tookMs |
| POST | /api/pipeline/{id}/schedule | enabled, everyMs, query, optional model and persona | the schedule as it is stored on the pipeline document, with its next slot |
| DELETE | /api/pipeline/{id}/schedule | - | the pipeline id with enabled false; the runs it made stay |
| GET | /api/pipeline/{id}/runs | query: limit | that pipeline's runs, newest first, each with the diff against the run before it |
| GET | /api/pipeline/runs | query: limit | the newest runs of every pipeline, newest first |

### Switch the model host

The model host is an entry in an index rather than a fixed property. /api/llm/endpoints lists every
OpenAI-compatible host the service can talk to, which one is active, and whether a token is set. The
index is seeded from tactical.llm.endpoints, always carries a local ollama entry, and is edited
while the service runs, so a provider is switched with one call and no restart. Every model call -
chat, embeddings, query expansion and synthesis - goes to the active entry, with that entry own base
URL, token and model names.

    curl -s http://localhost:8080/api/llm/endpoints

    # define a host: id (or label), baseUrl, both model names and the token
    curl -s -X POST http://localhost:8080/api/llm/endpoints \
      -H "Content-Type: application/json" \
      -d '{"id":"openai","label":"OpenAI","baseUrl":"https://api.openai.com/v1","apiKey":"...","chatModel":"gpt-4o-mini","embeddingModel":"text-embedding-3-small"}'

    # switch to it, then back to the local host
    curl -s -X POST http://localhost:8080/api/llm/endpoints/openai/activate
    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama/activate

    # remove one; the last entry stays, because a model call needs a host
    curl -s -X DELETE http://localhost:8080/api/llm/endpoints/openai

An id comes from the body or from the label, slugged, so posting the same label twice replaces that
entry instead of adding a second one. A base URL must start with http:// or https://, and a missing
one is refused with 400; activating an id the index does not hold is 404, and removing the last
entry is 409. Six endpoints are seeded, and the first is the one every model call starts on:

| Id | Base URL | What it is |
| --- | --- | --- |
| ollama | OLLAMA_BASE_URL, http://localhost:11434/v1 | the local host, always in the index |
| openai | OPENAI_BASE_URL, https://api.openai.com/v1 | a hosted provider; its token is read from OPENAI_PROJECT_API_KEY - kept in Dashboard > Secrets and exported, never written into the project - so with the token unset it cannot answer |
| ollama-https | OLLAMA_PROXY_URL, https://localhost:443/v1 | the same Ollama behind the nginx proxy of the compose stack, over TLS |
| ollama-docker | OLLAMA_DOCKER_URL, http://ollama:11434/v1 | Ollama by its compose service name, reachable from inside the stack where localhost is the app container itself |
| ollama-host | OLLAMA_HOST_URL, http://host.docker.internal:11434/v1 | the Ollama installed on this machine, seen from inside a container - the fast path where the container has no card of its own |
| ollama-ngrok | OLLAMA_NGROK_URL, https://christy-ramentaceous-verbatim.ngrok-free.dev/v1 | the same Ollama behind an ngrok tunnel, so a run on another machine can reach it; ngrok's certificate is trusted like any public host, so no insecure flag |

The proxy entry carries insecure: true, because the stack's certificate is self-signed: that one
endpoint is reached with a client that accepts the local certificate, while every other host keeps
the default client and its certificate is still verified. The flag is read from the configuration
and can be sent to POST /api/llm/endpoints as insecure, so a host defined at runtime gets it too:

    # the same host four ways: direct, through the proxy, by its compose name, and through ngrok
    curl -s http://localhost:8080/api/llm/endpoints
    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama-https/activate
    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama-docker/activate
    curl -s -X POST http://localhost:8080/api/llm/endpoints/ollama-ngrok/activate

    # a self-signed proxy defined at runtime, then made the active host
    curl -s -X POST http://localhost:8080/api/llm/endpoints \
      -H "Content-Type: application/json" \
      -d '{"id":"ollama-proxy","label":"Ollama proxy","baseUrl":"https://localhost:443/v1","insecure":true,"chatModel":"llama3:latest","embeddingModel":"nomic-embed-text"}'

### Which embedding model is fastest

Every endpoint names an embedding model, and POST /api/llm/embeddings/benchmark times them on one
probe. A body that names no models times every model the host serves whose id carries "embed",
plus the endpoint's configured embedding model, so a host with several embedding models is
compared across all of them and a host that cannot list its models still contributes the one it
names; models names the models to time instead. Each model is embedded runs times (two by
default, five at most) and its best time is kept, so a cold first call does not decide the
ranking. The answer lists every model with its endpoint, its milliseconds, the width in
dimensions and its own run times, fastest first, then the winner as fastest, and repeats the same
rows as one plain-text table in table, so a report or a prompt can quote the run as it is.
activate=true makes the endpoint of the fastest model the active one, which is
how a benchmark turns into a choice, and a model that cannot answer is reported with the host's own
reason at the end of the list instead of failing the whole run. activate=true makes the endpoint of the fastest model the active one, which is
how a benchmark turns into a choice, and a model that cannot answer is reported with the host's own
reason at the end of the list instead of failing the whole run.

    # every embedding model of the index timed, two runs each
    curl -s -X POST http://localhost:8080/api/llm/embeddings/benchmark

    # one probe, three runs each, then switch to the fastest host
    curl -s -X POST http://localhost:8080/api/llm/embeddings/benchmark \
      -H "Content-Type: application/json" \
      -d '{"text":"microplastics in marine food webs","runs":3,"activate":true}'

    # the same model names on every host, so two providers are compared on equal terms
    curl -s -X POST http://localhost:8080/api/llm/embeddings/benchmark \
      -H "Content-Type: application/json" \
      -d '{"models":["nomic-embed-text","text-embedding-3-small"]}'

    # the same comparison as a pipeline run: one step, no completion
    curl -s -X POST http://localhost:8080/api/pipeline/embedding-benchmark/run \
      -H "Content-Type: application/json" -d '{"query":"microplastics in marine food webs"}'

### What the model calls cost

Every model call the API makes - a chat turn, a streamed answer, a query expansion, a synthesis,
an embedding - goes through one client, and that client writes one record per call to
knowledge_llm_usage: the operation, the endpoint, the model, the user prompt the call was made
with, the input tokens, the output tokens and how long it took. The prompt is the user's own words
- the last user turn of a chat call, the text an embedding was built from - kept as the first 500
characters so the log stays a log. Nothing has to be enabled, and a write that fails never fails
the call it describes. GET /api/llm/usage reads the log back: the number of calls, the input and
output tokens summed over all of them, the same totals per model, and the newest calls with their
prompts, newest first.
The totals are an aggregation over the whole index, not over the page of recent calls, so they
stay right however much the service has been used.

    # the whole API's usage: totals, per-model breakdown, newest calls
    curl -s http://localhost:8080/api/llm/usage
    curl -s "http://localhost:8080/api/llm/usage?limit=50"

A host that reports no usage leaves the two counts at zero rather than failing the call, so a
provider that omits them shows its calls but not its tokens. The index is refreshed before it is
read, so a call made a second ago is already counted; the log is a plain index, so it can be
deleted like any other when its history is no longer wanted.

### Global telemetry feed

That same usage write is the global telemetry of the whole service. Once a record is stored it is
broadcast to every subscriber of the WebSocket at /ws/telemetry, and GET /api/telemetry reads the
same records back in the OpenAI list envelope: object, data, totals, models, has_more. Nothing has
to be enabled, and a write that fails is never broadcast, so the feed never reports a call the log
lost. Each record carries the id, the operation (chat, chat.stream, embed), the LLM connection it
went to, the model, the user prompt, the OpenAI usage object (prompt_tokens, completion_tokens,
total_tokens), the milliseconds it took and created as epoch seconds.

    # the newest records of every connection, with the totals of the whole log
    curl -s "http://localhost:8080/api/telemetry"
    curl -s "http://localhost:8080/api/telemetry?limit=100"

    # subscribe: one greeting frame, then one telemetry.event per completed model call
    websocat ws://localhost:8080/ws/telemetry
    wscat -c ws://localhost:8080/ws/telemetry

    # a call made in another shell arrives on the subscription as it completes
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"One word: ocean."}'

The first frame a subscriber receives is a greeting naming the socket and how many subscribers are
listening; every frame after it is one telemetry.event:

    {"object":"telemetry.subscribed","subscribers":1,"message":"every completed model call arrives as a telemetry.event frame","history":"/api/telemetry"}
    {"object":"telemetry.event","created":1795968000,"data":{"id":"use_4f2a9c1b","object":"llm.usage","operation":"chat","connection":"ollama","model":"llama3:latest","prompt":"One word: ocean.","usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15},"ms":840}}

The socket is read-only: a message sent to it is ignored, and closing it unsubscribes. Several
subscribers listen at once and each one receives every event, so a dashboard, a terminal and a
test can all watch the same feed while the API is used.

The root page is one of those subscribers. Its Live telemetry panel reads the newest records from
/api/telemetry and then connects to the socket itself, so opening http://localhost:8080 in a
browser is enough to watch the feed: each completed call is put on top of the list with its
connection, model, prompt and tokens, the totals beside the list move as they are spent, and the
CONNECT / DISCONNECT button opens or closes the subscription.

### Keys, rate limits and budgets

The API is open by default, so a local run is unchanged. Before the port is reachable by anyone
else, switch tactical.security.enabled on and give every client a key:

    # the first key, made from the machine the service runs on
    curl -s -X POST http://localhost:8080/api/keys -H "Content-Type: application/json" \
      -d '{"name":"laptop","perMinute":120}'

    # every call then carries it, in the configured header or as a bearer token
    curl -s -H "X-API-Key: tac_..." http://localhost:8080/api/cores
    curl -s -H "Authorization: Bearer tac_..." http://localhost:8080/api/cores

    # the keys, their rates and what each one has spent
    curl -s -H "X-API-Key: tac_..." http://localhost:8080/api/keys

The secret is returned once, when the key is created, and only its first characters are listed
afterwards. While the key index is empty a request from the same machine is let through, so the
first key can always be made; from then on every /api call needs one. The documentation page, the
chat page, /api/health, /api/help and the read-only telemetry socket stay open. A key over its
rate limit answers 429 and an unknown or missing one 401, both in the API's error envelope. The
key's id is written on every usage record, so /api/llm/usage breaks the calls down per key as well
as per model.

A daily token cap per endpoint is the other half of the same question - what a client may spend.
tactical.budget.daily-tokens caps the active endpoint, and one endpoint can carry its own cap over
POST /api/llm/endpoints with dailyTokenBudget. The spend is one aggregation over today's usage
records, cached for half a minute, so a burst of calls does not count the log once per call:

    # what the active endpoint has spent today, and what the cap does when it is reached
    curl -s http://localhost:8080/api/llm/usage
    curl -s http://localhost:8080/api/telemetry     # the same budget beside the totals

mode warn writes a line to the log and lets the call through; mode block answers 429 before the
host is reached. Both the budget and the per-key totals are shown in the Live telemetry panel on
the root page.

### Scheduled pipeline runs

Any stored pipeline can run on a timer. The schedule is a field of the pipeline document itself,
so it is read, edited and removed with the definition it belongs to:

    # every fifteen minutes, on this query
    curl -s -X POST http://localhost:8080/api/pipeline/hybrid-cited-answer/schedule \
      -H "Content-Type: application/json" \
      -d '{"everyMs":900000,"query":"microplastics in marine food webs and marine conservation"}'

    # switch it off again; the runs it already made stay
    curl -s -X DELETE http://localhost:8080/api/pipeline/hybrid-cited-answer/schedule

    # what it found, newest first, each run diffed against the run before it
    curl -s http://localhost:8080/api/pipeline/hybrid-cited-answer/runs?limit=20
    curl -s http://localhost:8080/api/pipeline/runs?limit=20

Every run is one document in knowledge_pipeline_runs: ok, hits, tookMs, the failing step's reason
when there is one, and a diff against the previous run - ok flipped, the hit count moved, the time
changed by a quarter or more, or the answer changed. The timer looks for due schedules every
tactical.pipeline.schedule.tick-ms and runs them one after another, so a run that fails never
stops the ones after it. The first run is due one interval from the moment the schedule is stored,
and a schedule never repeats faster than a minute.

### Conversations

A conversation is a stored list of turns in the OpenAI shape: the id starts conv_, created_at
is epoch seconds, metadata is the caller own map, and the list answer is the usual envelope
(object list, data, first_id, last_id, has_more). POST creates, POST with an id updates, DELETE
removes, and a GET reads one back or lists them newest first. Messages are kept exactly as sent,
each stamped with the second it was added, and the store is the cluster
(knowledge_conversations), so a conversation outlives a restart. items is accepted in place of
messages, so a body written for the OpenAI conversations API posts unchanged.

    # create one and keep the id it prints, so every call below addresses the real conversation
    CONV=$(curl -s -X POST http://localhost:8080/api/chat/conversation \
      -H "Content-Type: application/json" \
      -d '{"metadata":{"topic":"microplastics"},"messages":[{"role":"user","content":"which species take up microplastics fastest?"}]}' \
      | grep -o '"id":"conv_[^"]*"' | head -1 | cut -d'"' -f4)
    echo "$CONV"

    # update replaces the metadata and appends the messages the body carries
    curl -s -X POST http://localhost:8080/api/chat/conversation/$CONV \
      -H "Content-Type: application/json" \
      -d '{"metadata":{"topic":"microplastics","owner":"ops"},"messages":[{"role":"assistant","content":"Filter feeders such as mussels and lugworms carry the highest body burdens."}]}'

    curl -s http://localhost:8080/api/chat/conversation/$CONV
    curl -s "http://localhost:8080/api/chat/conversation?limit=20"
    curl -s -X DELETE http://localhost:8080/api/chat/conversation/$CONV

Every conversation also has a voice. A body that ends on a user message is answered, and the
answer is appended as the last turn: name the persona with persona, or leave it out and the last
message is routed to one - the same persona index /api/personas/route reads first, so the choice
costs one embedding rather than a completion, and the configured default persona answers when the
index matches nothing. The document reports which voice decided it - persona, persona_name,
persona_reason and model - on create and on update, and a GET returns them with the turns. A
persona that was never imported is refused with 404 instead of quietly answered in another voice,
and reply=false stores the turns and answers nothing, which is what a client that only wants
OpenAI-style storage sends. A conversation grows by appending: the turns an update carries are
added after the ones already stored, so a follow-up sends the new turn alone and it is answered in
the voice the conversation already has, with every stored turn in front of the model.

    # routed: the last message picks the voice, and the answer comes back as the last turn
    curl -s -X POST http://localhost:8080/api/chat/conversation \
      -H "Content-Type: application/json" \
      -d '{"messages":[{"role":"user","content":"which marine species take up microplastics fastest?"}]}'

    # explicit: this persona answers, whatever the message is about; the id it prints is kept
    CONV=$(curl -s -X POST http://localhost:8080/api/chat/conversation \
      -H "Content-Type: application/json" \
      -d '{"persona":"marine-biologist","messages":[{"role":"user","content":"which microplastic size class should a beach survey target first?"}]}' \
      | grep -o '"id":"conv_[^"]*"' | head -1 | cut -d'"' -f4)

    # a follow-up: the new turn alone, appended to the stored thread and answered in the same voice
    curl -s -X POST http://localhost:8080/api/chat/conversation/$CONV \
      -H "Content-Type: application/json" \
      -d '{"messages":[{"role":"user","content":"how deep does that exposure reach?"}]}'

    # several turns in one body, in the voice of a persona defined inline: every turn is stored in
    # the order it was sent, and only the last user turn is answered
    curl -s -X POST http://localhost:8080/api/personas \
      -H "Content-Type: application/json" \
      -d '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'

    CONV=$(curl -s -X POST http://localhost:8080/api/chat/conversation \
      -H "Content-Type: application/json" \
      -d '{"persona":"marine-biologist","metadata":{"topic":"microplastics"},"messages":[{"role":"user","content":"Which species are most exposed to microplastics in the North Sea?"},{"role":"assistant","content":"Filter feeders take particles up directly: mussels, lugworms and copepods carry the highest body burdens."},{"role":"user","content":"How deep does that exposure reach?"},{"role":"user","content":"And what would you measure first on a survey?"}]}' \
      | grep -o '"id":"conv_[^"]*"' | head -1 | cut -d'"' -f4)

    # one more turn, then the whole conversation back in the order it was added
    curl -s -X POST http://localhost:8080/api/chat/conversation/$CONV \
      -H "Content-Type: application/json" \
      -d '{"messages":[{"role":"user","content":"Which of those measurements is the cheapest?"}]}'
    curl -s http://localhost:8080/api/chat/conversation/$CONV

    # storage only: the turns are kept and no model is called
    curl -s -X POST http://localhost:8080/api/chat/conversation \
      -H "Content-Type: application/json" \
      -d '{"reply":false,"messages":[{"role":"user","content":"noted"}]}'

A missing id answers 404 in OpenAI error envelope - error with message, type, param and the code
conversation_not_found - rather than the flat error the rest of the API returns.

### Text passes

One endpoint does the four edits a writing tool needs, and each mode carries named passes, so one
call can be as narrow as a bias check or as broad as a rewrite. GET /api/text/modes prints the four
with their passes, the default of each and the field a pass needs, so a client builds its menu from
the service.

| Mode | Default pass | The passes it carries |
| --- | --- | --- |
| correct | grammar | grammar (Spelling & Grammar Fix), consistency (Fact-Checking & Consistency), format (Formatting & Capitalization), clarity (Clarity & Ambiguity Removal), bias (Bias & Inclusivity Check) |
| translate | direct | direct (Direct / Literal Translation), transcreation (Transcreation) - both need target |
| improve | concise | concise (Conciseness & Summarization), expand (Expansion & Elaboration), flow (Flow & Readability Optimization), vocabulary (Vocabulary & Impact Enhancement), seo (SEO & Keyword Integration, needs keywords) |
| variation | tone | tone (Tone & Voice Shifting), audience (Audience Adaptation, needs audience), format (Format Conversion, needs format), hooks (Paraphrasing & A/B Hook Generation) |

    # a named pass inside a mode: the bias check, then the SEO pass
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"The survey relies on manpower to cover the reef.","mode":"correct","focus":"bias"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Our survey covers twelve beaches.","mode":"improve","focus":"seo","keywords":"microplastics, marine conservation"}'

    # transcreation, an audience rewrite, and four hooks to A/B test
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Every beach tells the same story.","mode":"translate","focus":"transcreation","target":"German"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Microplastics are in every sample we took.","mode":"variation","focus":"audience","audience":"a 12 year old"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"Microplastics are in every sample we took.","mode":"variation","focus":"hooks","count":4}'

Without a focus the mode's first pass runs, so every body written before the passes existed keeps
its behaviour. The answer names the pass it ran in focus, and a pass that needs a field is refused
with 400 when it is missing rather than quietly falling back to the default.

### Enhance a prompt

One endpoint sharpens a prompt: it keeps the intent, adds the role to take, the context, the
constraints that matter and the format of the answer, and reports what it added, so a rewrite
can be judged instead of trusted. It never answers the prompt it was given, so the same call
works for a one-line idea and for a half-written brief. style sets how far the rewrite goes,
audience says who the answer is for, and GET /api/prompt/styles prints the five so a client
builds its menu from the service:

    curl -s http://localhost:8080/api/prompt/styles

    curl -s -X POST http://localhost:8080/api/prompt/enhance \
      -H "Content-Type: application/json" \
      -d '{"prompt":"write about our microplastic monitoring programme","style":"detailed","audience":"the marine conservation board"}'

    curl -s -X POST http://localhost:8080/api/prompt/enhance \
      -H "Content-Type: application/json" \
      -d '{"prompt":"summarise the microplastic survey report","style":"concise"}'

    # the same rewrite under its own name: a fragment in, a complete brief out
    curl -s -X POST http://localhost:8080/api/prompt/expand \
      -H "Content-Type: application/json" \
      -d '{"prompt":"microplastics in the North Sea","audience":"the marine conservation board"}'

POST /api/prompt/expand is that rewrite fixed to the full brief, for a client that only wants a
fragment turned into a task: prompt is required, audience and model are optional, and the answer
carries the expanded prompt, what was added and style "expanded". A blank prompt is refused with
400 there too, so a client never receives a silent no-op.

The styles are balanced (the default), concise, detailed, technical and creative. A blank
prompt, or a style that does not exist, is refused with 400 and the list of the five, so a
client never receives a silent no-op; a local model that answers in prose instead of JSON still
produces a result, because the answer itself is the rewrite then.

### Prompt versions

A prompt is a stored template with a history. Every revision is kept in the order it was written,
one of them is marked active, and the active one is what a caller gets when it names no version.
Editing a prompt is a new revision rather than an overwrite, so the text that read better last
week is one call away and a run can always say which version of a prompt it used.

    # define a prompt: the first revision is its content
    curl -s -X POST http://localhost:8080/api/prompts -H "Content-Type: application/json" \
      -d '{"name":"Survey brief","category":"science","tags":["marine","brief"],"content":"Write three sentences on the topic for the conservation board.","note":"first draft"}'

    # a second revision, made active; then a third that is stored without switching the prompt to it
    curl -s -X POST http://localhost:8080/api/prompts/survey-brief/versions -H "Content-Type: application/json" \
      -d '{"content":"Write four sentences on the topic for the conservation board, naming the species.","note":"name the species"}'
    curl -s -X POST http://localhost:8080/api/prompts/survey-brief/versions -H "Content-Type: application/json" \
      -d '{"content":"Write two sentences on the topic for a beach clean-up crew.","note":"crew version","activate":false}'

    # the whole history, newest first, then the one a caller should use
    curl -s http://localhost:8080/api/prompts/survey-brief/versions
    curl -s http://localhost:8080/api/prompts/survey-brief/active

    # back to the first revision: the rollback writes nothing, so the version it left is still there
    curl -s -X POST http://localhost:8080/api/prompts/survey-brief/activate \
      -H "Content-Type: application/json" -d '{"version":1}'
    curl -s http://localhost:8080/api/prompts/survey-brief/versions/1

The id comes from the body when it has one and from the name otherwise, slugged either way, and a
prompt that already exists is refused with 409 - adding text to it is a version, not a second
prompt. A revision carries its own text, its note, its length and the second it was added, so the
history is readable on its own. The active number is the only thing an edit ever moves: activating
an older revision leaves the newer ones where they are, which is what makes a rollback undoable.
Deleting a prompt deletes its history with it; there is no archive.

### Queues

A queue is a prompt plus a list of strings, and running it is one model call per string. It is the
shortest way to apply the same instruction to a batch: define it once, then activate it by name.

    curl -s -X POST http://localhost:8080/api/queue -H "Content-Type: application/json"       -d '{"name":"summary-creation","prompt":"create a summary about the provided information","model":"llama3:latest","items":["Satellite construction with Raspberry Pi -> Hardware requirements","Satellite construction with Raspberry Pi -> Power management in space"]}'

    curl -s -X POST http://localhost:8080/api/queue/summary-creation/run

    curl -s "http://localhost:8080/api/queue/summary-creation/runs?limit=10"
    curl -s "http://localhost:8080/api/queue?limit=20"
    curl -s -X DELETE http://localhost:8080/api/queue/summary-creation

The id is the slug of the name, so the queue above answers at /api/queue/summary-creation/run and
posting the same name again updates it instead of adding a second one. A run answers with one row
per string - the string, its answer and whether that call worked - and the same run is written to
knowledge_queue_runs, so it can be read back later instead of existing only in the response. A
string whose call fails is recorded with the reason and the run carries on, because one bad call
should not cost the rest of the batch. Queues are stored in knowledge_queues, so they outlive a
restart.

### Route a prompt to a persona

When the app should decide who answers, one call does it, and vectors decide first: the prompt is
embedded with the same model the persona index was built with, and knowledge_personas is asked
for its three nearest voices. The nearest one is the persona, the two after it are the runners-up,
and reason reports the similarity the cluster scored, so a route costs one embedding instead of a
completion. That same call then runs the prompt in the chosen persona's voice - its instructions
element is the system message - so the response carries the answer as well and a client needs no
second request.

When the index holds no vector (a fresh cluster, or a model that cannot embed), the model decides
instead: the prompt and the thirty best matching personas of the registry go to it as a compact
catalogue (id, name, category, tone, description and the expertise areas each one covers), and its
answer names the persona id and why. If it names an id that does not exist or answers in prose,
the words of the prompt decide against the same field: an expertise-area word counts three, the
name and the category two, the description one, and persona is null only when nothing shares a
single word. Only imported personas are candidates in either path, so a route never invents a
voice that is not in the registry. The id it returns is also what a chat or RAG body takes as
"persona":

    curl -s -X POST http://localhost:8080/api/personas/route \
      -H "Content-Type: application/json" \
      -d '{"prompt":"which marine species take up microplastics fastest?"}'

    # the same prompt again, in the voice the id names
    curl -s -X POST http://localhost:8080/api/chat \
      -H "Content-Type: application/json" \
      -d '{"prompt":"which marine species take up microplastics fastest?","persona":"marine-biologist"}'

The response holds persona (the id), name, reason, alternatives, answer, model and timeMs.
answer is the prompt run as that persona, so one call routes and answers; it is null only when
nothing in the registry can be matched at all. A blank prompt is refused with 400, and an empty registry with
409 naming the import endpoint: both are better than a route that quietly answers in a default
voice.

### Solve a task

One call takes a task all the way to a solution, as a pipeline of three steps: the task is
sharpened by the same enhancement /api/prompt/enhance runs, the sharpened task is matched against
every expertise area the persona registry carries, and the solution is written in the voice of
the persona whose expertise decided it. The answer carries both forms: the structured fields (the
task, its enhancement, expertise_areas, the personas behind them, the solution and its ten point
agenda) and how long the run took. The run's own steps are read to fill those fields and are not
returned, so the answer is the solution and nothing else.

    curl -s -X POST http://localhost:8080/api/solution \
      -H "Content-Type: application/json" \
      -d '{"task":"design a monitoring plan for microplastic concentrations inside a marine protected area","style":"detailed","top":5}'

| Body field | Default | What it does |
| --- | --- | --- |
| task | required | the task to solve; a blank one is refused with 400 |
| style | balanced | how the task is sharpened before it is solved: balanced, concise, detailed, technical or creative. It changes the enhancement, never the language of the answer |
| top | 5 | how many expertise areas to rank, capped at 20 |
| model | the configured chat model | the model every step of the run uses |

style is the same five the prompt endpoint publishes, and it is passed straight to the enhance
step, so it decides how far the task is expanded: balanced keeps it about the length it came in,
concise trims it to the goal and the format, detailed adds context and constraints, technical
asks for precise terms and numbers, creative loosens the framing. It is not a language switch,
and an unknown style is refused with 400 and the list of the five.

Translation is a different call. POST /api/text/transform with mode translate and a target
language translates a finished text and keeps its names and numbers; a solution is written in the
language of the task, so a task asked for in German is solved in German with style left alone:

    # sharpen hard, then solve: style decides the enhancement only
    curl -s -X POST http://localhost:8080/api/solution \
      -H "Content-Type: application/json" \
      -d '{"task":"our checkout conversion dropped 12% after the redesign","style":"detailed","top":5}'

    # translate a finished text instead: mode translate, and the language it goes into
    curl -s -X POST http://localhost:8080/api/text/transform \
      -H "Content-Type: application/json" \
      -d '{"text":"Our checkout conversion dropped 12% after the redesign.","mode":"translate","target":"German"}'

expertise_areas come back best first, each with the score the model gave it, the personas that
cover it and a one-line why. When the model answers in prose instead of JSON, the words the task
shares with each area decide the order, so a local model still returns a usable ranking. The
personas behind the areas are scored by the areas they cover and the three best are returned;
the solution step carries persona "auto", which the runner resolves to the top-ranked persona of
the expertise step, so the answer is written in the voice that fits the task.

The solution closes with an agenda, and the response repeats it as agenda: the answer is asked to
end with a line reading AGENDA followed by exactly ten numbered points, and those points come back
as one string each, in order, capped at ten, so a client renders the plan as a checklist instead
of parsing prose. A model that leaves the heading out still fills the field: its numbered lines
are read as the agenda then.

The route is the same document shape a stored pipeline has, and its three steps are published by
/api/pipeline/components as solution.enhance, solution.expertise and solution.answer, so the same
route can be rebuilt and run through /api/pipeline step for step.

## Sample data

The project ships three files in sample-data, and scripts/import-samples.sh loads all of them:

| File | Loaded by | Becomes |
| --- | --- | --- |
| sample-data/documents.ndjson | POST /api/samples/import | 27 source documents, one per line: oceanography, microplastics and marine conservation, then malware, strategy and risk |
| sample-data/quotes.csv | POST /api/samples/import-quotes | 36,937 quotes as source documents: the quote as snippet and content, the author as title, the row tags as tags |
| sample-data/personas-export.json | PERSONA_SAMPLE_FILE at startup | 415 personas, so a route or a chat turn can name any of them |

    scripts/import-samples.sh                              # http://localhost:8080, default indexes
    scripts/import-samples.sh http://host:8080 my_source   # a named source index for the documents

Each file has its own call if you only want one of them. Both source imports create their index
when it is missing and bulk index every document under a stable id (sample-1 to sample-n,
quote-1 to quote-n), so a second run updates in place instead of duplicating:

    curl -s -X POST http://localhost:8080/api/samples/import \
      -H "Content-Type: application/json" -d '{}'

    # a source index of your own naming
    curl -s -X POST http://localhost:8080/api/samples/import \
      -H "Content-Type: application/json" -d '{"index":"knowledge_source_mine"}'

    # the quote corpus on its own
    curl -s -X POST http://localhost:8080/api/samples/import-quotes \
      -H "Content-Type: application/json" -d '{}'

    # the persona export
    curl -s -X POST http://localhost:8080/api/personas/import \
      -H "Content-Type: application/json" \
      -d '{"path":"classpath:sample-data/personas-export.json"}'

The default QUERY in scripts/verify.sh is "microplastics in marine food webs and marine
conservation", which the sample set covers, so the pipelines after the import have documents to
find. Ingestion reads every index except the app's own, so a
sample index left in place keeps feeding the cores; point your own indices at real content and
leave these out when you move past the samples.

## Personas

A persona is a named directive that leads the message list of a chat turn. Its instructions
element is sent as the system message, exactly as it was imported; a persona that carries no
instructions is described from its name, description, tone and expertise instead. The pom
declares sample-data as a resource, so every file in it lands inside the jar.

The registry can start from sample-data/personas-export.json: 415 personas, imported at startup
when PERSONA_AUTO_IMPORT is on. It is off by default, because that import embeds every persona and
would spend a container start on embeddings; load it once with scripts/import-personas.sh, or set
auto-import to true. Point PERSONA_SAMPLE_FILE at your own export to load that instead, or drive
the registry through the endpoints. verify.sh imports that same export and then defines
the Marine Biologist inline, so marine-biologist answers in every persona call of this README: it
is the voice the chat, routing, conversation and RAG examples all name. The registry is in
memory, so it is empty after a restart: run the import again, or leave auto-import on to fill it
on every boot. The startup load asks knowledge_personas first: once that index holds personas it
fills the registry from the file and skips the index write, so a restart embeds nothing.

The import also mirrors the personas into Elasticsearch, in the persona index knowledge_personas:
each entry carries its expertise areas and tags plus one dense_vector built from exactly those
two fields at the embedding model's own width, so a kNN query over that index answers with the
voices that cover a topic. The index is created on the first import, an index that predates the
field gets it added, a persona defined inline is written to it, and a deleted one is removed
from it. None of that can fail the import - the registry is what chat needs - so the last log
line reports the index as skipped when the cluster or the model is unavailable.

    # create personas from the shipped export
    curl -s -X POST http://localhost:8080/api/personas/import -H "Content-Type: application/json" \
      -d '{"path":"classpath:sample-data/personas-export.json"}'

    # any path works the same way, and a prompt-hub export (Elasticsearch hits, each persona
    # under _source) imports unchanged:  -d '{"path":"/home/me/personas.json"}'
    curl -s http://localhost:8080/api/personas

    # define the Marine Biologist inline, without a file: the name becomes the id, slugged
    curl -s -X POST http://localhost:8080/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'
    curl -s http://localhost:8080/api/personas/marine-biologist

    # chat as that voice: the id, or the display name, goes in the body
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Which microplastic size class should a beach survey target first?","persona":"marine-biologist"}'

    curl -sN -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Which microplastic size class should a beach survey target first?","persona":"marine-biologist"}'

    # a second one, defined and removed again: the whole lifecycle in two calls
    curl -s -X POST http://localhost:8080/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Reviewer","instructions":"List the three weakest points of the microplastic monitoring plan.","tone":"Blunt"}'

    # a body that names no persona falls back to PERSONA_DEFAULT, so the whole service can run
    # in one voice; name the id of a persona your own export carries:
    #   PERSONA_DEFAULT=<persona-id> java -jar target/tactical-core-0.1.0.jar

The same import is one command, and it prints the registry so the ids are visible:

    scripts/import-personas.sh                                 # the shipped sample
    scripts/import-personas.sh ~/personas.json                 # your own export
    scripts/import-personas.sh ~/personas.json http://host:8080

Importing the same file twice updates the entries in place, so re-running the import is safe.
The chat response names the persona it used, and the done frame of a stream carries it too.
GET /api/health reports how many personas are loaded, so a caller can tell an empty registry
from an unknown id before sending a chat.

## Posting a file

A text file can be posted straight in. Its records are read from the file itself, a mapping is
generated from their fields, an index named knowledge_file_<stem>_<stamp> is created and every
record is bulk imported. The index and its mapping exist before the first record is written, and
the records go in batches of tactical.ingest.batch-size (10,000 by default, INGEST_BATCH_SIZE to
change it): each batch is embedded, sent as one bulk request and then released, so a large file
keeps a flat memory profile instead of building the whole payload up
front. No model is called unless embedding is asked for, and nothing is
confirmed, so one request is the whole job. The stamp is the second the import started plus its own import id, so the name is
unique per upload and the same file posted twice never overwrites the first import; an explicit
?index= is honoured as given, which is how a caller keeps writing to one index:

    curl -s -X POST http://localhost:8080/api/ingest/file -F "file=@notes.txt"

| Parameter | Default | What it does |
| --- | --- | --- |
| index | file stem + stamp | index name, prefixed with knowledge_file_ |
| mode | auto | auto, blocks, lines, file |
| array | the best array | dotted path of the array to index |
| include | every field | comma-separated fields to keep, a trailing * matches a prefix |
| exclude | none | comma-separated fields to drop |
| flatten | false | nested objects become dotted field names |
| idField | none | field whose value becomes the document id |
| idMode | replace | replace, or create to reject an id that already exists |
| mapping | inferred | JSON field definitions and/or index settings |
| recreate | true | delete an existing index of the same name first |
| append | false | add to an index that already exists: its documents are kept and its mapping is extended with any new field; recreate is ignored |
| dryRun | false | stop after the mapping and report what would happen |
| embed | none | comma-separated fields the vector is built from; naming them turns embedding on, and an empty list means the whole record |
| densevector | embedding | the field the vector is stored in, added to every document before it is stored |
| vector | none | the older switch: embed stores a dense vector per record |
| source | whole record | the older name for the fields the embedded text is read from |

    # only the records array of an export, without the wrapper's own fields
    curl -s -X POST "http://localhost:8080/api/ingest/file?array=payload.items&index=orders" \
      -F "file=@export.json"

    # keep three fields, let "sku" be the document id, reject duplicate ids
    curl -s -X POST "http://localhost:8080/api/ingest/file?include=sku,title,price&idField=sku&idMode=create" \
      -F "file=@catalogue.json"

    # a second file into the same index: the documents already there are kept
    curl -s -X POST "http://localhost:8080/api/ingest/file?index=orders&append=true" \
      -F "file=@orders-november.json"

    # declare two field types and one index setting
    curl -s -X POST http://localhost:8080/api/ingest/file -F "file=@quotes.csv" \
      -F 'mapping={"properties":{"isbn":"keyword","price":"double"},"settings":{"number_of_replicas":0}}'

    # the mapping only: the index name and body come back, nothing is written
    curl -s -X POST "http://localhost:8080/api/ingest/file?dryRun=true" -F "file=@notes.txt"

    # a dense vector per record: embed takes a comma-separated list of the fields it is built
    # from, densevector names the field the vector is stored in, and the mapping declares that
    # field as a dense_vector at the model's own width before any document is written
    curl -s -X POST "http://localhost:8080/api/ingest/file?index=wiki-articles&idField=identifier&append=true&embed=name,summary&densevector=embedded" \
      -F "file=@wiki-articles.json"

    # a JSON body that wraps its records in an object: the elements are indexed, the wrapper is not
    curl -s -X POST http://localhost:8080/api/ingest/file -F "file=@export.json"

    # the same ingest from a piped body, with an explicit index name; the body may carry any
    # content type - text/plain, text/csv, application/json, application/x-ndjson
    curl -s -X POST "http://localhost:8080/api/ingest/file?name=notes.txt&index=notes" \
      -H "Content-Type: text/plain" --data-binary @notes.txt
    curl -s -X POST "http://localhost:8080/api/ingest/file?name=quotes.csv&index=quotes" \
      -H "Content-Type: text/csv" --data-binary @sample-data/quotes.csv

    # two top-level arrays: one index per array, named knowledge_set_<stem>_<stamp>_<field>
    curl -s -X POST http://localhost:8080/api/ingest/file -F "file=@video-tweets.json"

Only array elements are indexed. A JSON body that is the array itself, or an object carrying one
(an API page, an export wrapper), contributes its elements: the wrapper is never a document, and
a JSON body with no array at all answers 400 instead of being indexed whole. A record that wraps
its article in a content object is a wrapper too: the fields of that element are lifted into the
document, so the article is stored flat instead of nested one level down, and the id is still read
from the record as it arrived. A body counts as
JSON only when it opens with { or [ and holds one value, so a CSV whose first cell is quoted or
numeric is never mistaken for JSON. JSONL and CSV are read as records too, and a JSONL line that
is an array contributes its own elements - so a dump stored one batch per line indexes its
articles rather than its lines; anything else is split into documents by mode (auto, blocks,
lines, file). The inferred types are chosen for
analytical queries: a string up to 120 characters becomes keyword, so a term filter and an
aggregation both work on it, while longer prose becomes text with a keyword subfield for exact
match; integers long, decimals double, ISO dates date, and a field whose values
disagree falls back to that same text plus keyword pair. The mapping is ordered identity and
category fields first (id, sku, code, name, category, status, tags), then dates, then numbers,
then the remaining keyword fields, then prose, the most present field leading each group.
recreate=false refuses to replace an index of the same
name, and append=true is the way to build one index from several files: the index and its
documents stay, the mapping gains the fields the new file brings, and the records are added
beside the ones already stored (an existing id is overwritten unless idMode=create rejects it).

When an object carries more than one top-level array of records and no array is named, the file
is imported as a set: every array gets an index of its own, named
knowledge_set_<stem>_<stamp>_<field>, so video-tweets.json with the arrays "videos" and "tweets"
becomes knowledge_set_video-tweets_20261123_101312_4f2a9c1b_videos and
knowledge_set_video-tweets_20261123_101312_4f2a9c1b_tweets. The answer lists each index under "indices" with its
own counts, mapping and samples, plus the totals. Naming one array with ?array= imports that
array alone.

The response carries the import id, the index, the counts, the mapping and settings that were
used, up to three sample records, the warnings (mixed types, sparse fields, skipped CSV rows),
the first rejected records with the cluster's own reason, the provenance of the request and one
log line per batch. Every import is also written to knowledge_file_imports, so it can be audited
or replayed later:

    curl -s "http://localhost:8080/api/ingest/imports?limit=10"

### A file that lives at a url

A file that is already published does not have to be downloaded by hand first. POST
/api/ingest/http (HttpIngestService) takes the address, streams the body into a spool file chunk by chunk, and then
imports it through exactly the same path an upload takes: the same records, the same inferred
mapping, the same ledger. Nothing is buffered in memory while the file arrives, so a large remote
export costs no more heap than its parse, and the spool file is removed whatever happens.

The answer is one JSON object, which is what a script wants:

    curl -s -X POST "http://localhost:8080/api/ingest/http?url=https://example.com/data.json&index=orders&idField=id"

Add stream=true for the SSE frames instead, so a slow host is visible while it arrives:

    curl -sN -X POST "http://localhost:8080/api/ingest/http?url=https://example.com/data.json&index=orders&idField=id&stream=true"

    data: {"phase":"fetch","url":"https://example.com/data.json","filename":"data.json","contentType":"application/json","status":200}
    data: {"phase":"download","bytes":524288}
    data: {"phase":"read","filename":"data.json","bytes":1048576}
    data: {"done":true,"importId":"imp_4f2a9c1b","index":"orders","documents":2,"indexed":2,"source":"http"}

Every option of /api/ingest/file works here unchanged - index, mode, array, include, exclude,
flatten, idField, idMode, mapping, recreate, append, dryRun, embed and densevector - and each one
is read from the query string or from a JSON body, so a long request can be posted as one object:

    curl -s -X POST "http://localhost:8080/api/ingest/http" -H "Content-Type: application/json" -d '{"url":"https://example.com/export.json","array":"payload.items","include":"sku,title","idField":"sku"}'

Only an absolute http or https address is fetched: a file: url, a relative path or a bare host is
refused with 400 rather than read from disk, a host answering a non-2xx status is reported as 502
with that status, and an unreachable host as 502 with the reason. Redirects are followed, the
remote name comes from content-disposition or the last path segment, and the index is named from
it exactly as an upload is. The result also says where it came from: source http, the url, the
filename, the content type and the bytes that were streamed.

scripts/verify.sh checks both shapes, using the service's own /api/pipeline list as the remote
file: the dry run reads it and writes nothing, the streaming call ends in a done frame, and a
file: url has to answer 400.

### A bucket, one tenant at a time

POST /api/ingest/s3 imports objects straight out of a bucket, with a profile per tenant. Any
S3-compatible host answers - MinIO, Ceph, Wasabi, AWS - because the client signs its own requests
with Signature Version 4 and needs no vendor SDK. The browser app speaks to MinIO only; this
endpoint has no such limit and no profile assumes a provider.

The tenant micro id is part of every index name: an object imported for the tenant acme lands in
knowledge_s3_acme_<stem>_<stamp>, and a named index becomes knowledge_s3_acme_<name>. Tenants can
therefore share a cluster, a bucket or even a key prefix without ever sharing an index, and the
tenant always comes from the profile, never from the request.

    # the profiles, the default one flagged, no credentials in the answer
    curl -s "http://localhost:8080/api/ingest/s3/profiles"

    # everything under the default profile prefix, as one JSON object
    curl -s -X POST "http://localhost:8080/api/ingest/s3"

    # the same import as SSE frames, when a run is long enough to watch
    curl -sN -X POST "http://localhost:8080/api/ingest/s3?stream=true"

    # one named object from a named profile
    curl -s -X POST "http://localhost:8080/api/ingest/s3?profile=acme&keys=exports/orders.json&idField=id"

    # a prefix instead of keys, shaped and embedded like any other import
    curl -s -X POST "http://localhost:8080/api/ingest/s3?profile=acme&prefix=exports/&embed=name,summary&limit=20"

    # a profile defined while the service runs
    curl -s -X POST "http://localhost:8080/api/ingest/s3/profiles" \
      -H "Content-Type: application/json" \
      -d '{"id":"acme","tenant":"acme","endpoint":"https://s3.eu-central-1.amazonaws.com","region":"eu-central-1","bucket":"acme-docs","accessKey":"...","secretKey":"...","pathStyle":false}'

Every file ingest option applies to each object: mode, array, include, exclude, flatten, idField,
idMode, mapping, recreate, append, dryRun, embed and densevector. Objects imported into one named
index append after the first, so a batch never wipes what it just wrote. The answer names the
profile, the tenant, the index prefix, each object with its counts, the indices created, the
objects that failed with the reason the host gave, and one log line each; every imported object
is written to knowledge_ingest_log like any other ingest.

The stream carries a profile frame, then a fetch and an indexed frame per object, then a done
frame with the totals. An object that cannot be read becomes an error frame and the batch carries
on.

Profiles are configured under tactical.s3.profiles (id, tenant, endpoint, region, access key,
secret key, bucket, prefix, pathStyle), and S3_DEFAULT_PROFILE names the one a request lands on
when it names none. pathStyle=true suits MinIO and Ceph; AWS wants false.

### The ingest log

Every successful ingest under /api/ingest/* leaves one record in knowledge_ingest_log. It is
written once the data is in place and can never fail the ingest it describes: the endpoint that
was called, the parameters it was given (the topics and core for a core ingest, the shaping
options plus the file name or url for an import) and a summary of what it created - the index or
indices, documents, indexed, failed, vectors, and the import or job id. A dry run creates
nothing, so it is not an entry.

    curl -s "http://localhost:8080/api/ingest/log?limit=10"

Entries are indexed with refresh=true, so the import a script just ran is readable straight away,
and the one log covers all four shapes: a core built from topics, a posted file, a file fetched
from a url, and a background job (including a scheduled one).

### Every variation, as a curl command

scripts/verify.sh checks exactly the calls below. The first block writes the small test files it
uses, so everything after it can be pasted in order into one shell at the project root:

    BASE=http://localhost:8080

    # a wrapper object with two records, a CSV with a BOM, a quoted cell spanning two lines and
    # a row of the wrong width, a fully quoted CSV, two top-level arrays, and an object with no
    # array at all
    printf '{"meta":{"source":"verify"},"records":[{"sku":"A-1","title":"First","price":9.5},{"sku":"A-2","title":"Second","price":12}]}' > /tmp/records.json
    printf '\357\273\277sku,title\n"A-1","First\nline"\n"A-2","Second"\nbroken,row,extra\n' > /tmp/records.csv
    printf '"sku","title"\n"A-3","Third"\n"A-4","Fourth"\n' > /tmp/quoted.csv
    printf '{"videos":[{"id":"v1","title":"One"},{"id":"v2","title":"Two"}],"tweets":[{"id":"t1","text":"a"},{"id":"t2","text":"b"}]}' > /tmp/set.json
    printf '{"only":"an object"}' > /tmp/noarray.json

One call per variation, in the order the script runs them:

    # 1  the mapping only: both array elements read, the wrapper ignored, nothing written
    curl -s -X POST "$BASE/api/ingest/file?dryRun=true&array=records&idField=sku" \
      -F "file=@/tmp/records.json"

    # 2  the real import: knowledge_file_verify_upload, two documents, sku as the id
    curl -s -X POST "$BASE/api/ingest/file?index=verify_upload&array=records&idField=sku" \
      -F "file=@/tmp/records.json"

    # 3  shaping: include keeps two fields, so price never reaches the mapping
    curl -s -X POST "$BASE/api/ingest/file?dryRun=true&array=records&include=sku,title&idField=sku" \
      -F "file=@/tmp/records.json"

    # 4  CSV: the BOM is dropped, the quoted cell keeps its newline, the short row is skipped
    #    and named in the warnings; two rows indexed
    curl -s -X POST "$BASE/api/ingest/file?index=verify_csv&idField=sku" -F "file=@/tmp/records.csv"

    # 4b a fully quoted CSV: its first cell is a JSON string, so it must still read as records
    curl -s -X POST "$BASE/api/ingest/file?index=verify_quoted&idField=sku" -F "file=@/tmp/quoted.csv"

    # 5  the same CSV piped as the body, carrying its own content type
    curl -s -X POST "$BASE/api/ingest/file?name=piped.csv&index=verify_piped" \
      -H "Content-Type: text/csv" --data-binary @/tmp/records.csv

    # 6  two top-level arrays and no array named: knowledge_set_set_<stamp>_videos and
    #    knowledge_set_set_<stamp>_tweets, four documents across the two
    curl -s -X POST "$BASE/api/ingest/file?idField=id" -F "file=@/tmp/set.json"

    # 7  recreate=false against an index that exists: refused with 409, nothing replaced
    curl -s -o /dev/null -w '%{http_code}\n' -X POST \
      "$BASE/api/ingest/file?index=verify_upload&recreate=false&array=records" \
      -F "file=@/tmp/records.json"

    # 8  append=true: a second file joins the same index, "indexed":1, the first file kept
    curl -s -X POST \
      "$BASE/api/ingest/file?index=verify_upload&array=records&idField=sku&append=true" \
      -F "file=@/tmp/records2.json"

    # 9  idMode=create against the same ids: both rejected, "failed":2, nothing overwritten
    curl -s -X POST \
      "$BASE/api/ingest/file?index=verify_upload&array=records&idField=sku&append=true&idMode=create" \
      -F "file=@/tmp/records.json"

    # 10 a JSON object with no array: refused with 400 rather than indexed whole
    curl -s -o /dev/null -w '%{http_code}\n' -X POST "$BASE/api/ingest/file?dryRun=true" \
      -F "file=@/tmp/noarray.json"

    # 11 the ledger: every import, newest first
    curl -s "$BASE/api/ingest/imports?limit=10"

The three shipped samples, posted as they are - the expected counts are the files' own, so a
reader that quietly drops records fails the check instead of passing with a smaller number:

    BASE=http://localhost:8080

    # 27 NDJSON documents
    curl -s -X POST "$BASE/api/ingest/file?index=verify_documents" \
      -F "file=@sample-data/documents.ndjson"

    # 415 export entries trimmed to three fields: the dry run first, then the import
    curl -s -X POST "$BASE/api/ingest/file?dryRun=true&include=name,instructions,category&idField=name" \
      -F "file=@sample-data/personas-export.json"
    curl -s -X POST "$BASE/api/ingest/file?index=verify_personas_export&include=name,instructions,category&idField=name" \
      -F "file=@sample-data/personas-export.json"

    # 36,937 quote rows parsed and typed by a dry run, which writes nothing
    curl -s -X POST "$BASE/api/ingest/file?dryRun=true" -F "file=@sample-data/quotes.csv"

Cleanup, which the script prints but leaves to you. The file indices are dropped through
Elasticsearch directly, because /api/cores only resolves knowledge_core_ names:

    for index in verify_upload verify_csv verify_piped verify_quoted verify_documents \
                 verify_personas verify_personas_export; do
      curl -s -X DELETE "http://localhost:9200/knowledge_file_$index"; echo
    done

    # the set indices carry the date in their name, so list them before deleting
    curl -s "http://localhost:9200/_cat/indices/knowledge_set_set_*?h=index"

## Pipelines

A pipeline is a JSON document in the dedicated index knowledge_pipelines, and that document is the
whole definition: an ordered list of steps, each one an Elasticsearch search, a tag count, a cited
answer, or one model pass over what the step before it produced. Running a pipeline answers with a
single result JSON carrying every step's output, how long it took and the result of the last step,
so a run can be kept, diffed and compared with the next one.

Thirty pipelines are seeded: six that cover the main routes, ten more for testing every shape the
runner executes, one that times the embedding models of the endpoint index, one that benchmarks
them and then builds two cores with the winner, and twelve that put the reranker, the sharpened
task and the JSON answer shapes through their paces.
Every start adds the ones that are missing, and
POST /api/pipeline/seed writes them on demand:

| Id | Steps | What it answers |
| --- | --- | --- |
| hybrid-cited-answer | hybrid search, cited answer | the shortest useful pipeline: one search, one answer citing its sources |
| bm25-brief | BM25 search, llm | a written brief over the six keyword hits |
| semantic-keywords | kNN search, llm (json) | the five terms a reader should try next |
| tag-drilldown | tag scoped search, cited answer | an answer from inside one tag path |
| tag-landscape | tag counts, hybrid search, llm | the themes in the hits and the gap the tags leave open |
| full-spectrum | BM25, hybrid, cited answer | both retrievers, one cited answer over the hybrid list |
| tags-only | tag counts | the tag counts of every core in scope: one step, no search, no model call |
| retrieval-only | BM25, kNN | the two lists side by side without a completion, to compare retrievers |
| wide-cited-answer | hybrid (k 25), cited answer | a wide net, answered from the twelve best sources |
| single-hit-brief | kNN (k 1), llm | a brief on one hit alone: the smallest model call worth making |
| tag-scoped-answer | tag counts, tag scoped kNN, cited answer | an answer from inside one tag path, counts first |
| comparison-table | hybrid, llm (json) | a JSON table of where the sources agree and differ |
| evidence-json | BM25 (k 12), llm (json) | each claim with the hit number it came from, as JSON |
| executive-summary | hybrid (k 15), llm | three sentences of findings, then one next action |
| question-set | kNN, llm (json) | five questions these sources can already answer, as JSON |
| full-audit | BM25, kNN, hybrid, cited answer | every retriever in one four step run |
| embedding-benchmark | embedding benchmark | every embedding model of the LLM endpoint index timed on one probe: the fastest first |
| ollama-speed-test | speed test | the Ollama endpoints of the endpoint index pinged and scored against the chat calls they actually answered: the ping times, the real call times, the scores, the model list each host serves, the fastest host |
| reranked-cited-answer | hybrid (k 20), rerank (8), cited answer | a wide net reordered on the query's own terms, then a cited answer over the best eight |
| reranked-brief | BM25 (k 25), rerank (6), llm | a wide keyword net reordered, then a brief over the six that fit best |
| rerank-only | hybrid (k 30), rerank (10) | the order the reranker produces, with no model call and no embedding |
| deep-audit | BM25, kNN, hybrid, rerank, cited answer | every retriever, the hybrid list reordered, then a cited answer |
| enhanced-brief | enhance (detailed), hybrid search, llm | the query sharpened into a brief, a search, then the answer to the sharpened task |
| expertise-panel | enhance, expertise (5), llm (persona auto) | the query sharpened, the expertise ranked, then a critique in the top persona's voice |
| tag-questions | tag counts, tag scoped kNN, llm (json) | five questions the sources inside one tag path already answer |
| risk-register | hybrid (k 15), llm (json) | every risk with a severity, its evidence and a mitigation |
| timeline-brief | hybrid (k 12), llm | the events the hits carry as one timeline, oldest first |
| gap-analysis | tag counts, hybrid search, llm | what the corpus covers, what it never covers, and what a reader still has to ask |
| reranked-digest | tag counts, hybrid (k 20), rerank (6), llm | a one page digest of the six hits that fit the question best |
| next-actions | hybrid, cited answer, llm (json) | the five actions a cited answer implies, with an owner and a reason each |

A seeded pipeline is never overwritten by a second seed unless replace is on, so a definition that
was edited stays edited.

### The document

    {
      "id": "hybrid-cited-answer",
      "name": "Hybrid search, cited answer",
      "description": "One hybrid search, then a cited answer over the originals it found.",
      "tags": ["rag", "hybrid", "citations"],
      "steps": [
        {"id": "s1", "type": "search", "mode": "hybrid", "k": 8},
        {"id": "s2", "type": "rag", "limit": 8}
      ],
      "created": "2026-11-24T10:12:03.441Z",
      "updated": "2026-11-24T10:12:03.441Z"
    }

The id is the document id, slugged from the id or the name the body carries; created and updated
are written by the service. The steps field is stored unmapped on purpose, so a step carries
whatever its type needs without a mapping rejecting it.

### Step types

| type | Fields | What it does |
| --- | --- | --- |
| search | mode (text, knn, hybrid), k, cores, tags | the three retrieval modes; a non-empty tags becomes the tag-scoped kNN search |
| tagCounts | cores | the cluster's own tag aggregation, as tag and count pairs |
| rerank | top | reorders the hits of the search before it on the query's own terms - a term in the title counts double, in the snippet once, a tag equal to a term twice - and keeps the best top of them (8 by default). A lexical pass, so it costs no model call and no embedding, and the cited answer after it reads the sources that fit the question |
| rag | limit, persona, model | a cited answer over the hits of the search before it |
| llm | prompt, json, model, persona | one completion; json asks the host for a JSON object |
| enhance | style, audience, model | the query rewritten into a brief by the prompt endpoint |
| expertise | top, model | the expertise areas the query needs, best first, with the personas behind them |
| embedding | runs, models, activate, text | every embedding model of the endpoint index timed on one probe; activate makes the fastest model's endpoint the active one, so the steps after it run on that model |
| fileImport | directory, plus every file ingest option (index, idField, append, embed, source, densevector, …) | every .json file of a directory imported into one index, one file after another, each through the path a posted file takes |
| ingest | queries, coreName, embed, expandQueries, resultLimit, skipSingleTag | a core built from topics: expand the queries, wide net, tag and index; the seeded sample leaves embed off, so a run is fast |

A step may also carry model and persona, which override the ones the run was called with, and an
id, which is how the result JSON reports it. Every definition is validated before it is stored: a
known type, a real search mode, a prompt on an llm step, a coreName on an ingest step, a
directory on a fileImport step, and a search ahead of any rag step.

The embed-then-ingest sample chains exactly that: the benchmark runs first and activates the
fastest embedding endpoint, then the two ingest steps build the microplastics core and the space
craft design core, so one run shows the model choice and what it costs:

    curl -s -X POST http://localhost:8080/api/pipeline/embed-then-ingest/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'

### Placeholders

An llm prompt, or a tag on a search step, may carry four placeholders, filled from what the earlier
steps produced: {{query}} is the query the run was called with, {{hits}} the hits of the last search
as numbered lines, {{tags}} the last tag counts as tag (count), and {{input}} the text of the last
step.

### One run of each of the thirty

Every seeded pipeline, with the question its run answers:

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

The run body is the query alone; model and persona are optional, and a step that carries its own
wins over the one the run was given. The same thirty commands are block 15 of /api/help, so a
sheet taken from the service always matches this list:

    # hybrid-cited-answer - hybrid search, then a cited answer: the shortest useful run
    curl -s -X POST http://localhost:8080/api/pipeline/hybrid-cited-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # bm25-brief - keyword search, then a written brief over the six hits
    curl -s -X POST http://localhost:8080/api/pipeline/bm25-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # semantic-keywords - vector search, then five terms to try next, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/semantic-keywords/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # tag-drilldown - the query used as a tag path, then a cited answer from inside it
    curl -s -X POST http://localhost:8080/api/pipeline/tag-drilldown/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # tag-landscape - tag counts and hits, then the themes and the gap they leave
    curl -s -X POST http://localhost:8080/api/pipeline/tag-landscape/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # full-spectrum - BM25 then hybrid, then one cited answer over both
    curl -s -X POST http://localhost:8080/api/pipeline/full-spectrum/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # tags-only - tag counts alone: no search, no model call, the cheapest smoke test
    curl -s -X POST http://localhost:8080/api/pipeline/tags-only/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # retrieval-only - BM25 and kNN side by side, no completion
    curl -s -X POST http://localhost:8080/api/pipeline/retrieval-only/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # wide-cited-answer - a 25 hit hybrid net, answered from the twelve best sources
    curl -s -X POST http://localhost:8080/api/pipeline/wide-cited-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # single-hit-brief - one kNN hit, three sentences: the smallest model call worth making
    curl -s -X POST http://localhost:8080/api/pipeline/single-hit-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # tag-scoped-answer - tag counts, tag scoped kNN, then a cited answer
    curl -s -X POST http://localhost:8080/api/pipeline/tag-scoped-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # comparison-table - where the sources agree and differ, as a JSON table
    curl -s -X POST http://localhost:8080/api/pipeline/comparison-table/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # evidence-json - each claim with the hit number it came from, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/evidence-json/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # executive-summary - three sentences of findings, then one next action
    curl -s -X POST http://localhost:8080/api/pipeline/executive-summary/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # question-set - five questions these sources can already answer, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/question-set/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # full-audit - BM25, kNN, hybrid and a cited answer in one four step run
    curl -s -X POST http://localhost:8080/api/pipeline/full-audit/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # embedding-benchmark - every embedding model of the LLM endpoint index timed: the fastest first
    curl -s -X POST http://localhost:8080/api/pipeline/embedding-benchmark/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # ollama-speed-test - the Ollama endpoints of the index pinged and scored against their real call times, with the model list each serves
    curl -s -X POST http://localhost:8080/api/pipeline/ollama-speed-test/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # embed-then-ingest - the fastest embedding model activated, then two cores built from topics
    curl -s -X POST http://localhost:8080/api/pipeline/embed-then-ingest/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # reranked-cited-answer - a 20 hit hybrid net, reordered on the query terms, answered from the best eight
    curl -s -X POST http://localhost:8080/api/pipeline/reranked-cited-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # reranked-brief - a 25 hit keyword net, reordered, then a brief over the six best
    curl -s -X POST http://localhost:8080/api/pipeline/reranked-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # rerank-only - one wide search and the reorder alone: no model call, no embedding
    curl -s -X POST http://localhost:8080/api/pipeline/rerank-only/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # deep-audit - BM25, kNN, hybrid, the reranker, then a cited answer: five steps
    curl -s -X POST http://localhost:8080/api/pipeline/deep-audit/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # enhanced-brief - the query sharpened into a brief, a hybrid search, then the answer
    curl -s -X POST http://localhost:8080/api/pipeline/enhanced-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # expertise-panel - the query sharpened, the expertise ranked, then a critique in that voice
    curl -s -X POST http://localhost:8080/api/pipeline/expertise-panel/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # tag-questions - tag counts, a search inside the tag path, then five questions, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/tag-questions/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # risk-register - every risk with a severity, its evidence and a mitigation, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/risk-register/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # timeline-brief - the events the hits carry, as one timeline, oldest first
    curl -s -X POST http://localhost:8080/api/pipeline/timeline-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # gap-analysis - tag counts and hits, then what the corpus never covers
    curl -s -X POST http://localhost:8080/api/pipeline/gap-analysis/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # reranked-digest - tag counts, a wide net, the reranker, then a one page digest
    curl -s -X POST http://localhost:8080/api/pipeline/reranked-digest/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'
    
    # next-actions - a cited answer, then the five actions it implies, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/next-actions/run \
      -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation"}'

### The thirty on their own

scripts/test-pipelines.sh runs the sample pipelines and nothing else: no ingest, no personas, no
fixtures, so it answers one question - does the pipeline layer run every shape it publishes. It
seeds the samples that are missing, runs each one once, and prints PASS or FAIL with the run time
of that run. A pipeline passes when its run answers 200 with "ok":true and a steps array.

    scripts/test-pipelines.sh                           # http://localhost:8080
    scripts/test-pipelines.sh http://host:8080
    PIPELINE_QUERY="risk" scripts/test-pipelines.sh
    PIPELINE_TIMEOUT=300 scripts/test-pipelines.sh      # per-run limit, 180s by default

The topic defaults to "microplastics in marine food webs and marine conservation", which the
sample set covers, and the exit code is the number of pipelines that failed, so it is 0 only when
all thirty pass.
tags-only and retrieval-only make no model call, so they pass on a service without Ollama; the
other fifteen need one, and a run that answers ok:false carries the reason in its failing step.

### The endpoints

| Method | Path | Body | Returns |
| --- | --- | --- | --- |
| GET | /api/pipeline | - | index, count and every stored pipeline, newest change first |
| GET | /api/pipeline/components | - | step types, placeholders and every component, each with the endpoint it mirrors and the steps it adds |
| POST | /api/pipeline/seed | optional replace | created, updated, skipped and the ids |
| GET | /api/pipeline/{id} | - | one pipeline, the whole JSON definition, 404 when unknown |
| POST | /api/pipeline | name (or id), description, tags, steps | the stored pipeline |
| PUT | /api/pipeline/{id} | any of name, description, tags, steps, persona, model | the updated pipeline |
| DELETE | /api/pipeline/{id} | - | the id that was removed |
| POST | /api/pipeline/{id}/steps | component or endpoint, params, optional id | the pipeline and the step ids that were added |
| DELETE | /api/pipeline/{id}/steps/{stepId} | - | the pipeline without that step |
| POST | /api/pipeline/{id}/run | query, optional model and persona | ok, every step with its output and ms, the last result, tookMs |

    # what is stored, and what a pipeline can be built from
    curl -s http://localhost:8080/api/pipeline
    curl -s http://localhost:8080/api/pipeline/components

    # one definition, exactly as it is stored
    curl -s http://localhost:8080/api/pipeline/hybrid-cited-answer

    # create one, then run it
    curl -s -X POST http://localhost:8080/api/pipeline -H "Content-Type: application/json" \
      -d '{"name":"My pipeline","steps":[{"id":"s1","type":"search","mode":"hybrid","k":5}]}'
    curl -s -X POST http://localhost:8080/api/pipeline/my-pipeline/run \
      -H "Content-Type: application/json" -d '{"query":"microplastics in marine food webs and marine conservation"}'

    # add a component by its key: the steps it carries are appended, ids assigned
    curl -s -X POST http://localhost:8080/api/pipeline/my-pipeline/steps \
      -H "Content-Type: application/json" -d '{"component":"llm.brief"}'

    # the same by the endpoint the component mirrors, with one parameter overridden
    curl -s -X POST http://localhost:8080/api/pipeline/my-pipeline/steps \
      -H "Content-Type: application/json" \
      -d '{"endpoint":"POST /api/search","params":{"mode":"knn","k":20}}'

    # update, remove a step, delete
    curl -s -X PUT http://localhost:8080/api/pipeline/my-pipeline \
      -H "Content-Type: application/json" -d '{"description":"Search, then a brief."}'
    curl -s -X DELETE http://localhost:8080/api/pipeline/my-pipeline/steps/s2
    curl -s -X DELETE http://localhost:8080/api/pipeline/my-pipeline

### What a run answers

    {
      "ok": true,
      "id": "hybrid-cited-answer",
      "name": "Hybrid search, cited answer",
      "query": "microplastics in marine food webs and marine conservation",
      "tookMs": 4210,
      "steps": [
        {"step": "s1", "type": "search", "ok": true, "ms": 180, "summary": "8 hits of 8",
         "output": {"hits": ["..."], "total": 8, "tookMs": 180, "scopeNote": ""}},
        {"step": "s2", "type": "rag", "ok": true, "ms": 4030, "summary": "8 sources, 640 characters",
         "output": {"answer": "The ocean ...", "sources": ["..."]}}
      ],
      "result": {"answer": "The ocean ...", "sources": ["..."]},
      "hits": 8
    }

A step that cannot run stops the pipeline there: ok is false, the failing step carries the reason
in error, and the steps before it keep their output. The endpoint still answers 200, because the
result JSON is the answer a caller keeps.

## Automation, export and reporting

Ingestion can run as a background job, so a long core never holds a request open. The submit
answers 202 with a job id, and the job reports queued, running, then done or failed with the
counts and the log lines it produced.

    curl -s -X POST http://localhost:8080/api/ingest/jobs -H "Content-Type: application/json" \
      -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":false}'
    curl -s http://localhost:8080/api/ingest/jobs
    curl -s http://localhost:8080/api/ingest/jobs/{id}
    curl -s -X DELETE http://localhost:8080/api/ingest/jobs/{id}

The same job path runs on a timer. Switch it on with INGEST_AUTO_ENABLED=true, name the core
with INGEST_AUTO_CORE, list its topics under tactical.ingest.auto.queries in application.yml,
and every tactical.ingest.auto.delay-ms milliseconds a job is queued. The schedule is a job
submitter and nothing more, so a timed run appears in /api/ingest/jobs like any other.

One call can also carry the whole RAG turn - search, resolve the originals, answer with
citations - and the installation reports itself in one response:

    curl -s -X POST http://localhost:8080/api/rag/chat -H "Content-Type: application/json" \
      -d '{"query":"microplastics in marine food webs and marine conservation","mode":"hybrid","k":5,"persona":"marine-biologist"}'

    curl -s http://localhost:8080/api/reports/overview

A core exports as NDJSON (every field, the vector left out) or CSV (the columns a spreadsheet
reads), limited by ?limit= and capped at 10000 documents:

    curl -s "http://localhost:8080/api/export/cores/verify?format=ndjson&limit=100" > core.ndjson
    curl -s "http://localhost:8080/api/export/cores/verify?format=csv&limit=100" > core.csv

### Read a whole index

The export above stops at ten thousand documents and the search endpoints stop at the k they are
given, because both build the answer in one response. A scroll reads an index of any size: the
first call opens a cursor on the cluster and answers its first page, every call after it asks that
cursor for the next page, and an empty page means the end. The pages come from one snapshot, so a
document indexed while a reader is paging never shifts the pages under it.

    # open a cursor: the first page, and the scroll_id every next page is asked with
    curl -s -X POST http://localhost:8080/api/scroll -H "Content-Type: application/json" \
      -d '{"index":"knowledge_core_verify","size":100}'

    # the next page, then the next: the id the page before it carried
    curl -s -X POST http://localhost:8080/api/scroll/next -H "Content-Type: application/json" \
      -d '{"scrollId":"<the scroll_id the first page returned>"}'

    # release the cursor when you stop early, so the snapshot is not held until the ttl runs out
    curl -s -X POST http://localhost:8080/api/scroll/clear -H "Content-Type: application/json" \
      -d '{"scrollId":"<the same id>"}'

| Body field | Default | What it does |
| --- | --- | --- |
| index | required | the index to read: GET /api/cores lists them, and a wildcard or a comma list reads several at once |
| query | none | text matched against title, name, summary, snippet, content, description and abstract; no query reads the index from the first document on |
| esQuery | none | a whole Elasticsearch query object instead of query, for a filter the text form cannot express |
| size | 100 | documents per page, at most 1000: the cluster holds the whole page in memory |
| ttl | 1m | how long the cursor survives between two calls, such as 30s, 2m or 1h |

Each document comes back as index, id and source, with the whole stored document under source,
which is what a scroll is for: reading the documents themselves rather than a scored hit list.
hasMore is false on the page that ends the cursor, done is true on the empty page that follows it.
A page size is the one thing that decides the cost of a run, so a 36,937 row corpus read in pages
of 1000 is 37 calls and 37 pages of memory rather than one response holding the whole corpus.

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| "Unknown persona 'x'" | nothing was imported in this run, or the id is wrong | POST /api/personas/import, then check the ids with GET /api/personas |
| Persona import reports created 0 | every entry lacked a name, or the file was empty | check the shape: an array of personas, or hits with the persona under _source |
| "No core in scope has a vector field" | the core was ingested with embed false, or its mapping predates embeddings | POST /api/cores/{name}/mapping adds the field, then re-ingest |
| "Query vector is 768d but the cores store 384d" | the embedding model changed | delete the core and ingest it again with the current model |
| Empty kNN result with documents present | vectors were never stored | re-ingest with embed true, then check hasVectors in /api/cores |
| "The model host returned no vector" | the embedding model is not pulled | ollama pull nomic-embed-text |
| Model calls are ten to a hundred times slower in the stack than against a local install | the container runs the model on the CPU: no GPU was handed to it, and Docker Desktop on macOS cannot pass one through | take docker-compose.gpu.yml on Linux, or activate the ollama-host endpoint so the host install does the inference - see "When the container is slower than a local install" |
| 502 naming the Elasticsearch URL | the cluster is unreachable, or it is secured and ES_USERNAME / ES_PASSWORD are empty | check ES_URL and the credentials |
| Ingest returns 404 | no source indices exist yet | load documents into Elasticsearch, or run scripts/import-samples.sh |
| "Text fields are not optimised for aggregations" | the tags field was auto-mapped as text | the tags aggregation retries on tags.keyword automatically; a core built by an old version may need a reindex |
| 413 on a file upload | the file is above the multipart limit | raise spring.servlet.multipart.max-file-size in application.yml |
| S3 import answers 404 "No objects" | the prefix matched nothing, or the bucket is empty | name the objects with keys=, or check prefix and bucket in GET /api/ingest/s3/profiles |
| S3 import answers 502 | the host refused the request, or the credentials or region are wrong | read the reason in the answer: SignatureDoesNotMatch means the secret, NoSuchBucket the bucket name, a timeout the endpoint |
| S3 import answers 409 "No S3 profile" | tactical.s3.profiles is empty | add a profile in application.yml, or POST one to /api/ingest/s3/profiles |
| A CSV is refused as "no array in the posted JSON" | the body opens like JSON, or the reader predates this version | the reader only treats a body as JSON when it opens with { or [ and holds one value |
| POST /api/ingest/file answers 400 "A request body is required" | the piped upload was called with no body, which the service refuses as a client error in the API's error envelope | post the content as the request body (--data-binary @file), or upload the file as multipart to the same path |
| docker compose ps shows app at Created, and docker compose logs app prints nothing | the app was waiting for Elasticsearch to be healthy, or for ollama-pull to finish, before it was started at all | this compose file starts it as soon as the containers exist; if yours still waits, take the current docker-compose.yml. docker compose logs app then names every stage of the build and the wait |
| Elasticsearch keeps restarting, or its healthcheck never turns green | on Linux the host needs vm.max_map_count=262144, and a 1 GB heap needs the memory behind it | sudo sysctl -w vm.max_map_count=262144, then docker compose up -d elasticsearch and read docker compose logs elasticsearch |
| 9200 answers nothing from the host | the container is not running, or another process already holds 9200 | docker compose ps, docker compose logs elasticsearch; the mapping is in docker-compose.yml |

## Works for me :)

Cold machine to a fully checked installation, four blocks. Paste them one after another in the
project root; only the last two take a while.

    # 1  free the port, then build the jar and start it in the background
    killall -9 java
    mvn -q clean package -DskipTests && nohup java -jar target/tactical-core-0.1.0.jar > tactical.log 2>&1 &

    # 2  wait for the port instead of guessing a sleep: health answers when it is ready
    until curl -sf http://localhost:8080/api/health > /dev/null; do sleep 1; done

    # 3  the wikipedia exports, when there are any: put the source files into sample-data/wikipedia
    #    first - any names, json or ndjson or csv - then post every one of them into a single index.
    #    Skip this block while the folder holds only its README - it then says so and exits 1
    bash scripts/import-wikipedia.sh

    # 4  every script, in the order they depend on each other: the personas, then the sample
    #    documents, then the whole pipeline twice, then the thirty-one sample pipelines on their own
    bash scripts/import-personas.sh \
      && bash scripts/import-samples.sh \
      && bash scripts/verify.sh \
      && bash scripts/test-pipelines.sh \
      && bash scripts/test.sh

The seven scripts, what each one does and what it takes:

| Script | What it does | Arguments and variables |
| --- | --- | --- |
| scripts/import-personas.sh | imports a persona export and prints the registry | the file (the shipped sample by default), then the base URL |
| scripts/import-samples.sh | loads the 27 documents, the 36,937 quotes and the persona export | the base URL, then a source index name for the documents |
| scripts/import-wikipedia.sh | posts every source file of sample-data/wikipedia into one index, in name order, each file appended after the last; the folder note and archives are skipped | the base URL, then the index name (articles by default); WIKI_DIR for another folder of source files |
| scripts/verify.sh | every pipeline, PASS or FAIL, exit code = the number of failures | the base URL, the core name; VERIFY_QUERY, VERIFY_TIMEOUT |
| scripts/test-pipelines.sh | the thirty-one sample pipelines only: no ingest, no personas, no fixtures | the base URL; PIPELINE_QUERY, PIPELINE_TIMEOUT |
| scripts/test.sh | the same calls as plain curl, every response printed in full | the base URL, the core name; TEST_QUERY, TEST_TIMEOUT |
| scripts/tactical | the API from the shell, one command per task, --json for the raw answer | --base, --key, --json; TACTICAL_BASE, TACTICAL_KEY, TACTICAL_TIMEOUT |

Each one is self-contained, so any of them can be run on its own against a service that already
has its data:

    # the ones that take arguments, against your own host, core, topic and file
    bash scripts/import-personas.sh ~/personas.json http://host:8080
    bash scripts/import-samples.sh http://host:8080 knowledge_source_mine
    bash scripts/import-wikipedia.sh http://host:8080 my_index
    bash scripts/verify.sh http://host:8080 mycore
    bash scripts/test.sh http://host:8080 mycore
    bash scripts/test-pipelines.sh http://host:8080

    # the query and the per-request limit of each check
    VERIFY_QUERY="risk" VERIFY_TIMEOUT=300 bash scripts/verify.sh
    TEST_QUERY="risk" TEST_TIMEOUT=300 bash scripts/test.sh
    PIPELINE_QUERY="risk" PIPELINE_TIMEOUT=300 bash scripts/test-pipelines.sh

Three things are worth knowing while it runs:

- **tactical.log is the place to look if it never comes up.** A run that stops early is almost
  always ollama not serving, no cluster answering on 9200, or a build that failed and left no jar
  to start; all three are in that file.
- **-DskipTests skips the Maven tests, not the pipelines.** scripts/verify.sh,
  scripts/test-pipelines.sh and scripts/test.sh are the real check, and they run against the live
  service.
- **The order matters.** Personas and samples come before verify, because the ingest and search
  pipelines have nothing to find on an empty cluster; test-pipelines and test run last, because
  both read the core verify built.

To watch the service in the foreground instead, replace line 1 with mvn spring-boot:run, wait for
the "Started TacticalCoreApplication" line, and run line 3 in a second terminal. Stop the service
with killall java, or kill the pid nohup printed in tactical.log.
