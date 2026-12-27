#!/usr/bin/env bash
# The verification logic of verify.sh as plain curl pipelines: every endpoint called in the
# order it should answer, each response printed as it arrives, with the HTTP status above it -
# which is how a 202 job submit, a 400 refusal or a 404 is told apart from a 200.
#
#   scripts/test.sh                                  # http://localhost:8080, core "verify"
#   scripts/test.sh http://host:8080 mycore
#   TEST_QUERY="microplastics in marine food webs and marine conservation" scripts/test.sh
#   TEST_TIMEOUT=300 scripts/test.sh                 # per-request limit, in seconds
#
# verify.sh counts these calls and prints PASS or FAIL; this script is the pipeline itself, so
# a step can be read on its own, piped into jq, or copied out as a single curl command.
set -u

BASE="${1:-http://localhost:8080}"
CORE="${2:-verify}"
QUERY="${TEST_QUERY:-microplastics in marine food webs and marine conservation}"
BASE="${BASE%/}"
TIMEOUT="${TEST_TIMEOUT:-180}"
CORE_INDEX="knowledge_core_$CORE"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# With the session gateway on, every call below needs the Keycloak session a browser would have:
# scripts/session.sh logs in with the seeded test user and puts the header in AUTH, which the curl
# wrapper sends. With SESSION_ENABLED=false it is a no-op and AUTH stays empty.
AUTH=()

say() { printf '\n== %s ==\n' "$*"; }

# Every request is bounded, so a slow or dead endpoint ends its own step instead of the run.
curl() { command curl -sS --max-time "$TIMEOUT" "${AUTH[@]}" "$@"; }

# Pretty-prints a JSON response when jq is available, and leaves anything else untouched.
pretty() {
  local payload
  payload="$(cat)"
  if command -v jq >/dev/null 2>&1 && printf '%s' "$payload" | jq . >/dev/null 2>&1; then
    printf '%s' "$payload" | jq .
  else
    printf '%s\n' "$payload"
  fi
}

get() { # get <path>
  printf '\nGET %s\n' "$1"
  local code
  code=$(curl -o "$TMP/get.out" -w '%{http_code}' "$BASE$1")
  printf 'HTTP %s\n' "$code"
  pretty < "$TMP/get.out"
}

post() { # post <path> <json>
  printf '\nPOST %s %s\n' "$1" "$2"
  curl -sS -X POST "$BASE$1" -H 'Content-Type: application/json' -d "$2" | pretty
}

post_status() { # post_status <path> <json> - prints the status line too, then keeps the body
  printf '\nPOST %s %s\n' "$1" "$2"
  local code
  code=$(curl -sS -o "$TMP/body.json" -w '%{http_code}' -X POST "$BASE$1" \
    -H 'Content-Type: application/json' -d "$2")
  printf 'HTTP %s\n' "$code"
  pretty < "$TMP/body.json"
}

del() { # del <path>
  printf '\nDELETE %s\n' "$1"
  curl -sS -X DELETE "$BASE$1" | pretty
}

stream() { # stream <path> <json>
  printf '\nPOST %s %s\n' "$1" "$2"
  curl -sS -N -X POST "$BASE$1" -H 'Content-Type: application/json' -d "$2"
  printf '\n'
}

# The login first, so a stack whose gateway is on answers the calls below instead of refusing them.
if [ -f "$(dirname "$0")/session.sh" ]; then
  . "$(dirname "$0")/session.sh"
  session_login "$BASE" || exit 1
fi

say "1  Installation - the service, both dependencies, and the embedding benchmark"
get /
get /api/health
get /api/models
get "/api/llm/usage?limit=5"
get "/api/telemetry?limit=5"
post /api/llm/embeddings/benchmark '{"runs":1}'
post /api/llm/speed-test '{"ids":["ollama-host","ollama"],"runs":1}'

say "2  Personas - import the export, then define the Marine Biologist every call below names"
post /api/personas/import '{"path":"classpath:sample-data/personas-export.json"}'
get /api/personas
post /api/personas '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'
get /api/personas/marine-biologist
post /api/personas '{"name":"Reviewer","instructions":"List the three weakest points of the microplastic monitoring plan.","tone":"Blunt"}'
get /api/personas/reviewer
del /api/personas/reviewer

say "3  Chat - one complete answer, then a streamed one, each with and without a persona"
post /api/chat '{"prompt":"Name one species that ingests microplastics, in one word."}'
post /api/chat '{"prompt":"Name one species that ingests microplastics, in one word.","persona":"marine-biologist"}'
stream /api/chat/stream '{"prompt":"Summarise in one sentence how microplastics enter the marine food web."}'
stream /api/chat/stream '{"prompt":"Summarise in one sentence how microplastics enter the marine food web.","persona":"marine-biologist"}'

say "3b Text transforms - four modes, and the named pass inside each"
get /api/text/modes
post /api/text/transform '{"text":"their going too survey the reef tommorow","mode":"correct"}'
post /api/text/transform '{"text":"The microplastic survey covers twelve beaches in the marine protected area.","mode":"translate","target":"German"}'
post /api/text/transform '{"text":"Microplastic concentrations are highest inside the marine protected area.","mode":"variation","count":3,"tone":"formal"}'
post /api/text/transform '{"text":"The survey relies on manpower to cover the reef.","mode":"correct","focus":"bias"}'
post /api/text/transform '{"text":"Our survey covers twelve beaches.","mode":"improve","focus":"seo","keywords":"microplastics, marine conservation"}'
post_status /api/text/transform '{"text":"Hello","mode":"correct","focus":"nonsense"}'

say "3c Prompt enhancement - one rough prompt rewritten"
get /api/prompt/styles
post /api/prompt/enhance '{"prompt":"write about our microplastic monitoring programme","style":"detailed","audience":"the marine conservation board"}'
post /api/prompt/expand '{"prompt":"microplastics in the North Sea","audience":"the marine conservation board"}'
post_status /api/prompt/enhance '{"prompt":""}'

say "3d Persona routing - which imported persona should answer this prompt"
post /api/personas/route '{"prompt":"which marine species take up microplastics fastest?"}'
post_status /api/personas/route '{"prompt":""}'

say "3e Solution - the task sharpened, its expertise areas ranked, then the solution"
post /api/solution '{"task":"design a monitoring plan for microplastic concentrations inside a marine protected area","style":"detailed","top":5}'
post_status /api/solution '{"task":""}'

say "4  Cores - the list the UI shows"
get /api/cores

say "5  Ingest - expand, one search per term, tag, index (no vectors)"
post /api/ingest "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false}"
get "/api/cores/$CORE/mapping"
post "/api/cores/$CORE/mapping" '{}'

say "6  Search - BM25, kNN, hybrid, tag scoped, tag counts"
post /api/search "{\"query\":\"$QUERY\",\"mode\":\"text\",\"k\":5}"
post /api/search "{\"query\":\"$QUERY\",\"mode\":\"knn\",\"k\":5}"
post /api/search "{\"query\":\"$QUERY\",\"mode\":\"hybrid\",\"k\":5}"
post /api/search "{\"tags\":[\"$QUERY\"],\"k\":5,\"cores\":[\"$CORE_INDEX\"]}"
post /api/search/tags "{\"cores\":[\"$CORE_INDEX\"]}"

say "7  RAG - the hybrid hits resolved to their originals"
curl -sS -X POST "$BASE/api/search" -H 'Content-Type: application/json' \
  -d "{\"query\":\"$QUERY\",\"mode\":\"hybrid\",\"k\":5}" > "$TMP/hits.json"
if command -v jq >/dev/null 2>&1; then
  jq -c --arg q "$QUERY" '{query:$q, hits:.hits}' "$TMP/hits.json" > "$TMP/rag.json"
elif command -v python3 >/dev/null 2>&1; then
  python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); json.dump({"query":sys.argv[2],"hits":d.get("hits",[])}, open(sys.argv[3],"w"))' "$TMP/hits.json" "$QUERY" "$TMP/rag.json"
fi
if [ -s "$TMP/rag.json" ]; then
  printf '\nPOST /api/rag/synthesize with the hits of the hybrid search\n'
  curl -sS -X POST "$BASE/api/rag/synthesize" -H 'Content-Type: application/json' \
    -d @"$TMP/rag.json" | pretty
else
  printf '  SKIP - no jq or python3 to lift the hits array out of the search response\n'
fi

say "8  Ingest job - submitted as 202, listed, read by id, then cancelled"
post_status /api/ingest/jobs "{\"queries\":[\"$QUERY\"],\"coreName\":\"$CORE\",\"embed\":false}"
get /api/ingest/jobs
JOB=$(grep -o '"id":"[^"]*"' "$TMP/body.json" | head -1 | cut -d'"' -f4)
if [ -n "$JOB" ]; then
  get "/api/ingest/jobs/$JOB"
  del "/api/ingest/jobs/$JOB"
else
  printf '  SKIP - no job id in the submit response\n'
fi

say "9  Export and reporting - both formats, then the overview"
get "/api/export/cores/$CORE?format=ndjson&limit=5"
printf '\nGET /api/export/cores/%s?format=csv&limit=5\n' "$CORE"
curl -sS "$BASE/api/export/cores/$CORE?format=csv&limit=5" | head -5
get /api/reports/overview

say "10 File ingest - the dry run, then the array elements themselves"
printf '{"meta":{"source":"test"},"records":[{"sku":"A-1","title":"First","price":9.5},{"sku":"A-2","title":"Second","price":12}]}' > "$TMP/records.json"

printf '\nPOST /api/ingest/file?dryRun=true&array=records&idField=sku (multipart)\n'
curl -X POST "$BASE/api/ingest/file?dryRun=true&array=records&idField=sku" \
  -F "file=@$TMP/records.json" | pretty

printf '\nPOST /api/ingest/file?index=test_upload&array=records&idField=sku (multipart)\n'
curl -X POST "$BASE/api/ingest/file?index=test_upload&array=records&idField=sku" \
  -F "file=@$TMP/records.json" | pretty

get "/api/ingest/imports?limit=5"

say "11 Pipelines - list, components, one definition, run one, create, add a component, run, delete"
get /api/pipeline
get /api/pipeline/components
get /api/pipeline/hybrid-cited-answer
post /api/pipeline/embedding-benchmark/run "{\"query\":\"$QUERY\"}"
post /api/pipeline '{"name":"Test pipeline","steps":[{"id":"s1","type":"search","mode":"hybrid","k":3}]}'
post /api/pipeline/test-pipeline/steps '{"component":"llm.brief"}'
post /api/pipeline/test-pipeline/run "{\"query\":\"$QUERY\"}"
del /api/pipeline/test-pipeline

say "12 RAG chat - search, resolve and answer in one call, as a persona"
post /api/rag/chat "{\"query\":\"$QUERY\",\"mode\":\"hybrid\",\"k\":5,\"cores\":[\"$CORE_INDEX\"],\"persona\":\"marine-biologist\"}"

say "13 Cleanup - not run, it would drop the documents"
printf '  curl -X DELETE %s/api/cores/%s\n' "$BASE" "$CORE_INDEX"
printf '  curl -X DELETE %s/knowledge_file_test_upload\n' "$BASE"
