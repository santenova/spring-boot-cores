# The schema-aware Elasticsearch CLI

The image that runs [schema-aware-elasticsearch-cli](https://github.com/santenova/schema-aware-elasticsearch-cli)
against the cluster of the stack. The repository is cloned at build time and run with `npx tsx`, so
there is no copy of it here to keep in step. The compose files live in `docker/`, one level up.

```bash
# from the project root: started once, then every command is an exec into it
docker compose -f docker/docker-compose.yml --profile cli up -d es-cli
docker compose -f docker/docker-compose.yml exec es-cli es-cli -i _all --list-fields
scripts/es-cli.sh -i _all -q "ocean" --dry-run

docker compose -f docker/docker-compose.yml exec -it es-cli sh
```

It sits behind the `cli` profile, so `docker compose up` never starts it. Once up it sleeps, and a
query is one exec rather than a container of its own.

## Two roads

`scripts/es-cli.sh` runs the CLI either in that container or on this machine directly, and picks the
road itself: the container when docker and `docker/docker-compose.yml` are here, this machine
otherwise.

| Road | What runs | Needs |
| --- | --- | --- |
| `docker` | the `es-cli` container, one exec per command | docker with the compose plugin |
| `local` | the repository checked out in `.es-cli` and run with `npx tsx` | node, npm and git on the host |

```bash
scripts/es-cli.sh --where                       # which road it takes
scripts/es-cli.sh --local -i _all --list-fields # this machine, no container
scripts/es-cli.sh --docker -i _all --list-fields
ES_CLI_MODE=local scripts/es-cli.sh --help      # or fix the road for a shell
```

On the local road the checkout is made once and the dependencies are installed once per
`package.json`, so a second run starts at the query. `ES_CLI_DIR` points at a checkout you already
have; `ES_URL` is the cluster, and defaults to `http://localhost:9200` there and to the stack's
`elasticsearch` in the container. Both roads take the same arguments, and
`scripts/verify-es-cli.sh --both` proves the pair.

| Build arg | Default | Meaning |
| --- | --- | --- |
| ES_CLI_REPO | https://github.com/santenova/schema-aware-elasticsearch-cli.git | the repository to build |
| ES_CLI_REF | main | the branch, tag or commit |

```bash
# a pinned commit, rebuilt
ES_CLI_REF=v0.1.0 docker compose -f docker/docker-compose.yml build es-cli

# another cluster for one command
docker compose -f docker/docker-compose.yml exec -e ES_URL=http://elasticsearch:9200 es-cli es-cli -i _all --overview
```

The entrypoint picks the first of `src/index.ts`, `app/src/index.ts`, `build/index.js` and
`dist/index.js` that exists, at the root or under `app/`, so a clone of sources and one of a build
both run.

## The HTTP wrapper

`Dockerfile.http` builds the same image with `server.mjs` in front, run as `es-cli-http`. Nothing
is published in a deployment: the app reaches it as `http://es-cli-http:8090`, nginx does not route
to it, and the seeded `es-cli` tool of the registry is the way in.

```bash
docker compose -f docker/docker-compose.yml exec app curl -s http://es-cli-http:8090/health
docker compose -f docker/docker-compose.yml exec app curl -s -X POST http://es-cli-http:8090/run \
  -H 'Content-Type: application/json' \
  -d '{"command":"-i _all --list-fields"}'
```

`POST /run` takes `{"command":"-i _all -q \"ocean\" --dry-run"}` or `{"args":["-i","_all","--list-fields"]}`
and answers with the output, the exit code and the time it took; a non-zero exit answers `ok:false`.
Only the CLI's read-only flags are accepted, and `--es-url` is not among them, so a run stays pinned
to this stack. Nothing runs through a shell.

| Limit | Environment variable | Default |
| --- | --- | --- |
| how long one run may take | ES_CLI_TIMEOUT_MS | 60000 |
| how much output is kept | ES_CLI_MAX_OUTPUT | 20000 characters |
