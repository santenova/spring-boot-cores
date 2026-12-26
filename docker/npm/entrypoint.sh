#!/bin/sh
# The CLI takes its arguments on the command line, so this wrapper only decides which file to run
# with tsx: the TypeScript source when the clone carries it, the compiled build otherwise, at the
# repository root or under app/ - a fork may nest the project either way. Neither path is assumed.
set -eu

ENTRY=""
for candidate in \
  src/index.ts app/src/index.ts \
  search.ts app/search.ts \
  build/index.js app/build/index.js \
  dist/index.js app/dist/index.js; do
  if [ -f "$candidate" ]; then
    ENTRY="$candidate"
    break
  fi
done

if [ -z "$ENTRY" ]; then
  echo "No entry point in /app: expected src/index.ts, app/src/index.ts, build/index.js or" >&2
  echo "dist/index.js, at the root or under app/. The clone at ES_CLI_REPO may not be the" >&2
  echo "repository this image expects." >&2
  exit 1
fi

# The package the entry belongs to: the nearest package.json above it, so tsx resolves the clone's
# own dependencies and its tsconfig instead of the image's working directory. At the root there is
# none to find, and the entry runs from /app as it is.
DIR="$(dirname "$ENTRY")"
PKG=""
while [ "$DIR" != "." ] && [ "$DIR" != "/" ]; do
  if [ -f "$DIR/package.json" ]; then
    PKG="$DIR"
    break
  fi
  DIR="$(dirname "$DIR")"
done
if [ -n "$PKG" ]; then
  ENTRY="${ENTRY#$PKG/}"
  cd "$PKG"
fi

if [ "$#" -eq 0 ]; then
  cat >&2 <<'EOF'
es-cli: run it with the CLI's own arguments, for example

  docker compose -f docker/docker-compose.yml exec es-cli es-cli -i _all --list-fields
  docker compose -f docker/docker-compose.yml exec es-cli es-cli -i _all -q "ocean" --dry-run

or open a shell in the container and run it from there:

  docker compose -f docker/docker-compose.yml exec -it es-cli sh

scripts/es-cli.sh does the same from the project root, with the flags already in place.
EOF
  set -- --help
fi

exec npx tsx "$ENTRY" "$@"
