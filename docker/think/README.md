# The thinking CLI in a container

`src/thinking.ts` is this project's prompt-driven program: it reads a prompt file, sends each
sequence to Ollama, and can save the conversations it produced into Elasticsearch. This folder runs
it without a Node on the host.

```bash
scripts/think.sh --help
scripts/think.sh --think --stream
scripts/think.sh --prompt "what is 2 * 3" --think

docker compose -f docker/docker-compose.yml --profile cli up -d think
docker compose -f docker/docker-compose.yml exec think think --help
```

## What is in the folder

| File | What it is |
| --- | --- |
| src/thinking.ts | the program itself |
| package.json, tsconfig.json | its manifest and TypeScript configuration |
| prompts.json | the prompt sequences a batch run reads, one array per conversation |
| Dockerfile | node, tsx and the entry points - none of the program |
| entrypoint.sh | installs the dependencies into the volume when package.json changes, then hands over |
| think | `npx tsx src/thinking.ts` with the stack's addresses |
| server.mjs | the same run behind `POST /run`, for the tool registry |

## How it differs from es-cli

The program is mounted, not copied: `docker/think` is the container's `/app`, so an edit is live on
the next run. Dependencies sit in the `think-modules` volume and are installed only when
`package.json` changes. `tsx` is in the image, and the healthcheck says when the CLI is ready.

## Arguments

Everything the program takes is passed through; the container fills in only what a run leaves out:

| Flag | What the container does |
| --- | --- |
| `-o, --ollama-url` | `http://host.docker.internal:11434` (this machine's daemon), unless the run names another |
| `--es-url` | `http://elasticsearch:9200`, unless the run names another |
| `-F, --file` | `/app/prompts.json`, for a batch run that names none |

`--load` and `--interactive` get no file, since they take their prompts from the session.

```bash
scripts/think.sh --prompt "what is the value of C if A=2, B=3 and C=A*B" --think --save multiply
docker compose -f docker/docker-compose.yml exec -it think think --interactive
docker compose -f docker/docker-compose.yml exec -it think sh
```

## The HTTP wrapper

`think-http` is the same run behind HTTP, on port 8091 of the stack network; the development file
maps it to 127.0.0.1:8091, a deployment publishes nothing.

```bash
curl -s http://localhost:8091/health
curl -s -X POST http://localhost:8091/run -H 'Content-Type: application/json' \
  -d '{"args":["--think","--prompt","what is 2 * 3"]}'
```

`POST /run` takes a command string or an argument array and answers with the output, the exit code
and the time it took. `--interactive`, `--load`, `--save`, `--es-url` and `--ollama-url` are
refused, and nothing runs through a shell.

| Limit | Environment variable | Default |
| --- | --- | --- |
| how long one run may take | THINK_TIMEOUT_MS | 900000 |
| how much output is kept | THINK_MAX_OUTPUT | 20000 characters |
