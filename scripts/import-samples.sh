#!/usr/bin/env bash
# Loads every file in sample-data into the cluster: the source documents, the quote corpus and
# the persona export. Core ingestion reads every index except the app's own, so after this run
# /api/ingest has something to widen a query over and a persona to chat with.
#
#   scripts/import-samples.sh                              # http://localhost:8080, default indexes
#   scripts/import-samples.sh http://host:8080 my_source   # a named source index for the documents
set -eu

BASE="${1:-http://localhost:8080}"
INDEX="${2:-knowledge_source_samples}"

post() {
  printf '%s\n' "--- $1"
  curl -sS -X POST "$BASE$2" -H 'Content-Type: application/json' -d "$3"
  printf '\n'
}

post "documents -> $INDEX" /api/samples/import "{\"index\":\"$INDEX\"}"
post "quotes -> knowledge_source_quotes" /api/samples/import-quotes '{}'
post "personas -> personas-export.json" /api/personas/import \
  '{"path":"classpath:sample-data/personas-export.json"}'
