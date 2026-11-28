#!/usr/bin/env bash
# Imports every Wikipedia export chunk in sample-data/wikipedia into one index, in order. Each file
# is appended to the same core, so a dump split into many parts ends up searchable as a whole. A
# chunk that wraps its articles in a content element is read as those articles: the importer lifts
# the content object into the document instead of storing the wrapper around it.
#
#   scripts/import-wikipedia.sh                              # http://localhost:8080, index articles
#   scripts/import-wikipedia.sh http://host:8080 my_index    # a named host and index
#   WIKI_DIR=~/dumps scripts/import-wikipedia.sh             # another folder of chunks
set -eu

BASE="${1:-http://localhost:8080}"
INDEX="${2:-articles}"
DIR="${WIKI_DIR:-sample-data/wikipedia}"

shopt -s nullglob
files=("$DIR"/enwiki_namespace_0_0000*)
if [ ${#files[@]} -eq 0 ]; then
  printf 'No enwiki_namespace_0_0000* files in %s\n' "$DIR" >&2
  exit 1
fi

for file in "${files[@]}"; do
  # a chunk may be named with or without its extension, so the .json form is only added when needed
  [ -f "$file" ] || file="$file.json"
  printf -- '--- %s -> %s\n' "$(basename "$file")" "$INDEX"
  curl -sS -X POST "$BASE/api/ingest/file?index=$INDEX&idField=identifier&append=true" \
    -F "file=@$file"
  printf '\n'
done
