#!/usr/bin/env bash
# A self-signed pair for a local run, so the HTTPS listener in the nginx template has something
# to serve. A real deployment mounts a Let's Encrypt pair in the same place instead.
#
#   scripts/make-certs.sh                 # CN=localhost, also valid for 127.0.0.1
#   scripts/make-certs.sh ollama.example.com
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
# The folder docker/docker-compose.yml mounts into nginx at /etc/nginx/certs
OUT="$HERE/docker/nginx/certs"
NAME="${1:-localhost}"

mkdir -p "$OUT"
openssl req -x509 -nodes -newkey rsa:2048 -days 365 \
  -keyout "$OUT/privkey.pem" -out "$OUT/fullchain.pem" \
  -subj "/CN=$NAME" -addext "subjectAltName=DNS:$NAME,IP:127.0.0.1"

echo "Wrote $OUT/fullchain.pem and $OUT/privkey.pem for $NAME"
echo "localhost needs no /etc/hosts entry; another name does."
