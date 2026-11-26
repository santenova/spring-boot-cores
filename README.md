# tactical-core

Spring Boot port of the Tactical knowledge core: ingest documents out of Elasticsearch into
vector knowledge cores, search them with BM25, kNN or hybrid RRF, and synthesise cited answers
through an OpenAI-compatible Ollama endpoint. Chat takes an optional persona, imported from a
JSON file, so one body field switches the voice of the answer.

What it does:

- **Core ingestion** - a topic is expanded by the model into 10 to 14 terms, every source index
  is searched with a wide net, each document is tagged, embedded and bulk indexed into a
  knowledge core.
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
- [Configuration](#configuration)
- [Project structure](#project-structure)
- [Verify the installation](#verify-the-installation)
- [Endpoints](#endpoints)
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

The service answers on http://localhost:8080. GET /api/help prints every call in this README as
a copy-paste curl command, already addressed to the host you asked it from.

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

## Configuration

Every setting has an environment variable with a localhost default in
src/main/resources/application.yml:

| Property | Environment variable | Default | Meaning |
| --- | --- | --- | --- |
| tactical.ollama.base-url | OLLAMA_BASE_URL | http://localhost:11434/v1 | OpenAI-compatible base URL |
| tactical.ollama.api-key | OLLAMA_API_KEY | ollama | Bearer token sent to the host |
| tactical.ollama.chat-model | OLLAMA_CHAT_MODEL | llama3:latest | model for chat, expansion and synthesis |
| tactical.ollama.embedding-model | OLLAMA_EMBED_MODEL | nomic-embed-text | model behind the vectors |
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
| tactical.personas.sample-file | PERSONA_SAMPLE_FILE | classpath:sample-data/personas-export.json | JSON imported at startup |
| tactical.personas.auto-import | PERSONA_AUTO_IMPORT | true | load that file on boot |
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
      scripts/verify.sh               every pipeline, PASS or FAIL, exit code = failures
      scripts/test.sh                 the same calls as plain curl pipelines
      scripts/import-personas.sh      imports a persona file into a running service
      scripts/import-samples.sh       loads every file in sample-data into the cluster
      sample-data/documents.ndjson    24 source documents, one per line
      sample-data/quotes.csv          36,937 quotes with author and tags
      sample-data/personas-export.json 415 personas, imported at startup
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
                    PipelineComponents, PipelineSamples
        web/        Chat, Persona, PersonaRoute, Solution, Search, Core, Rag, RagChat, Ingest,
                    IngestJobs, Export, Report, System, Insight, Sample, File, Text, Prompt,
                    Pipeline, Help controllers

## Verify the installation

One script runs every pipeline below in order and prints PASS or FAIL with the HTTP status:

    scripts/verify.sh                                  # http://localhost:8080, core "verify"
    scripts/verify.sh http://host:8080 mycore
    VERIFY_QUERY="cleaning oceans from plastic pollution" scripts/verify.sh
    VERIFY_TIMEOUT=300 scripts/verify.sh               # per-request limit, 180s by default

It stops at once when the service does not answer at all, bounds every request, lists every
failed pipeline at the end, and its exit code is the number of failures. The file ingest
endpoint is covered as well: the dry run writes nothing, a wrapped array is imported by its
elements only, the shaping options and two CSV shapes are checked, recreate=false is refused
with 409, append=true adds a second file to an index that is already there and keeps the first
file's documents (only the fields the index does not have yet are added, so a field the first
file typed differently keeps its type instead of failing the append), idMode=create rejects the
ids already stored, a JSON body without an array has
to answer 400, and the import ledger is read back. Every file in sample-data is posted at the endpoint too: the 24
NDJSON documents are indexed, the 415 entry persona export is trimmed to three fields and
indexed, and the 36,937 row quote corpus is parsed by a dry run.
The four text passes are checked too: correction, translation, improvement and variation each
answer, and a translate with no target has to be refused with 400. The pipeline endpoints are
covered as well: the samples are listed, the component list is read, a pipeline is created,
a component is appended to it, it is run, renamed, stripped of a step and deleted.

scripts/test.sh is the same pipeline as plain curl calls: it counts nothing and prints every
response as it arrives with its HTTP status, so one step can be read on its own or piped into jq:

    scripts/test.sh                                    # http://localhost:8080, core "verify"
    scripts/test.sh http://host:8080 mycore
    TEST_QUERY="cleaning oceans from plastic pollution" scripts/test.sh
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
    curl -s http://localhost:8080/api/personas/magician

    # 3  define one inline, read it back by its id, then remove it
    curl -s -X POST http://localhost:8080/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Reviewer","instructions":"List the three weakest points of the proposal.","tone":"Blunt"}'
    curl -s http://localhost:8080/api/personas/reviewer
    curl -s -X DELETE http://localhost:8080/api/personas/reviewer

    # 4  a complete answer, then a streamed one - with and without a persona
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Reply with the single word: ready"}'
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Reply with the single word: ready","persona":"magician"}'
    curl -sN -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Say hello in one short sentence."}'
    curl -sN -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Say hello in one short sentence.","persona":"angel"}'

    # 4b the four text passes - correct, translate, improve, variation
    curl -s http://localhost:8080/api/text/modes
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"their going too the market tommorow","mode":"correct"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"The report is ready.","mode":"translate","target":"German"}'
    curl -s -X POST http://localhost:8080/api/text/transform -H "Content-Type: application/json" \
      -d '{"text":"The report is ready.","mode":"variation","count":3,"tone":"formal"}'

    # 4c one rough prompt rewritten, then the same call with a blank prompt refused
    curl -s http://localhost:8080/api/prompt/styles
    curl -s -X POST http://localhost:8080/api/prompt/enhance -H "Content-Type: application/json" \
      -d '{"prompt":"write about our new pricing","style":"detailed","audience":"the sales team"}'

    # 4d which imported persona should answer this prompt, then that answer
    curl -s -X POST http://localhost:8080/api/personas/route -H "Content-Type: application/json" \
      -d '{"prompt":"what are the risks of shipping on friday?"}'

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

    # 7  ingest a core: expand, wide net, tag, embed, bulk index
    curl -s -X POST http://localhost:8080/api/ingest -H "Content-Type: application/json" \
      -d '{"queries":["cleaning oceans from plastic pollution"],"coreName":"verify","embed":true}'

    # 8  the core exists, and its vector field is readable
    curl -s http://localhost:8080/api/cores/verify/mapping
    #    repair a core whose mapping predates embeddings
    curl -s -X POST http://localhost:8080/api/cores/verify/mapping

    # 9  BM25, kNN and hybrid - one body, three modes
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","mode":"text","k":5}'
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","mode":"knn","k":5}'
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","mode":"hybrid","k":5}'

    # 10 tag scoped kNN, then the tag counts behind the navigation
    curl -s -X POST http://localhost:8080/api/search -H "Content-Type: application/json" \
      -d '{"tags":["cleaning oceans from plastic pollution"],"cores":["knowledge_core_verify"]}'
    curl -s -X POST http://localhost:8080/api/search/tags -H "Content-Type: application/json" \
      -d '{"cores":["knowledge_core_verify"]}'

    # 11 what the hits say in plain prose, and the keywords they never carried
    curl -s -X POST http://localhost:8080/api/search/summary -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","hits":[]}'
    curl -s -X POST http://localhost:8080/api/search/keywords -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","hits":[]}'

    # 12 RAG - paste the hits array of the hybrid response into the body
    curl -s -X POST http://localhost:8080/api/rag/synthesize -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","hits":[]}'

    # 13 the same ingest as a background job: submit, list, read by id, cancel
    curl -s -X POST http://localhost:8080/api/ingest/jobs -H "Content-Type: application/json" \
      -d '{"queries":["cleaning oceans from plastic pollution"],"coreName":"verify","embed":true}'
    curl -s http://localhost:8080/api/ingest/jobs
    curl -s http://localhost:8080/api/ingest/jobs/{id}
    curl -s -X DELETE http://localhost:8080/api/ingest/jobs/{id}

    # 14 the whole RAG turn in one call, answered as a persona
    curl -s -X POST http://localhost:8080/api/rag/chat -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution","mode":"hybrid","k":5,"persona":"magician"}'

    # 15 both export formats, then the installation's own report
    curl -s "http://localhost:8080/api/export/cores/verify?format=ndjson&limit=5"
    curl -s "http://localhost:8080/api/export/cores/verify?format=csv&limit=5"
    curl -s http://localhost:8080/api/reports/overview

    # 16 drop the test core
    curl -s -X DELETE http://localhost:8080/api/cores/knowledge_core_verify

Modes are text (BM25), knn (dense vectors) and hybrid (both, fused with RRF); a search body
carrying tags becomes the tag-scoped kNN search. Each stream frame is an SSE data line with
either a delta or a final done event carrying the token count and the persona.

### Every endpoint as a copy-paste sheet

The service prints the whole scripted sequence itself: eighteen numbered blocks, one complete
curl command per line, already addressed to the host you ask it from. Block 15 runs all sixteen
seeded pipelines, one command each.

    curl -s http://localhost:8080/api/help
    curl -s "http://localhost:8080/api/help?core=news&query=risk"     # your own core and topic
    curl -s http://localhost:8080/api/help > endpoints.sh && bash endpoints.sh

The order is the order scripts/verify.sh uses, so the sheet also runs top to bottom as a shell
script; the last line, which deletes the core, is marked destructive.

## Endpoints

| Method | Path | Body | Returns |
| --- | --- | --- | --- |
| GET | /api/help | optional core and query | every scripted call as one copy-paste curl command |
| GET | /api/health | - | ollama and elasticsearch reachability, core count, persona count |
| GET | /api/models | - | the model ids the host serves |
| GET | /api/personas | - | id, name, directive and source of every imported persona |
| GET | /api/personas/{id} | - | one persona by id or name, 404 when unknown |
| POST | /api/personas | name, instructions, optional description, tone, category, icon, expertise_areas, tags | the stored persona, with the directive built from it |
| POST | /api/personas/import | optional path (classpath: or absolute) | total, created, skipped, log, and every persona written to knowledge_personas with a vector from its expertise areas and tags |
| DELETE | /api/personas/{id} | - | the id that was removed |
| POST | /api/personas/route | prompt, optional model | the persona id that should answer, chosen by vector similarity to the persona index, why, the two runners-up, the answer itself, model, timeMs |
| POST | /api/solution | task, optional style, top and model | the task, its enhancement, expertise_areas ranked across the registry, the personas behind them, the solution, and every step of the run with its own time |
| POST | /api/chat | prompt or messages, optional model, optional persona | answer, model, persona, timeMs |
| POST | /api/chat/stream | prompt or messages, optional persona | SSE frames: delta, then done with tokens and persona |
| POST | /api/text/transform | text, mode (correct, translate, improve, variation), optional target, tone, count, model | the transformed text, alternatives, notes, model, timeMs |
| GET | /api/text/modes | - | the four modes, what each does, and whether it needs a target language |
| POST | /api/prompt/enhance | prompt, optional style (balanced, concise, detailed, technical, creative), audience, model | the rewritten prompt, what was added, style, model, timeMs |
| GET | /api/prompt/styles | - | the five rewrite styles and what each one changes |
| POST | /api/search | query, mode, k, cores, tags | hits, total, tookMs, scopeNote |
| POST | /api/search/tags | cores | tag and count pairs |
| POST | /api/search/summary | query, hits, optional limit and model | summary, model, results, tookMs |
| POST | /api/search/keywords | query, known, hits, optional limit and model | keywords (term, why), model |
| GET | /api/cores | - | index, label, documents, hasVectors, dims |
| GET | /api/cores/{name}/mapping | - | the vector field, or 404 |
| POST | /api/cores/{name}/mapping | - | adds the vector field, reports the accepted form |
| DELETE | /api/cores/{name} | - | deletes the core index |
| POST | /api/ingest | queries, coreName, expandQueries, embed, resultLimit, skipSingleTag | log lines, indexed, failed, vectors |
| POST | /api/ingest/file | multipart file, optional index, mode, array, include, exclude, flatten, idField, idMode, mapping, recreate, append, dryRun | importId, index, documents, indexed, failed, mapping, settings, samples, warnings, failures, provenance, log |
| POST | /api/ingest/http | url, plus every file ingest option; stream=false for one JSON object | SSE frames (fetch, download, read, done with the import result) or the result with source, url, filename, contentType and bytes |
| GET | /api/ingest/imports | optional limit | imports, count |
| GET | /api/ingest/log | optional limit | index, count, log: every successful ingest with its request and its summary |
| POST | /api/ingest/s3 | profile, prefix, keys, limit, plus every file ingest option; stream=false for one JSON object | SSE frames (profile, fetch, indexed, done) or the totals: profile, tenant, objects, documents, indexed, failed, indices, results, errors, log |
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
      -d '{"prompt":"write about our new pricing","style":"detailed","audience":"the sales team"}'

    curl -s -X POST http://localhost:8080/api/prompt/enhance \
      -H "Content-Type: application/json" \
      -d '{"prompt":"summarise the incident report","style":"concise"}'

The styles are balanced (the default), concise, detailed, technical and creative. A blank
prompt, or a style that does not exist, is refused with 400 and the list of the five, so a
client never receives a silent no-op; a local model that answers in prose instead of JSON still
produces a result, because the answer itself is the rewrite then.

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
      -d '{"prompt":"what are the risks of shipping on friday?"}'

    # the same prompt again, in the voice the id names
    curl -s -X POST http://localhost:8080/api/chat \
      -H "Content-Type: application/json" \
      -d '{"prompt":"what are the risks of shipping on friday?","persona":"magician"}'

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
task, its enhancement, expertise_areas, the personas behind them and the solution) and the trace
of the run, every step with its own output and time.

    curl -s -X POST http://localhost:8080/api/solution \
      -H "Content-Type: application/json" \
      -d '{"task":"our checkout conversion dropped 12% after the redesign","style":"detailed","top":5}'

| Body field | Default | What it does |
| --- | --- | --- |
| task | required | the task to solve; a blank one is refused with 400 |
| style | balanced | the enhancement style: balanced, concise, detailed, technical or creative |
| top | 5 | how many expertise areas to rank, capped at 20 |
| model | the configured chat model | the model every step of the run uses |

expertise_areas come back best first, each with the score the model gave it, the personas that
cover it and a one-line why. When the model answers in prose instead of JSON, the words the task
shares with each area decide the order, so a local model still returns a usable ranking. The
personas behind the areas are scored by the areas they cover and the three best are returned;
the solution step carries persona "auto", which the runner resolves to the top-ranked persona of
the expertise step, so the answer is written in the voice that fits the task.

The route is the same document shape a stored pipeline has, and its three steps are published by
/api/pipeline/components as solution.enhance, solution.expertise and solution.answer, so the same
route can be rebuilt and run through /api/pipeline step for step.

## Sample data

The project ships three files in sample-data, and scripts/import-samples.sh loads all of them:

| File | Loaded by | Becomes |
| --- | --- | --- |
| sample-data/documents.ndjson | POST /api/samples/import | 24 source documents, one per line, across oceanography, malware, strategy and risk |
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

The default QUERY in scripts/verify.sh is "cleaning oceans from plastic pollution", which the sample set covers, so the pipelines
after the import have documents to find. Ingestion reads every index except the app's own, so a
sample index left in place keeps feeding the cores; point your own indices at real content and
leave these out when you move past the samples.

## Personas

A persona is a named directive that leads the message list of a chat turn. Its instructions
element is sent as the system message, exactly as it was imported; a persona that carries no
instructions is described from its name, description, tone and expertise instead. The pom
declares sample-data as a resource, so every file in it lands inside the jar.

The registry starts from sample-data/personas-export.json: 415 personas imported at startup
(PERSONA_AUTO_IMPORT, on by default), which is why the first route or chat body can already name
one. Point PERSONA_SAMPLE_FILE at your own export to load that instead, or turn auto-import off
and drive the registry through the endpoints. verify.sh imports that same export, so the ids it
names are always there: magician for a complete answer, angel for a streamed one. The registry is
in memory, so the startup import is what fills it after every restart.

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
    curl -s http://localhost:8080/api/personas/magician

    # chat as one of them: the id, or the display name, goes in the body
    curl -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
      -d '{"prompt":"Give me the next action.","persona":"magician"}'

    curl -sN -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
      -d '{"prompt":"Give me the next action.","persona":"angel"}'

    # or define one inline, without a file
    curl -s -X POST http://localhost:8080/api/personas -H "Content-Type: application/json" \
      -d '{"name":"Reviewer","instructions":"List the three weakest points of the proposal.","tone":"Blunt"}'

    # a body that names no persona falls back to PERSONA_DEFAULT, so the whole service can run
    # in one voice:  PERSONA_DEFAULT=magician java -jar target/tactical-core-0.1.0.jar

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
a JSON body with no array at all answers 400 instead of being indexed whole. A body counts as
JSON only when it opens with { or [ and holds one value, so a CSV whose first cell is quoted or
numeric is never mistaken for JSON. JSONL and CSV are read as records too; anything else is
split into documents by mode (auto, blocks, lines, file). The inferred types are chosen for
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

The answer is a stream of SSE frames, so a slow host is visible instead of looking like a hang:

    curl -sN -X POST "$BASE/api/ingest/http?url=https://example.com/data.json&index=orders&idField=id"

    data: {"phase":"fetch","url":"https://example.com/data.json","filename":"data.json","contentType":"application/json","status":200}
    data: {"phase":"download","bytes":524288}
    data: {"phase":"read","filename":"data.json","bytes":1048576}
    data: {"done":true,"importId":"imp_4f2a9c1b","index":"orders","documents":2,"indexed":2,"source":"http"}

Add stream=false for the one JSON object instead, which is what a script wants:

    curl -s -X POST "$BASE/api/ingest/http?url=https://example.com/data.json&dryRun=true&stream=false"

Every option of /api/ingest/file works here unchanged - index, mode, array, include, exclude,
flatten, idField, idMode, mapping, recreate, append, dryRun, embed and densevector - and each one
is read from the query string or from a JSON body, so a long request can be posted as one object:

    curl -s -X POST "$BASE/api/ingest/http?stream=false" -H "Content-Type: application/json" -d '{"url":"https://example.com/export.json","array":"payload.items","include":"sku,title","idField":"sku"}'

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

    # everything under the default profile prefix, streamed
    curl -sN -X POST "http://localhost:8080/api/ingest/s3"

    # one named object from a named profile, as one JSON object
    curl -s -X POST "http://localhost:8080/api/ingest/s3?stream=false&profile=acme&keys=exports/orders.json&idField=id"

    # a prefix instead of keys, shaped and embedded like any other import
    curl -s -X POST "http://localhost:8080/api/ingest/s3?stream=false&profile=acme&prefix=exports/&embed=name,summary&limit=20"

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

    # 24 NDJSON documents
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

Sixteen pipelines are seeded: six that cover the main routes, and ten more for testing every shape
the runner executes. Every start adds the ones that are missing, and POST /api/pipeline/seed
writes them on demand:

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
| rag | limit, persona, model | a cited answer over the hits of the search before it |
| llm | prompt, json, model, persona | one completion; json asks the host for a JSON object |

A step may also carry model and persona, which override the ones the run was called with, and an
id, which is how the result JSON reports it. Every definition is validated before it is stored: a
known type, a real search mode, a prompt on an llm step, and a search ahead of any rag step.

### Placeholders

An llm prompt, or a tag on a search step, may carry four placeholders, filled from what the earlier
steps produced: {{query}} is the query the run was called with, {{hits}} the hits of the last search
as numbered lines, {{tags}} the last tag counts as tag (count), and {{input}} the text of the last
step.

### One run of each of the sixteen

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

The run body is the query alone; model and persona are optional, and a step that carries its own
wins over the one the run was given. The same sixteen commands are block 15 of /api/help, so a
sheet taken from the service always matches this list:

    # hybrid-cited-answer - hybrid search, then a cited answer: the shortest useful run
    curl -s -X POST http://localhost:8080/api/pipeline/hybrid-cited-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # bm25-brief - keyword search, then a written brief over the six hits
    curl -s -X POST http://localhost:8080/api/pipeline/bm25-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # semantic-keywords - vector search, then five terms to try next, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/semantic-keywords/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # tag-drilldown - the query used as a tag path, then a cited answer from inside it
    curl -s -X POST http://localhost:8080/api/pipeline/tag-drilldown/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # tag-landscape - tag counts and hits, then the themes and the gap they leave
    curl -s -X POST http://localhost:8080/api/pipeline/tag-landscape/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # full-spectrum - BM25 then hybrid, then one cited answer over both
    curl -s -X POST http://localhost:8080/api/pipeline/full-spectrum/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # tags-only - tag counts alone: no search, no model call, the cheapest smoke test
    curl -s -X POST http://localhost:8080/api/pipeline/tags-only/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # retrieval-only - BM25 and kNN side by side, no completion
    curl -s -X POST http://localhost:8080/api/pipeline/retrieval-only/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # wide-cited-answer - a 25 hit hybrid net, answered from the twelve best sources
    curl -s -X POST http://localhost:8080/api/pipeline/wide-cited-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # single-hit-brief - one kNN hit, three sentences: the smallest model call worth making
    curl -s -X POST http://localhost:8080/api/pipeline/single-hit-brief/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # tag-scoped-answer - tag counts, tag scoped kNN, then a cited answer
    curl -s -X POST http://localhost:8080/api/pipeline/tag-scoped-answer/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # comparison-table - where the sources agree and differ, as a JSON table
    curl -s -X POST http://localhost:8080/api/pipeline/comparison-table/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # evidence-json - each claim with the hit number it came from, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/evidence-json/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # executive-summary - three sentences of findings, then one next action
    curl -s -X POST http://localhost:8080/api/pipeline/executive-summary/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # question-set - five questions these sources can already answer, as JSON
    curl -s -X POST http://localhost:8080/api/pipeline/question-set/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'
    
    # full-audit - BM25, kNN, hybrid and a cited answer in one four step run
    curl -s -X POST http://localhost:8080/api/pipeline/full-audit/run \
      -H "Content-Type: application/json" \
      -d '{"query":"cleaning oceans from plastic pollution"}'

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
      -H "Content-Type: application/json" -d '{"query":"cleaning oceans from plastic pollution"}'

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
      "query": "cleaning oceans from plastic pollution",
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
      -d '{"queries":["cleaning oceans from plastic pollution"],"coreName":"verify","embed":true}'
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
      -d '{"query":"cleaning oceans from plastic pollution","mode":"hybrid","k":5,"persona":"magician"}'

    curl -s http://localhost:8080/api/reports/overview

A core exports as NDJSON (every field, the vector left out) or CSV (the columns a spreadsheet
reads), limited by ?limit= and capped at 10000 documents:

    curl -s "http://localhost:8080/api/export/cores/verify?format=ndjson&limit=100" > core.ndjson
    curl -s "http://localhost:8080/api/export/cores/verify?format=csv&limit=100" > core.csv

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| "Unknown persona 'x'" | nothing was imported in this run, or the id is wrong | POST /api/personas/import, then check the ids with GET /api/personas |
| Persona import reports created 0 | every entry lacked a name, or the file was empty | check the shape: an array of personas, or hits with the persona under _source |
| "No core in scope has a vector field" | the core was ingested with embed false, or its mapping predates embeddings | POST /api/cores/{name}/mapping adds the field, then re-ingest |
| "Query vector is 768d but the cores store 384d" | the embedding model changed | delete the core and ingest it again with the current model |
| Empty kNN result with documents present | vectors were never stored | re-ingest with embed true, then check hasVectors in /api/cores |
| "The model host returned no vector" | the embedding model is not pulled | ollama pull nomic-embed-text |
| 502 naming the Elasticsearch URL | the cluster is unreachable, or it is secured and ES_USERNAME / ES_PASSWORD are empty | check ES_URL and the credentials |
| Ingest returns 404 | no source indices exist yet | load documents into Elasticsearch, or run scripts/import-samples.sh |
| "Text fields are not optimised for aggregations" | the tags field was auto-mapped as text | the tags aggregation retries on tags.keyword automatically; a core built by an old version may need a reindex |
| 413 on a file upload | the file is above the multipart limit | raise spring.servlet.multipart.max-file-size in application.yml |
| S3 import answers 404 "No objects" | the prefix matched nothing, or the bucket is empty | name the objects with keys=, or check prefix and bucket in GET /api/ingest/s3/profiles |
| S3 import answers 502 | the host refused the request, or the credentials or region are wrong | read the reason in the answer: SignatureDoesNotMatch means the secret, NoSuchBucket the bucket name, a timeout the endpoint |
| S3 import answers 409 "No S3 profile" | tactical.s3.profiles is empty | add a profile in application.yml, or POST one to /api/ingest/s3/profiles |
| A CSV is refused as "no array in the posted JSON" | the body opens like JSON, or the reader predates this version | the reader only treats a body as JSON when it opens with { or [ and holds one value |

## Works for me :)

Cold machine to a fully checked installation, four lines. Paste them one after another in the
project root; only the last one takes a while.

    # 1  free the port, then build the jar and start it in the background
    killall -9 java
    mvn -q clean package -DskipTests && nohup java -jar target/tactical-core-0.1.0.jar > tactical.log 2>&1 &

    # 2  wait for the port instead of guessing a sleep: health answers when it is ready
    until curl -sf http://localhost:8080/api/health > /dev/null; do sleep 1; done

    # 3  personas, then the sample documents, then every pipeline twice: PASS or FAIL, then the
    #    same calls printed in full. Each one needs the step before it, so they run chained.
    bash scripts/import-personas.sh && bash scripts/import-samples.sh && bash scripts/verify.sh && bash scripts/test.sh

Three things are worth knowing while it runs:

- **tactical.log is the place to look if it never comes up.** A run that stops early is almost
  always ollama not serving, no cluster answering on 9200, or a build that failed and left no jar
  to start; all three are in that file.
- **-DskipTests skips the Maven tests, not the pipelines.** scripts/verify.sh and scripts/test.sh
  are the real check, and they run against the live service.
- **The order matters.** Personas and samples come before verify, because the ingest and search
  pipelines have nothing to find on an empty cluster, and verify and test run one after the other
  because both build the same core.

VERIFY_QUERY picks the topic the checks search for, so the same sequence works on your own data:

    VERIFY_QUERY="risk" bash scripts/verify.sh
    TEST_QUERY="risk" TEST_TIMEOUT=300 bash scripts/test.sh

To watch the service in the foreground instead, replace line 1 with mvn spring-boot:run, wait for
the "Started TacticalCoreApplication" line, and run line 3 in a second terminal. Stop the service
with killall java, or kill the pid nohup printed in tactical.log.
