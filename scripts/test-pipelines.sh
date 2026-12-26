#!/usr/bin/env bash
# The seeded sample pipelines, and nothing else: no ingest, no personas, no fixtures. This
# script answers one question - does the pipeline layer run every shape it publishes - so it can
# be pointed at a service whose documents and core are already in place.
#
#   scripts/test-pipelines.sh                           # http://localhost:8080
#   scripts/test-pipelines.sh http://host:8080
#   PIPELINE_QUERY="risk" scripts/test-pipelines.sh
#   PIPELINE_TIMEOUT=300 scripts/test-pipelines.sh      # per-run limit, 180s by default
#
# A pipeline passes when its run answers 200 with "ok":true and a steps array. tags-only and
# retrieval-only make no completion call and embedding-benchmark calls only the embedding host, so
# those three pass on a service without a chat model; the other fifteen need one. The exit code is
# the number of failed pipelines, so it is 0 only when all of them pass.
set -uo pipefail

BASE="${1:-http://localhost:8080}"
QUERY="${PIPELINE_QUERY:-microplastics in marine food webs and marine conservation}"
TIMEOUT="${PIPELINE_TIMEOUT:-180}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Every run is bounded, so a pipeline that hangs fails on its own instead of holding the sheet open
curl() { command curl -sS --max-time "$TIMEOUT" "$@"; }

# The thirty samples, in the order /api/help prints them
PIPELINES=(
  hybrid-cited-answer   # hybrid search, then a cited answer: the shortest useful run
  bm25-brief            # keyword search, then a written brief over the six hits
  semantic-keywords     # vector search, then five terms to try next, as JSON
  tag-drilldown         # the query used as a tag path, then a cited answer from inside it
  tag-landscape         # tag counts and hits, then the themes and the gap they leave
  full-spectrum         # BM25 then hybrid, then one cited answer over both
  tags-only             # tag counts alone: no search, no model call, the cheapest smoke test
  retrieval-only        # BM25 and kNN side by side, no completion
  wide-cited-answer     # a 25 hit hybrid net, answered from the twelve best sources
  single-hit-brief      # one kNN hit, three sentences: the smallest model call worth making
  tag-scoped-answer     # tag counts, tag scoped kNN, then a cited answer
  comparison-table      # where the sources agree and differ, as a JSON table
  evidence-json         # each claim with the hit number it came from, as JSON
  executive-summary     # three sentences of findings, then one next action
  question-set          # five questions these sources can already answer, as JSON
  full-audit            # BM25, kNN, hybrid and a cited answer in one four step run
  embedding-benchmark   # every embedding model of the LLM endpoint index timed: the fastest first
  ollama-speed-test     # the Ollama endpoints of the index pinged and scored against their real call times, with the model list each serves
  embed-then-ingest     # the fastest embedding model activated, then two cores built from topics
  reranked-cited-answer # a 20 hit hybrid net, reordered on the query terms, answered from the best eight
  reranked-brief        # a 25 hit keyword net, reordered, then a brief over the six best
  rerank-only           # one wide search and the reorder alone: no model call, no embedding
  deep-audit            # BM25, kNN, hybrid, the reranker, then a cited answer: five steps
  enhanced-brief        # the query sharpened into a brief, a hybrid search, then the answer
  expertise-panel       # the query sharpened, the expertise ranked, then a critique in that voice
  tag-questions         # tag counts, a search inside the tag path, then five questions, as JSON
  risk-register         # every risk with a severity, its evidence and a mitigation, as JSON
  timeline-brief        # the events the hits carry, as one timeline, oldest first
  gap-analysis          # tag counts and hits, then what the corpus never covers
  reranked-digest       # tag counts, a wide net, the reranker, then a one page digest
  next-actions          # a cited answer, then the five actions it implies, as JSON
)

pass=0
fail=0
FAILED=""

summary() { # summary <file> - the run's own duration, read without a JSON tool
  local ms
  ms=$(sed -n 's/.*"tookMs":\([0-9]*\).*/\1/p' "$1" 2>/dev/null | head -1)
  printf '%s ms' "${ms:-?}"
}

run() { # run <id>
  local id="$1" file="$TMP/$1.out" code
  code=$(curl -o "$file" -w '%{http_code}' -X POST "$BASE/api/pipeline/$id/run" \
    -H 'Content-Type: application/json' -d "{\"query\":\"$QUERY\"}")
  if [ "$code" = "200" ] && grep -q '"ok":true' "$file" 2>/dev/null \
     && grep -q '"steps"' "$file" 2>/dev/null; then
    pass=$((pass + 1))
    printf '  PASS  %-22s %s\n' "$id" "$(summary "$file")"
  else
    fail=$((fail + 1))
    FAILED="$FAILED $id"
    printf '  FAIL  %-22s HTTP %s\n' "$id" "$code"
    sed -n '1,6p' "$file" 2>/dev/null | sed 's/^/          /'
  fi
}

printf '\nSample pipelines on %s\n' "$BASE"
printf 'Query: %s\n' "$QUERY"

# The service has to answer at all before a pipeline can be judged
health=$(curl -o "$TMP/health.out" -w '%{http_code}' "$BASE/api/health" 2>/dev/null)
health="${health:-000}"
if [ "$health" != "200" ]; then
  printf '\n  STOP  no answer on %s/api/health (HTTP %s)\n' "$BASE" "$health"
  printf '        start the service first: java -jar target/tactical-core-0.1.0.jar\n'
  exit 1
fi

# The samples are seeded at startup; this writes only the ones that are missing, so a pipeline
# that was edited stays edited
seed=$(curl -o "$TMP/seed.out" -w '%{http_code}' -X POST "$BASE/api/pipeline/seed" \
  -H 'Content-Type: application/json' -d '{}')
if [ "$seed" = "200" ]; then
  printf 'Seed: the thirty samples are in place\n'
else
  printf 'Seed: HTTP %s - the stored pipelines are used as they are\n' "$seed"
fi

for id in "${PIPELINES[@]}"; do
  run "$id"
done

total=$((pass + fail))
printf '\n%d of %d sample pipelines passed\n' "$pass" "$total"

if [ "$fail" -gt 0 ]; then
  printf 'Failed:%s\n' "$FAILED"
  printf '\nA run that answers ok:false carries the reason in its failing step, so read one on its own:\n'
  printf '  curl -s -X POST %s/api/pipeline/<id>/run -H "Content-Type: application/json" -d %s\n' \
    "$BASE" "'{\"query\":\"$QUERY\"}'"
  printf '\nThe two that need no model - tags-only and retrieval-only - pass on a service without Ollama.\n'
fi

exit "$fail"
