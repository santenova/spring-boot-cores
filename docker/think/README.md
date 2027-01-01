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

## Two roads

`scripts/think.sh` runs the program either in that container or on this machine directly, and picks
the road itself: the container when docker and `docker/docker-compose.yml` are here, this machine
otherwise.

| Road | What runs | Needs |
| --- | --- | --- |
| `docker` | the `think` container, this folder mounted at `/app` | docker with the compose plugin |
| `local` | `npx tsx docker/think/src/thinking.ts`, dependencies installed there once | node and npm on the host |

```bash
scripts/think.sh --where                                  # which road it takes
scripts/think.sh --local --prompt "what is 2 * 3" --think  # this machine, no container
scripts/think.sh --docker --help
THINK_MODE=local scripts/think.sh --help                  # or fix the road for a shell
```

The two addresses follow the road: the stack's `elasticsearch` and this machine's Ollama in the
container, `localhost` for both on the host. `scripts/verify-think-cli.sh --both` proves the pair.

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
| src/followUp.ts | answers the question a reply ends on, in a conversation only |

## How it differs from es-cli

The program is mounted, not copied: `docker/think` is the container's `/app`, so an edit is live on
the next run. Dependencies sit in the `think-modules` volume and are installed only when
`package.json` changes. `tsx` is in the image, and the healthcheck says when the CLI is ready.

## Answering the question a reply ends on

A reply very often closes with a question it asks the user - "Can you help me with the following
task?" - and in a conversation nobody answers it: the CLI prints the reply, the turn is over, and the
task the model offered to take on never starts. `src/followUp.ts` closes that gap: it lifts the
question out of the reply, sends the confirmation back as the user's message and appends the answer,
so one prompt carries through.

```ts
import { answerTrailingQuestions } from './followUp.js';

// the one round trip the class already has - the method that sends a message and returns the reply
private async send(message: string): Promise<string> { /* ... */ }

async ask(prompt: string, followUp = true): Promise<string> {
  const reply = await this.send(prompt);
  if (!followUp) return reply;
  const { reply: answered } = await answerTrailingQuestions(reply, (message) => this.send(message));
  return answered;
}
```

The same two lines go in `chat()`, after the reply is in hand. The callback is the raw send, not
`ask` itself: handing `ask` back in would run this pass through itself.

```ts
// the confirmation the pass sends, from "Can you help me with the following task?"
"Yes, help me with the following task."
```

Only the conversational methods call it. A batch run walks a prompt file and writes what came back,
so nothing of this is reached from it and its output stays what it was. What counts as the question:

| Reply ends with | Answered |
| --- | --- |
| a sentence ending in `?`, after a paragraph | yes, with the confirmation above |
| a fenced code block whose last line is a question | no, code is not the model asking |
| a statement, a list, or an open code fence | no |

| Variable | What it does | Default |
| --- | --- | --- |
| `THINK_FOLLOWUP` | `0` turns the pass off | on |
| `THINK_FOLLOWUP_ROUNDS` | how many questions of one reply are answered | 1 |

## Arguments

Everything the program takes is passed through; the container fills in only what a run leaves out:

| Flag | What the container does |
| --- | --- |
| `-o, --ollama-url` | `OLLAMA_URL`, this machine's daemon by default, unless the run names another |
| `--es-url` | `ES_URL`, the stack's cluster by default, unless the run names another |
| `-F, --file` | `THINK_FILE`, `/app/prompts.json` by default, for a batch run that names none |

The two addresses are environment variables, not build arguments, so the same image and the same
mounted source run on any host:

| Variable | What it sets | Default |
| --- | --- | --- |
| `THINK_OLLAMA_URL` | the `OLLAMA_URL` the container starts with | `http://host.docker.internal:11434` |
| `THINK_ES_URL` | the `ES_URL` the container starts with | `http://elasticsearch:9200` |
| `THINK_FILE` | the prompt file a batch run reads | `/app/prompts.json` |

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
