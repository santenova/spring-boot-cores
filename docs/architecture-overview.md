# Architecture Overview

## System Architecture

```mermaid
graph TB
    subgraph Client["Client & UI"]
        UI["Built-in Web UI<br/>(/ & /chat)"]
        CLI["Shell Scripts & cURL<br/>(scripts/tactical)"]
        WSClient["Telemetry Dashboard"]
    end

    subgraph Gateway["Gateway & Auth (Docker Compose)"]
        Nginx["nginx Reverse Proxy<br/>(Ports 80 / 443)"]
        Keycloak["Keycloak OIDC<br/>(Port 8081)"]
    end

    subgraph Backend["Backend (Spring Boot 3 / Java 21)"]
        API["Web Controllers<br/>(/api/*)"]
        WSEndpoint["TelemetrySocket<br/>(WS /ws/telemetry)"]
        Services["Core Services<br/>(Search, RAG, Ingest, Pipeline)"]
        Router["LLM & Persona Router<br/>(LlmRouter, PersonaService)"]
    end

    subgraph Infrastructure["Data, Models & Tool Containers"]
        ES[("Elasticsearch 8.x<br/>(BM25, kNN Vectors, Logs)")]
        Ollama["Ollama Model Host<br/>(OpenAI-compatible /v1)"]
        Tools["Tool Containers (HTTP)<br/>(es-cli-http:8090 & think-http:8091)"]
    end

    UI --> Nginx
    CLI --> Nginx
    Nginx <-->|Session Validation| Keycloak
    Nginx -->|"/v1/*"| Ollama
    Nginx -->|"/*"| API
    WSClient <--> WSEndpoint

    API --> Services
    Services --> Router
    Services --> ES
    Services --> Tools
    Router --> Ollama
    WSEndpoint -.->|Live Feed| Services
```

## Key Concepts

<div class="grid cards" markdown>

-   :material-layers-outline: **[Layered Service Architecture](docs/endpoints/)**

    ---

    Spring Boot 3 (Java 21) controllers (`web/`) delegating to domain services (`service/`) with externalized configuration (`TacticalProperties`).

-   :material-robot: **[Hybrid RAG & Persona Network](docs/endpoints/)**

    ---

    Document ingestion into Elasticsearch vector cores, hybrid RRF search (BM25 + kNN), multi-step pipelines, and multi-persona synthesis via Ollama.

-   :material-docker: **[Containerized Stack & Gateways](docker/docker-compose.yml)**

    ---

    Docker Compose orchestration behind an `nginx` HTTPS reverse proxy with `Keycloak` session enforcement and sandboxed HTTP CLI tool wrappers.

</div>

## Design Principles

*   **OpenAI-Compatible Model Routing:** Decouples inference from specific providers by speaking standard `/v1` APIs, allowing `LlmRouter` and speed-test benchmarks to dynamically route requests across local, containerized, or proxied Ollama hosts.
*   **Unified Search & Pipeline Execution:** Combines lexical (BM25) and dense vector (kNN) retrieval in Elasticsearch using Reciprocal Rank Fusion (RRF), chaining retrieval, reranking, and LLM transforms into reproducible, scheduled pipelines.
*   **Zero-Trust Container Isolation:** Keeps model hosts (`ollama`) and CLI wrappers (`es-cli-http`, `think-http`) off public host ports in production, routing external traffic exclusively through `nginx` with optional `Keycloak` OIDC session validation and flag allowlisting.
*   **Self-Documenting & Observable:** Exposes live WebSocket telemetry (`/ws/telemetry`), token budget tracking, and an interactive endpoint catalog (`/`) directly from the core application without requiring external monitoring agents.


