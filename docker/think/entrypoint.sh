#!/bin/sh
# The container's entrypoint: install the project's dependencies into the mounted /app when its
# package.json changed, then hand over to whatever it was started with - sleep infinity for the
# think container, node think-http.mjs for the wrapper.
#
# Installing here rather than at build time is what lets the program live on the host: the image
# carries the runner, the project carries the code, and the dependencies sit in a named volume so
# only a changed package.json pays for them.
set -eu

cd /app

if [ ! -f package.json ]; then
  echo "No package.json in /app." >&2
  echo "The project folder docker/think is mounted here, and it carries the CLI: package.json," >&2
  echo "tsconfig.json, prompts.json and src/thinking.ts." >&2
  exit 1
fi

STAMP=/app/node_modules/.think-installed
WANT="$(md5sum package.json | cut -d' ' -f1)"
HAVE="$(cat "$STAMP" 2>/dev/null || true)"

if [ "$WANT" != "$HAVE" ]; then
  echo "installing dependencies: npm install (first start, or package.json changed)"
  npm install --no-audit --no-fund --no-package-lock
  echo "$WANT" > "$STAMP"
fi

if [ ! -f src/thinking.ts ]; then
  echo "warning: src/thinking.ts is not in the mounted project yet; think will refuse to run" >&2
  # The one mistake the layout invites: the program dropped next to the Dockerfile
  if [ -f thinking.ts ]; then
    echo "warning: thinking.ts sits next to the Dockerfile; it belongs in src/ - move it to src/thinking.ts" >&2
  fi
fi

exec "$@"
