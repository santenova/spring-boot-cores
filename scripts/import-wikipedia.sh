#!/usr/bin/env bash
# Imports every source file of sample-data/wikipedia into one index, in order. Each file is appended
# to the same core, so a dump split into many parts ends up searchable as a whole and any other
# export dropped into the folder is imported the same way. A chunk that wraps its articles in a
# content element is read as those articles: the importer lifts the content object into the document
# instead of storing the wrapper around it.
#
#   scripts/import-wikipedia.sh                              # http://localhost:8080, index articles
#   scripts/import-wikipedia.sh http://host:8080 my_index    # a named host and index
#   WIKI_DIR=~/dumps scripts/import-wikipedia.sh             # another folder of source files
set -eu

BASE="${1:-http://localhost:8080}"
INDEX="${2:-articles}"
DIR="${WIKI_DIR:-sample-data/wikipedia}"

# Every file of the folder, in name order. The folder note and archives are skipped: the importer
# reads json, ndjson, csv and plain text, so a zip or a bz2 dump has to be unpacked first.
shopt -s nullglob
files=()
for candidate in "$DIR"/*; do
  [ -f "$candidate" ] || continue
  case "$(basename "$candidate")" in
    README*|readme*|*.zip|*.gz|*.bz2|*.7z|*.tar|*.tgz) continue ;;
  esac
  files+=("$candidate")
done
if [ ${#files[@]} -eq 0 ]; then
  printf 'No source files in %s\n' "$DIR" >&2
  exit 1
fi

printf 'Importing %d file(s) from %s into %s\n' "${#files[@]}" "$DIR" "$INDEX"
for file in "${files[@]}"; do
  printf -- '--- %s -> %s\n' "$(basename "$file")" "$INDEX"
  curl -sS -X POST "$BASE/api/ingest/file?index=$INDEX&idField=identifier&append=true" \
    -F "file=@$file"
  printf '\n'
done
