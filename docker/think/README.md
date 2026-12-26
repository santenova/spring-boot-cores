# The thinking CLI in a container

`src/thinking.ts` is this project's prompt-driven program: it reads a prompt file, sends each
sequence to Ollama, and can save the conversations it produced into Elasticsearch. This folder is
what the stack needs to run it without a Node on the host.

```bash
# from the project root
scripts/think.sh --help
scripts/think.sh --think --stream
scripts/think.sh --prompt "what is 2 * 3" --think

# or straight through compose, once the container is up
docker compose -f docker/docker-compose.yml --profile cli up -d think
docker compose -f docker/docker-compose.yml exec think think --help
```

## What is in the folder

| File | What it is |
| --- | --- |
| package.json | the program's manifest, with the npm scripts it documents |
| tsconfig.json | its TypeScript configuration |
| prompts.json | the prompt sequences a batch run reads, one array per conversation |
| src/thinking.ts | the program itself |
| Dockerfile | node, tsx and the entry points - none of the program |
| entrypoint.sh | installs the dependencies into the volume when package.json changes, then hands over |
| think | the `think` command inside the container: `npx tsx src/thinking.ts` with the stack's addresses |
| server.mjs | the same run behind `POST /run`, which is what the API's tool registry can call |

## Why it is built differently from es-cli

The es-cli image clones its repository at build time, so a change to that CLI - or to a prompt file
next to it - is a rebuild, and its dependencies are paid for on every image build. This one is the
other way round:

- **The program is mounted, not copied.** `docker/think` is the container's `/app`, so editing
  `src/thinking.ts` or `prompts.json` is picked up by the next run. No rebuild, no restart.
- **Dependencies live in a named volume.** `think-modules` holds `node_modules`; the entrypoint
  runs `npm install` only when `package.json` changed, so a restart is a second rather than a
  download.
- **The runner is in the image.** `tsx` is installed globally, so a run does not resolve it first.
- **It has a healthcheck.** `docker compose ps` says whether the CLI is ready, instead of leaving
  you to find out from a failed exec.

## Arguments

Everything the program takes is passed through. The container fills in only what a run leaves out:

| Flag | What the container does |
| --- | --- |
| `-o, --ollama-url` | `http://ollama:11434`, the stack's daemon, unless the run names another |
| `--es-url` | `http://elasticsearch:9200`, the stack's cluster, unless the run names another |
| `-F, --file` | `/app/prompts.json`, the folder's own prompt file, for a batch run that names none |

A run that resumes a session or asks for a prompt interactively (`--load`, `--interactive`) gets
no file filled in, since it takes its prompts from the session instead.

```bash
# one prompt, thought through, saved into the cluster
scripts/think.sh --prompt "what is the value of C if A=2, B=3 and C=A*B" --think --save multiply

# a session at the terminal: type prompts, then leave with quit
docker compose -f docker/docker-compose.yml exec -it think think --interactive

# a shell in the container
docker compose -f docker/docker-compose.yml exec -it think sh
```

## The HTTP wrapper

The API's custom tool registry can only make HTTP requests, so the CLI has an HTTP face:
`think-http`, on port 8091 of the stack network. Nothing is published in a deployment: the
development file maps it to 127.0.0.1:8091 so it can be tried from this machine.

```bash
curl -s http://localhost:8091/health
curl -s -X POST http://localhost:8091/run \
  -H 'Content-Type: application/json' \
  -d '{"args":["--think","--prompt","what is 2 * 3"]}'
```

`POST /run` takes either a command string, `{"command":"--think --prompt \"hello\""}`, or the same
arguments as an array, and answers with the output, the exit code and the time it took. Three flags
are refused there: `--interactive`, `--load` and `--save` need a person at a terminal, or they
write a conversation into the cluster. `--es-url` and `--ollama-url` are refused as well, so a run
stays pinned to this stack. Nothing is run through a shell, so an argument can never turn into a
second command.

| Limit | Environment variable | Default |
| --- | --- | --- |
| how long one run may take | THINK_TIMEOUT_MS | 900000 (fifteen minutes) |
| how much output is kept | THINK_MAX_OUTPUT | 20000 characters |

A prompt file of several sequences takes minutes, which is why the default timeout is far longer
than the es-cli wrapper's minute.
