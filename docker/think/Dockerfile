# The thinking CLI, as an image of its own: node, tsx and typescript - and none of the program.
#
# The project is mounted at /app by the compose file rather than copied here, which is the one thing
# the es-cli image cannot do: it clones its repository at build time, so a change upstream is a
# rebuild, while here a change to thinking.ts, its package.json or its prompt file is live at the
# next exec. What the image does carry is the runner (tsx, the command the project's own scripts
# use) and the two entry points of the container.

FROM node:22-alpine

# bash and ca-certificates first: the entrypoint and every script of this project are bash, an exec
# into the container should behave like the host's shell (docker compose exec think bash), and the
# model host or cluster a run names may well be behind TLS.
RUN apk add --no-cache bash ca-certificates

# tsx is the runner of the project's own npm scripts; installed here, a run never spends time
# resolving it. typescript comes with it so a --help or a type check inside the container works.
# The cache is dropped in the same layer, which keeps the global install to what it actually uses.
RUN npm install -g --no-audit --no-fund tsx@4 typescript@5 \
 && npm cache clean --force

WORKDIR /app

# think runs the CLI with the project mounted; think-entrypoint.sh installs the dependencies once
# and then hands over to the command the container was started with; think-http.mjs is the same run
# behind an HTTP endpoint, which is what the API's custom tool registry can call.
COPY entrypoint.sh /usr/local/bin/think-entrypoint.sh
COPY think /usr/local/bin/think
COPY server.mjs /usr/local/bin/think-http.mjs
RUN chmod +x /usr/local/bin/think-entrypoint.sh /usr/local/bin/think

# The services of this stack, by compose name - inside a container localhost is that container, so
# localhost here would mean this container and never the daemon serving the app. The Ollama address
# is therefore this machine's daemon at host.docker.internal, which extra_hosts maps on Linux too;
# the stack's own Ollama has no host port and stays a fallback, named explicitly when a run wants it
# (THINK_OLLAMA_URL=http://ollama:11434, or -o on the run itself).
ENV ES_URL=http://elasticsearch:9200 \
    OLLAMA_URL=http://host.docker.internal:11434 \
    THINK_FILE=/app/prompts.json \
    THINK_HTTP_PORT=8091 \
    THINK_TIMEOUT_MS=900000 \
    THINK_MAX_OUTPUT=20000

# The HTTP wrapper's port. A run of a whole prompt file is long, so the default timeout is fifteen
# minutes rather than the es-cli wrapper's minute.
EXPOSE 8091

ENTRYPOINT ["/usr/local/bin/think-entrypoint.sh"]

# The container's work is being available: a run is an exec into it, so it sleeps. think-http
# overrides this with its own command.
CMD ["sleep", "infinity"]
