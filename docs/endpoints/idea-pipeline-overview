# Idea Pipeline Flow

The **Idea Pipeline** provides an iterative, three-stage workflow for generating, filtering, and deeply elaborating on concepts from a single prompt—persisting each versioned run in Elasticsearch so ideas can be searched and expanded across steps.

## Execution Sequence

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Network Ideas API<br/>(/api/network/ideas*)
    participant Service as Idea & Network Service
    participant Router as LlmRouter &<br/>EmbeddingService
    participant Ollama as Ollama Host<br/>(/v1/chat & /v1/embeddings)
    participant ES as Elasticsearch<br/>(Versioned Idea Store)

    %% Phase 1: Generate
    rect rgb(30, 41, 59)
        Note over Client,ES: Stage 1: Seed Idea Generation
        Client->>API: POST /api/network/ideas<br/>{"prompt": "...", "count": 10}
        API->>Service: Start generation run
        Service->>Router: Generate N distinct ideas
        Router->>Ollama: Chat completion (NETWORK_MODEL)
        Ollama-->>Router: Structured list of 10 ideas
        opt Vector Indexing
            Router->>Ollama: Generate embeddings (nomic-embed-text)
            Ollama-->>Router: Idea dense vectors
        end
        Service->>ES: Persist ideas under runVersion (e.g., v1)
        ES-->>Service: Stored run metadata
        Service-->>API: Return generated ideas & runVersion
        API-->>Client: 200 OK (runVersion: 1, ideas[10])
    end

    %% Phase 2: Search
    rect rgb(15, 23, 42)
        Note over Client,ES: Stage 2: Scoped Idea Retrieval
        Client->>API: POST /api/network/ideas/search<br/>{"prompt": "...", "runVersion": 1, "limit": 5}
        API->>Service: Query stored run
        opt Semantic / Hybrid Query
            Service->>Router: Embed search query
            Router->>Ollama: /v1/embeddings
            Ollama-->>Router: Query vector
        end
        Service->>ES: Search ideas filtered by runVersion=1
        ES-->>Service: Top 5 matching ideas
        Service-->>API: Ranked subset
        API-->>Client: 200 OK (hits[5])
    end

    %% Phase 3: Expand
    rect rgb(30, 41, 59)
        Note over Client,ES: Stage 3: Iterative Multi-Step Expansion
        Client->>API: POST /api/network/ideas/expand<br/>{"prompt": "...", "runVersion": 1, "steps": 100}
        API->>Service: Trigger expansion loop
        loop Across Requested Steps (up to steps: 100)
            Service->>ES: Fetch target ideas for runVersion=1
            Service->>Router: Elaborate & refine idea details
            Router->>Ollama: Chat completion (expansion prompt)
            Ollama-->>Router: Expanded action plan / manifest
            Service->>ES: Update idea & log expansion step
        end
        Service-->>API: Expansion summary & artifacts
        API-->>Client: 200 OK (Expanded Ideas / Project Manifests)
    end
```

## Pipeline Stages & Endpoints

| Stage | Endpoint | Purpose & Parameters |
| :--- | :--- | :--- |
| **1. Generate** | `POST /api/network/ideas` | Takes a seed `prompt` and `count` (e.g., `10`) to brainstorm a batch of distinct concepts, assigning them a trackable `runVersion`. |
| **2. Search** | `POST /api/network/ideas/search` | Queries a specific `runVersion` (`1`) with a `limit` (`5`) to inspect, filter, or surface the highest-relevance candidates before investing compute in full expansion. |
| **3. Expand** | `POST /api/network/ideas/expand` | Iterates over a `runVersion` across a defined budget of `steps` (e.g., `100`) to flesh out each idea into actionable plans or project manifests. |
