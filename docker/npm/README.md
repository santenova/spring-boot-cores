# The schema-aware Elasticsearch CLI

This folder holds the image that runs
[schema-aware-elasticsearch-cli](https://github.com/santenova/schema-aware-elasticsearch-cli) against
the cluster of the compose stack. The repository is cloned at build time and run with `npx tsx`, so
there is no copy of it here to keep in step.

The compose files live in `docker/`, one level up, so a plain `docker compose` call names the file.

```bash
# from the project root: started once, then every command is an exec into it
docker compose -f docker/docker-compose.yml --profile cli up -d es-cli
docker compose -f docker/docker-compose.yml exec es-cli es-cli -i _all --list-fields
scripts/es-cli.sh -i _all -q "ocean" --dry-run

# a terminal inside it, for a run of queries
docker compose -f docker/docker-compose.yml exec -it es-cli sh
```

The service sits behind the `cli` profile, so `docker compose up` never starts it. Once it is up it
stays up - it sleeps, and the CLI runs inside it - so a query costs one exec rather than a container
of its own.

| Build arg | Default | Meaning |
| --- | --- | --- |
| ES_CLI_REPO | https://github.com/santenova/schema-aware-elasticsearch-cli.git | the repository to build |
| ES_CLI_REF | main | the branch, tag or commit to build |

```bash
# a pinned commit, rebuilt
ES_CLI_REF=v0.1.0 docker compose -f docker/docker-compose.yml build es-cli

# another cluster for one command
docker compose -f docker/docker-compose.yml exec -e ES_URL=http://elasticsearch:9200 es-cli es-cli -i _all --overview
```

The entrypoint picks the first of `src/index.ts`, `app/src/index.ts`, `build/index.js` and
`dist/index.js` that exists - at the root or under `app/`, since a fork may nest the project there -
so a clone that ships only sources and one that ships only its build both run unchanged. The
dependencies are installed in the same place: the root's `package.json`, and `app/package.json`
when the clone carries one.

## The HTTP wrapper

The API's custom tool registry can only make HTTP requests, so the CLI also has an HTTP face:
`Dockerfile.http`, in this folder, builds the same image with `server.mjs` in front of the same
entrypoint, and `docker/docker-compose.yml` runs it as `es-cli-http`. Nothing is published: the app
container reaches it on
the stack network as `http://es-cli-http:8090`, nginx does not route to it at all, and the seeded
`es-cli` tool of the registry is the way in.

```bash
# what the wrapper itself accepts
docker compose -f docker/docker-compose.yml exec app curl -s http://es-cli-http:8090/health

# a run, from inside the stack
docker compose -f docker/docker-compose.yml exec app curl -s -X POST http://es-cli-http:8090/run \
  -H 'Content-Type: application/json' \
  -d '{"command":"-i _all --list-fields"}'
```

`POST /run` takes either a command string, `{"command":"-i _all -q \"ocean\" --dry-run"}`, or the
same arguments as an array, `{"args":["-i","_all","--list-fields"]}`, and answers with the output,
the exit code and the time it took. A run that exits non-zero answers `ok:false` with that exit
code, so a failure is readable instead of empty.

| Limit | Environment variable | Default |
| --- | --- | --- |
| how long one run may take | ES_CLI_TIMEOUT_MS | 60000 |
| how much output is kept | ES_CLI_MAX_OUTPUT | 20000 characters |

Only the CLI's read-only flags are accepted, and `--es-url` is not among them: the wrapper stays
pinned to the cluster the stack runs, so it is not a way to reach another host. Nothing is run
through a shell, so an argument can never turn into a second command.
