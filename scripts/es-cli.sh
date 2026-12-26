#!/usr/bin/env bash
# The schema-aware Elasticsearch CLI through the compose stack, so it queries the cluster the stack
# runs and needs nothing installed on the host: no Node, no tsx, no checkout.
#
#   scripts/es-cli.sh -i _all --list-fields
#   scripts/es-cli.sh -i _all -q "ocean" -F role=assistant --dry-run
#   scripts/es-cli.sh -i knowledge_core_verify -q microplastics -F min:year=2020 --overview
#   scripts/es-cli.sh -i _all -q "ocean" -n 200 --all
#
# Every argument is passed through unchanged, so the CLI's own --help is the reference:
# scripts/es-cli.sh --help
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$HERE"

# The container is started once and kept up, so each command is an exec into it - a fraction of a
# second - instead of a container of its own. For a shell inside it: docker compose exec -it es-cli sh
if ! docker compose --profile cli ps --status running --services es-cli | grep -qx es-cli; then
  docker compose --profile cli up -d es-cli >&2
fi

exec docker compose exec -T es-cli es-cli "$@"
