# tactical-core API-Referenz

Dieses Verzeichnis dokumentiert alle **174 Endpunkte in 20 Bereichen** und bleibt synchron mit der Weboberfläche (`http://localhost:8080/`) sowie `/api/help`.

## Globale Konventionen

- **Basis-URL:** Standardmäßig `http://localhost:8080`, sofern kein anderer Host angegeben ist.
- **Authentifizierung:** Bei aktivierter Sicherheit (`tactical.security.enabled`) erwartet `/api` einen Schlüssel per `X-API-Key` oder `Authorization: Bearer` (`401` bei ungültigem Schlüssel, `429` bei überschrittenem Minutenlimit). Öffentliche Routen wie `/`, `/chat`, `/api/health`, `/api/help` und `/ws/telemetry` bleiben offen.
- **Formate & Fehler:** JSON-Payloads (außer Multipart-Uploads) und flache `{"error":"..."}`-Antworten; Chat-Routen nutzen das OpenAI-Fehlerformat.
- **Streams & Kontingente:** `POST /api/chat/stream` sowie Importe mit `stream=true` senden SSE-Frames, `WS /ws/telemetry` liefert Live-Events und tägliche Token-Limits werden unter `/api/llm/usage` ausgewiesen.

## Architektur-Übersicht

```mermaid
flowchart TB
    classDef gateway fill:#1e1b4b,stroke:#f59e0b,stroke-width:2px,color:#fef3c7
    classDef data fill:#1e293b,stroke:#38bdf8,stroke-width:2px,color:#f8fafc
    classDef search fill:#0f172a,stroke:#10b981,stroke-width:2px,color:#ecfdf5
    classDef agents fill:#2e1065,stroke:#a855f7,stroke-width:2px,color:#f3e8ff
    classDef tools fill:#31102f,stroke:#f43f5e,stroke-width:2px,color:#ffe4e6

    subgraph G1["1. Plattform & Routing (28 Calls)"]
        direction LR
        A1["Install & Help (5)"]:::gateway
        A2["API Keys (3)"]:::gateway
        A3["Keycloak Session (9)"]:::gateway
        A4["LLM Hosts & Budgets (11)"]:::gateway
    end

    subgraph G2["2. Ingestion & Cores (35 Calls)"]
        direction LR
        B1["File, HTTP & S3 Ingest (25)"]:::data
        B2["Cores & Exports (6)"]:::data
        B3["Index Scroll (4)"]:::data
    end

    subgraph G3["3. Suche & Automation (31 Calls)"]
        direction LR
        C1["Search & Insights (9)"]:::search
        C2["Cited RAG (2)"]:::search
        C3["Pipelines (14)"]:::search
        C4["Prompt Queues (6)"]:::search
    end

    subgraph G4["4. Personas & Agenten (43 Calls)"]
        direction LR
        D1["Chat & Personas (16)"]:::agents
        D2["Persona Network (15)"]:::agents
        D3["Idea Pipeline (10)"]:::agents
        D4["Genetic Selection (2)"]:::agents
    end

    subgraph G5["5. Transforms & Tools (37 Calls)"]
        direction LR
        E1["Text Transforms (12)"]:::tools
        E2["Prompt Versions & Enhance (15)"]:::tools
        E3["Solution Solver (3)"]:::tools
        E4["Custom Tools (7)"]:::tools
    end

    G1 ==> G2 ==> G3 ==> G4
    G3 -.-> G5
    G4 -.-> G5
```

## Modul-Verzeichnis nach Funktionsbereich

### 1. Plattform, Sicherheit & LLM-Routing (28 Calls)
- **[INSTALLATION](endpoints/install.md)** (5 Calls) – Systemstatus (`/api/health`), Modellliste und Hilfe-Katalog.
- **[API KEYS](endpoints/keys.md)** (3 Calls) – Schlüsselverwaltung und Ratenbegrenzung pro Minute.
- **[SESSION GATEWAY (KEYCLOAK)](endpoints/session.md)** (9 Calls) – OIDC-Login, Sitzungs-Cookies, Schlüsselrotation und Audit-Protokoll.
- **[LLM ENDPOINTS](endpoints/llm.md)** (11 Calls) – OpenAI-kompatible Hosts, Geschwindigkeits-Tests, Token-Budgets und Telemetrie-Socket.

### 2. Datenimport & Speicherverwaltung (35 Calls)
- **[FILE INGESTION](endpoints/ingest.md)** (25 Calls) – Import lokaler Dateien, HTTP-URLs, S3-Buckets und Themen-Jobs inklusive Vektor-Embedding.
- **[CORES, EXPORT & REPORTS](endpoints/cores.md)** (6 Calls) – Mapping-Prüfung, vektorfreie Exporte und Übersichtsberichte.
- **[INDICE SCROLLING](endpoints/scroll.md)** (4 Calls) – Cursor-basierte Paginierung für große Indizes jenseits von 10.000 Dokumenten.

### 3. Suche, RAG & Pipelines (31 Calls)
- **[SEARCH & INSIGHT](endpoints/search.md)** (9 Calls) – BM25-, kNN- und Hybrid-RRF-Suche sowie Zusammenfassungen, Lücken- und Keyword-Analysen.
- **[RAG](endpoints/rag.md)** (2 Calls) – Quellenbasierte Antworten mit nummerierten Belegen.
- **[PIPELINES](endpoints/pipeline.md)** (14 Calls) – Mehrstufige Such- und Modell-Workflows inklusive Zeitsteuerung und Verlaufsvergleich.
- **[QUEUES](endpoints/queue.md)** (6 Calls) – Stapelverarbeitung gespeicherter Prompts über Eingabelisten.

### 4. Personas & Multi-Agenten-Systeme (43 Calls)
- **[CHAT & PERSONAS](endpoints/chat.md)** (16 Calls) – Rollenverwaltung, automatisches Routing und Streaming-Konversationen.
- **[PERSONA NETWORK](endpoints/network.md)** (15 Calls) – Aufgabenzerlegung über mehrere Personas, Tool-Aufrufe und Projekt-Manifeste.
- **[IDEA PIPELINE](endpoints/ideas.md)** (10 Calls) – Versionierte Ideengenerierung, Suche und mehrstufige Ausarbeitung.
- **[GENETIC SELECTION](endpoints/evolve.md)** (2 Calls) – Evolutionäre Optimierung von Persona-Pools und Teilaufgaben.

### 5. Text-Transformation, Prompts & Tools (37 Calls)
- **[TEXT TRANSFORMS](endpoints/text.md)** (12 Calls) – Korrektur, Übersetzung, SEO-Optimierung und Stilvarianten.
- **[PROMPT ENHANCEMENT](endpoints/prompt.md)** (5 Calls) – Strukturierte Anreicherung von Prompts mit Rolle, Kontext und Formatvorgaben.
- **[PROMPT VERSIONS](endpoints/prompts.md)** (10 Calls) – Versionshistorie und Aktivierung von Prompt-Vorlagen.
- **[SOLUTION](endpoints/solution.md)** (3 Calls) – Dreistufige Problemlösung mit Aufgabenpräzisierung und Experten-Ranking.
- **[CUSTOM TOOLS](endpoints/tools.md)** (7 Calls) – Registrierung gekapselter HTTP- und CLI-Werkzeuge mit Platzhaltern.

## Alle 174 Endpunkte im Überblick

<details>
<summary>Komplette Endpunkt-Tabelle einblenden</summary>

<!-- Hier deine bestehende Tabelle aus docs/README.md (Zeilen GET / bis DELETE /api/cores/knowledge_core_verify) einfügen -->

</details>

Zurück zur [Projekt-Übersicht](../README.md).
