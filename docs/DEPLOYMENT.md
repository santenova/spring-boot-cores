# Deployment & Operations Guide

This guide covers standalone execution, Docker Compose profiles, TLS certificate setup, GPU acceleration, and operational verification for `tactical-core`.

## Deployment Topologies

| Mode | Command | Best For |
| :--- | :--- | :--- |
| **Standalone JAR** | `mvn -q clean package && java -jar target/tactical-core-0.1.0.jar` | Local Java development against an existing Ollama (`11434`) and Elasticsearch (`9200`) instance. |
| **Dev Stack** | `./start.sh` | Full local stack with Elasticsearch, containerized Ollama, `nginx`, and loopback CLI tool wrappers (`8090`, `8091`). |
| **Auth Gateway** | `./start.sh --auth` | Enabling `Keycloak` OIDC authentication and session enforcement (`SESSION_MODE=enforce` or `observe`). |
| **GPU Accelerated** | `./start.sh --gpu --auth` | Passing an NVIDIA GPU into the `ollama` container on Linux or WSL2 hosts. |
| **Production Shape** | `./start.sh --build --prod` | Rebuilding the service image, enabling the session gateway, and stripping host port bindings from CLI tool wrappers via `!reset` (requires Compose `2.24+`). |

## Environment Configuration Reference

All settings reside in `src/main/resources/application.yml` and can be overridden via environment variables or a root `.env` file (see `.env.example`).

| Category | Key Variables | Default | Purpose |
| :--- | :--- | :--- | :--- |
| **Models & Hosts** | `OLLAMA_BASE_URL`, `OLLAMA_CHAT_MODEL`, `OLLAMA_EMBED_MODEL`, `LLM_ACTIVE`, `NETWORK_MODEL` | `http://127.0.0.1:11434/v1`, `llama3:latest`, `nomic-embed-text`, `ollama-host` | Configures primary inference endpoints, embedding models, and fallback model lists for `/api/network/chat`. |
| **Elasticsearch** | `ES_URL`, `ES_URL_2`, `ES_ACTIVE`, `ES_USERNAME`, `ES_PASSWORD`, `ES_INDEX_PREFIX` | `http://localhost:9200`, `knowledge_core_` | Selects the active cluster, basic auth credentials, and core index naming prefix. |
| **Security & Budgets** | `SECURITY_ENABLED`, `SECURITY_RATE_LIMIT`, `BUDGET_MODE`, `BUDGET_DAILY_TOKENS` | `false`, `120` req/min, `warn`, `0` | Controls direct `/api` key enforcement, per-key rate limiting, and daily token caps. |
| **Session Gateway** | `SESSION_ENABLED`, `SESSION_MODE` | `false`, `enforce` | Toggles `nginx` + `Keycloak` session validation (`enforce` blocks unauthenticated calls; `observe` logs them). |
| **Ingest & S3** | `INGEST_BATCH_SIZE`, `S3_DEFAULT_PROFILE`, `S3_MAX_OBJECTS` | `10000`, `default`, `100` | Sets bulk indexing batch sizes and S3 import limits. |
| **Tool Wrappers** | `TOOL_BASE_URL`, `TOOL_ES_CLI_URL`, `THINK_OLLAMA_URL`, `THINK_TIMEOUT_MS` | `http://localhost:8080`, `http://es-cli-http:8090`, `http://host.docker.internal:11434`, `900000` | Connects the tool registry to internal HTTP CLI containers and configures reasoning timeouts. |

## Verification & Smoke Testing Workflow

```mermaid
flowchart LR
    Start["./start.sh --build"] --> SeedKC["scripts/keycloak-seed.sh<br/>(Create Realm, Roles & Test User)"]
    SeedKC --> SeedData["scripts/import-samples.sh<br/>(27 Docs, 36.9k Quotes, 415 Personas)"]
    SeedData --> Verify["scripts/verify.sh<br/>(End-to-End API, RAG, Network & Tools)"]
    Verify --> AuthCheck["scripts/session-check.sh<br/>(Refusals, Login, Key Rotation, Audit)"]
    AuthCheck --> NetSeed["scripts/seed-network.sh<br/>(Seed Network & Project Manifests)"]
```

1.  **Bootstrap Certificates & Stack:** Run `./start.sh --build`. The one-shot `certs` container generates self-signed TLS files in `docker/nginx/certs/` (or use `scripts/make-certs.sh`), and `ollama-pull` fetches `llama3` and `nomic-embed-text`.
2.  **Seed Identity & Sample Data:** Run `scripts/keycloak-seed.sh` once to provision the Keycloak realm and test user, then run `scripts/import-samples.sh` to load sample documents, quotes, and personas.
3.  **Run Automated Verification:** Execute `scripts/verify.sh` to test every endpoint, pipeline, and tool container wrapper (`es-cli-http` and `think-http`), reporting `PASS`/`FAIL`, latency, and slowest calls.
4.  **Validate Gateway Security:** With `--auth` active, run `scripts/session-check.sh` and `scripts/curl-flow.sh` to verify unauthenticated `401` refusals, OIDC redirects, API key rotation, and audit logging.

## Operational Troubleshooting

*   **Slow Container Inference (macOS / CPU-only):** Docker Desktop on macOS cannot pass a GPU to containers. Either run `./start.sh --gpu` on Linux/WSL2 or route to your native host Ollama daemon via `OLLAMA_HOST_URL=http://host.docker.internal:11434/v1 LLM_ACTIVE=ollama-host ./start.sh`.
*   **Embedding Dimension Mismatch (`768d` vs `384d`):** Deleting and re-ingesting the affected knowledge core is required whenever `OLLAMA_EMBED_MODEL` changes to a model with a different vector dimensionality.
*   **Elasticsearch Virtual Memory Crash on Linux:** Ensure `vm.max_map_count` is set to at least `262144` (`sudo sysctl -w vm.max_map_count=262144`).
