# Persona Network Flow

The **Persona Network** (`POST /api/network/chat`) orchestrates multi-agent turns by decomposing a prompt into a structured execution plan, routing subtasks to specialized personas, invoking knowledge cores or HTTP tools, and merging the outputs into a single cited response.

## Execution Sequence

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as Web Controller<br/>(/api/network/chat)
    participant Net as Network Orchestrator
    participant ES as Elasticsearch<br/>(Cores, State & Logs)
    participant Tools as Tool Containers<br/>(es-cli-http / think-http)
    participant Router as LlmRouter &<br/>PersonaService
    participant Ollama as Ollama Host<br/>(/v1/chat/completions)

    Client->>API: POST /api/network/chat<br/>(prompt, conversationId, pinnedHost)
    API->>Net: Initiate network turn

    opt Existing Conversation
        Net->>ES: Load state (/api/network/state/{id})
        ES-->>Net: Previous turns & context
    end

    %% Step 1: Planning
    rect rgb(30, 41, 59)
        Note over Net,Ollama: Phase 1: Task Decomposition & Planning
        Net->>Router: Request execution plan (NETWORK_MODEL)
        Router->>Ollama: Generate subtask plan & persona assignments
        Ollama-->>Router: Structured plan (subtasks, tools, personas)
        Router-->>Net: Return execution plan
        Net->>ES: Write plan entry (/api/network/log?kind=plan)
    end

    %% Step 2: Subtask Execution
    rect rgb(15, 23, 42)
        Note over Net,Ollama: Phase 2: Parallel / Sequential Subtask Execution
        loop For Each Subtask in Plan
            opt Knowledge Core Retrieval
                Net->>ES: Hybrid RRF Search (BM25 + kNN)
                ES-->>Net: Ranked document chunks
            end

            opt Bound Tool Execution
                Net->>Tools: POST /run (es-cli-http:8090 or think-http:8091)
                Tools-->>Net: CLI JSON / text output
            end

            Net->>Router: Execute subtask with Persona instructions & tone
            Router->>Ollama: Chat completion (pinned or fastest host)
            Ollama-->>Router: Subtask output & citations
            Router-->>Net: Subtask result
        end
    end

    %% Step 3: Synthesis & Persistence
    rect rgb(30, 41, 59)
        Note over Net,Ollama: Phase 3: Synthesis & Trail Persistence
        Net->>Router: Merge subtask outputs into final response
        Router->>Ollama: Synthesize unified cited answer
        Ollama-->>Router: Final merged response
        Router-->>Net: Return final output
        Net->>ES: Save conversation state & project manifests
    end

    Net-->>API: Turn response + telemetry metadata
    API-->>Client: 200 OK (Final Answer, Citations, Conversation ID)
```

## Key Stages & Endpoints

| Stage | Endpoint / Component | Description |
| :--- | :--- | :--- |
| **1. Turn Entry** | `POST /api/network/chat` | Accepts a prompt, optional `conversation` ID for follow-ups, host pinning, or structured fields (categories/goals). |
| **2. Planning** | `NETWORK_MODEL` (`llama3`, `qwen3`) | Selects the first available model on the active host to break the request into persona-assigned subtasks and tool bindings. |
| **3. Grounding & Tools** | `SearchService` & `:8090` / `:8091` | Retrieves cited documents from `knowledge_core_*` indices or invokes `es-cli-http` and `think-http` wrappers for bounded subtasks. |
| **4. Synthesis & Audit** | `/api/network/log` & `/state/{id}` | Merges persona outputs into one answer, persists conversation state, writes project manifests (`/api/projects`), and logs the audit trail. |
