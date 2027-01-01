# The schema-aware Elasticsearch CLI, as an image of its own.
#
# It is the repository itself, cloned at build time and run with npx tsx - the command the project's
# own README documents - so nothing of it is copied into this project and a new commit upstream is a
# rebuild, not a patch. Node 22 satisfies the engines field, which asks for 20 or newer.

# Built in two stages so the image that runs carries only what a run needs: the checkout and its
# dependencies come from the builder, and git, the npm cache and the clone's history stay there.
FROM node:22-alpine AS build

# git is needed for the clone and for nothing else, which is why it is not in the second stage
RUN apk add --no-cache git

# The repository and the revision to build. Both are build args, so a fork or a pinned tag is one
# line in docker-compose.yml rather than an edit here.
ARG ES_CLI_REPO=https://github.com/santenova/schema-aware-elasticsearch-cli.git
ARG ES_CLI_REF=main

WORKDIR /app
RUN git clone --depth 1 --branch "${ES_CLI_REF}" "${ES_CLI_REPO}" . \
 && rm -rf .git

# tsx and typescript are devDependencies, and they are the runner, so nothing is omitted here.
# The dependencies are installed where the clone keeps its package.json: at the root, and under app/
# as well when a fork nests the project there. npm ci when a lockfile came with it, install otherwise.
# The cache is dropped in the same layer, so the megabytes npm just downloaded are not carried into
# the image the container runs.
RUN if [ -f package.json ]; then \
      if [ -f package-lock.json ]; then npm ci --no-audit --no-fund; else npm install --no-audit --no-fund; fi; \
    fi \
 && if [ -f app/package.json ]; then \
      cd app && if [ -f package-lock.json ]; then npm ci --no-audit --no-fund; else npm install --no-audit --no-fund; fi; \
    fi \
 && npm cache clean --force

# The runtime stage: node and the two things an exec into the container needs. bash, because the
# scripts of this project are bash and an interactive session should behave like the host's shell -
# docker compose exec es-cli bash, then the same commands as on this machine. ca-certificates so a
# TLS cluster (or a fork that calls one) verifies without an extra install.
FROM node:22-alpine

RUN apk add --no-cache bash ca-certificates

COPY --from=build /app /app

# The checkout's own directory: the entrypoint looks for the CLI's file by a relative path, so this
# is where a run has to start
WORKDIR /app

COPY entrypoint.sh /usr/local/bin/es-cli
RUN chmod +x /usr/local/bin/es-cli

# The cluster of the compose stack. Override it per run with -e ES_URL=... when querying another.
ENV ES_URL=http://elasticsearch:9200

# The image is started by compose as a container that stays up, and this wrapper is what runs the CLI
# inside it: docker compose exec es-cli es-cli -i _all --list-fields. Its exit code is the result.
ENTRYPOINT ["/usr/local/bin/es-cli"]
