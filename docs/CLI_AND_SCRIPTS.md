# CLI Tools, Shell Scripts & Container Wrappers

`tactical-core` ships with **14 self-contained shell tools** in `scripts/`, a unified command-line client (`scripts/tactical`), and **two sandboxed CLI containers** (`es-cli` and `think`) accessible both via `docker compose exec` and over loopback HTTP wrappers (`8090` and `8091`).

## Architecture & Execution Paths

```mermaid
flowchart LR
    subgraph Host["Host Machine (scripts/)"]
        Tactical["scripts/tactical<br/>(--base, --key, --json)"]
        Verify["scripts/verify.sh &<br/>scripts/test.sh"]
        Seeders["import-samples.sh /<br/>seed-network.sh /<br/>keycloak-seed.sh"]
        WrapperScripts["scripts/es-cli.sh &<br/>scripts/think.sh"]
    end

    subgraph Stack["Docker Compose Network"]
        App["Spring Boot API<br/>(:8080 / /api/tools/*)"]
        ESWrap["es-cli-http<br/>(127.0.0.1:8090)"]
        ThinkWrap["think-http<br/>(127.0.0.1:8091)"]
        ESCLI["es-cli Container<br/>(profile: cli)"]
        ThinkCLI["think Container<br/>(profile: cli)"]
    end

    Tactical --> App
    Verify --> App
    Verify --> ESWrap
    Verify --> ThinkWrap
    Seeders --> App

    App -->|"Internal DNS"| ESWrap
    App -->|"Internal DNS"| ThinkWrap
    ESWrap --> ESCLI
    ThinkWrap --> ThinkCLI
    WrapperScripts -.->|"docker compose exec"| ESCLI
    WrapperScripts -.->|"docker compose exec"| ThinkCLI
```

---

## 1. Unified Shell Client (`scripts/tactical`)

`scripts/tactical` wraps the REST API into single-command shell tasks without requiring manual `curl` flags.

| Option / Environment Variable | Default | Purpose |
| :--- | :--- | :--- |
| `--base` / `TACTICAL_BASE` | `http://localhost:8080` | Target `tactical-core` service URL (or `https://localhost` behind `nginx`). |
| `--key` / `TACTICAL_KEY` | *(empty)* | API key sent via `X-API-Key` when `SECURITY_ENABLED=true` or gateway auth is active. |
| `--json` | `false` | Outputs raw JSON responses suitable for piping into `jq`. |

---

## 2. Shell Scripts Reference (`scripts/`)

Every script in `scripts/` is self-contained and runs against a live `tactical-core` instance.

### Verification & Testing Scripts

| Script | Purpose | Arguments & Environment Variables |
| :--- | :--- | :--- |
| **`scripts/verify.sh`** | End-to-end test suite printing `PASS`/`FAIL`, HTTP status, duration, and slowest call per section. Exit code equals failure count. | Positional: `[base_url] [core_name]` (defaults: `http://localhost:8080`, `verify`)<br/>Env: `VERIFY_QUERY`, `VERIFY_TIMEOUT` (`180s`), `VERIFY_NETWORK_TIMEOUT` (`900s`), `VERIFY_CLI_TIMEOUT` (`300s`), `VERIFY_ES_CLI_URL`, `VERIFY_THINK_URL` |
| **`scripts/test.sh`** | Executes the same verification steps as plain `curl`, printing full raw responses for debugging or piping into `jq`. | Positional: `[base_url] [core_name]`<br/>Env: `TEST_QUERY`, `TEST_TIMEOUT` |
| **`scripts/test-pipelines.sh`** | Runs all 31 seeded pipelines sequentially without modifying cores, fixtures, or personas. | Positional: `[base_url]`<br/>Env: `PIPELINE_QUERY`, `PIPELINE_TIMEOUT` |

### Data Seeding & Persona Scripts

| Script | Purpose | Arguments & Environment Variables |
| :--- | :--- | :--- |
| **`scripts/import-samples.sh`** | Loads `sample-data/documents.ndjson` (27 docs), `sample-data/quotes.csv` (36,937 quotes), and `sample-data/personas-export.json` (415 personas). | Positional: `[base_url] [source_index_name]` |
| **`scripts/import-wikipedia.sh`** | Posts every file inside `sample-data/wikipedia/` into a target Elasticsearch index. | Positional: `[base_url] [index_name]`<br/>Env: `WIKI_DIR` |
| **`scripts/import-personas.sh`** | Imports a persona export JSON file and prints the resulting persona registry. | Positional: `<file_path> [base_url]` |
| **`scripts/seed-network.sh`** | Runs one turn per `/api/network/chat` use case (plain Q&A, cited document, bound tool, pinned host, win-win project manifests, follow-up) and reads back `/api/network/log`, conversation state, and `/api/projects`. | Positional: `[base_url]`<br/>Env: `SEED_NETWORK_TIMEOUT` (`900s`), `SEED_ONLY` (e.g., `SEED_ONLY=projects`) |

### Security, Gateway & Certificate Scripts

| Script | Purpose | Arguments & Environment Variables |
| :--- | :--- | :--- |
| **`scripts/keycloak-seed.sh`** | One-time provisioning of the Keycloak realm, OIDC client, roles, and test user (prints generated credentials). | *(none)* |
| **`scripts/curl-flow.sh`** | Demonstrates a full OIDC login handshake via `curl` followed by authenticated API requests with test data. | Positional: `[base_url]` |
| **`scripts/session-check.sh`** | End-to-end validation of the session gateway: unauthenticated refusals, login redirect, API key issuance, key rotation, session revocation, and audit trail. | Positional: `[base_url]` |
| **`scripts/make-certs.sh`** | Generates a self-signed TLS certificate pair (`fullchain.pem` and `privkey.pem`) for local HTTPS runs. | *(none)* |

### Container CLI Passthrough Scripts

| Script | Purpose | Arguments & Environment Variables |
| :--- | :--- | :--- |
| **`scripts/es-cli.sh`** | Invokes the schema-aware Elasticsearch CLI inside the Compose stack (`profile: cli`). | Passes all CLI arguments directly to `es-cli`. |
| **`scripts/think.sh`** | Invokes the prompt-driven reasoning CLI inside the Compose stack, starting the container if needed. | Passes all CLI arguments directly to `think`. |

---

## 3. Tool Containers over HTTP (`es-cli-http` & `think-http`)

Both CLI containers expose lightweight HTTP wrappers bound strictly to `127.0.0.1` in development (`8090` and `8091`) and accessible internally by service name (`http://es-cli-http:8090` and `http://think-http:8091`). In `--prod`, host port mappings are removed completely so traffic must pass through the Spring Boot tool registry.

### Endpoints & Payload Formats

| Service | Loopback URL | Internal DNS | Supported Endpoints |
| :--- | :--- | :--- | :--- |
| **`es-cli-http`** | `http://localhost:8090` | `http://es-cli-http:8090` | `GET /health` (limits & allowed flags), `POST /run` |
| **`think-http`** | `http://localhost:8091` | `http://think-http:8091` | `GET /health` (limits & allowed flags), `POST /run` |
| **Tool Registry** | `http://localhost:8080` | `http://app:8080` | `POST /api/tools/es-cli/run`, `POST /api/tools/{id}/run` |

### Usage Examples & Security Guardrails

```bash
# 1. Inspect wrapper limits and allowed flags
curl -s http://localhost:8090/health
curl -s http://localhost:8091/health

# 2. Run es-cli using either a command string or an argument array
curl -s -X POST http://localhost:8090/run   -H "Content-Type: application/json"   -d '{"command":"-i _all --list-fields"}'

curl -s -X POST http://localhost:8090/run   -H "Content-Type: application/json"   -d '{"args":["-i","knowledge_core_verify","-n","3"]}'

# 3. Run the thinking CLI (--help runs immediately; --prompt invokes Ollama)
curl -s -X POST http://localhost:8091/run   -H "Content-Type: application/json"   -d '{"args":["--help"]}'

curl -s -X POST http://localhost:8091/run   -H "Content-Type: application/json"   -d '{"command":"--prompt "Answer with the single word: ready" --think"}'

# 4. Invoke es-cli through the Spring Boot tool registry (works even when host ports are closed in --prod)
curl -s -X POST http://localhost:8080/api/tools/es-cli/run   -H "Content-Type: application/json"   -d '{"args":{"args":"-i _all --list-fields"}}'

# 5. Blocked flags return HTTP 400 before spawning a subprocess
# --es-url is blocked to prevent pivoting to external Elasticsearch clusters
curl -s -X POST http://localhost:8090/run   -H "Content-Type: application/json"   -d '{"args":["-i","_all","--es-url","http://elsewhere:9200"]}'

# --interactive is blocked because HTTP wrappers have no TTY
curl -s -X POST http://localhost:8091/run   -H "Content-Type: application/json"   -d '{"args":["--interactive"]}'
```
