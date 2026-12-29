# Security & Isolation Architecture

`tactical-core` enforces defense-in-depth across network ingress, user authentication, API key lifecycle management, token budget controls, and sandboxed CLI tool execution.

## Security Layers Overview

```mermaid
flowchart TB
    subgraph Layer1["1. Network & Ingress Perimeter"]
        TLS["nginx TLS Termination<br/>(HTTPS :443, HTTP :80 -> 301)"]
        ProdReset["Prod Compose Overlay (!reset)<br/>(Unpublishes :8090 & :8091)"]
        OllamaIso["Ollama Network Isolation<br/>(No Host Port by Default)"]
    end

    subgraph Layer2["2. Authentication & Session Gateway"]
        AuthReq["nginx auth_request<br/>(/internal/session/validate)"]
        KC["Keycloak OIDC<br/>(Authorization Code Flow)"]
        APIKey["API Key & Rate Limiter<br/>(X-API-Key / SECURITY_RATE_LIMIT)"]
    end

    subgraph Layer3["3. Application & Execution Guardrails"]
        Budget["Daily Token Budget<br/>(BUDGET_MODE: warn / enforce)"]
        FlagFilter["CLI Wrapper Flag Allowlist<br/>(400 Refusal on Unsafe Flags)"]
        Audit["Immutable Audit Trails<br/>(/api/session/audit & /api/network/log)"]
    end

    Layer1 --> Layer2 --> Layer3
```

## Security Controls & Mechanisms

| Control Area | Mechanism | Details & Verification |
| :--- | :--- | :--- |
| **Reverse Proxy & TLS** | `nginx` (`docker/nginx/`) | Terminates HTTPS on port `443`, redirects HTTP (`80`) to HTTPS, and routes `/v1/*` to Ollama and `/*` to Spring Boot. |
| **OIDC Session Gateway** | `Keycloak` + `/internal/session/validate` | Validates browser session cookies or `X-API-Key` headers on every `nginx` subrequest. Supports `enforce` (strict `401`/redirect) and `observe` (audit-only) modes. |
| **API Key Lifecycle** | `/api/keys` & `/api/session/key/*` | Supports scoped API keys with per-minute rate limiting (`SECURITY_RATE_LIMIT=120`), live key rotation (`POST /api/session/key/rotate`), and session revocation (`DELETE /api/session/sessions/{id}`). |
| **CLI Container Sandboxing** | `es-cli-http` & `think-http` | Wrappers bind only to `127.0.0.1` in dev and are completely unpublished from the host in `--prod`. Both enforce strict argument allowlists—rejecting flags like `--es-url` (cluster pivot) or `--interactive` (TTY hang) with `400 Bad Request` before spawning processes. |
| **Ollama Exposure Control** | `docker-compose.yml` vs `.lan.yml` | Keeps Ollama isolated on internal Docker DNS (`:11434`) because Ollama lacks native authentication. Only `--lan` publishes `0.0.0.0:11434`. |
| **Audit & Compliance Trails** | `/api/session/audit`, `/api/ingest/log`, `/api/network/log` | Persists authentication events, session identities, ingestion batches, and multi-persona execution plans in Elasticsearch for full traceability. |
