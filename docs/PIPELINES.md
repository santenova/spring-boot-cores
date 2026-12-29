# Tactical Core Seeded Pipelines Catalog

A **Pipeline** in `tactical-core` is a stored, sequential chain of processing components (`search`, `rerank`, `llm`, `transform`, `benchmark`) where the output of each step feeds into the next. The service ships with **31 pre-seeded pipelines** covering retrieval, reranking, structured JSON extraction, gap analysis, and automated infrastructure benchmarking.

## Pipeline Execution Architecture

```mermaid
flowchart LR
    Input["POST /api/pipeline/{id}/run<br/>{query: '...'}"] --> Step1["Step 1: Retrieval / Tag / Probe<br/>(BM25, kNN, Hybrid RRF, Tags)"]
    Step1 --> Step2["Step 2: Optional Reranker / Filter<br/>(Term Reordering & Top-N Slice)"]
    Step2 --> Step3["Step 3: LLM Synthesis / Transform<br/>(Brief, Cited Answer, JSON Schema)"]
    Step3 --> Persist["Elasticsearch Run Store<br/>(Step Timings + Diff vs Prior Run)"]
```

---

## Complete Catalog of Seeded Pipelines (1–31)

### A. Core RAG & Synthesis Pipelines

| # | Pipeline ID | Step Chain & Behavior | Primary Use Case |
| :--- | :--- | :--- | :--- |
| **1** | `hybrid-cited-answer` | Hybrid RRF search -> Cited LLM answer | Shortest end-to-end grounded RAG query. |
| **2** | `bm25-brief` | Keyword (BM25) search -> Written brief over top 6 hits | Exact-term lookups where lexical matching matters most. |
| **6** | `full-spectrum` | BM25 search -> Hybrid search -> Single cited answer over both | Combining strict keyword hits with semantic RRF hits. |
| **9** | `wide-cited-answer` | 25-hit hybrid search -> Synthesize from top 12 sources | Broad research questions requiring wide context coverage. |
| **10** | `single-hit-brief` | 1 kNN hit -> 3-sentence summary | Lowest-latency, smallest LLM completion worth making. |
| **14** | `executive-summary` | Retrieval -> 3 sentences of findings + 1 next action | Concise decision-maker briefings. |
| **16** | `full-audit` | BM25 -> kNN -> Hybrid -> Cited answer (4 steps) | Comparing how each retrieval strategy contributes to the final answer. |
| **24** | `enhanced-brief` | Query sharpened into brief -> Hybrid search -> Cited answer | Improving ambiguous or under-specified user queries before retrieval. |
| **25** | `expertise-panel` | Query sharpened -> Expertise ranked -> Critique in top persona voice | Domain-expert review and critique of a topic. |
| **31** | `next-actions` | Cited answer -> 5 implied next actions (JSON) | Turning research findings directly into an actionable task list. |

### B. Reranking Pipelines

| # | Pipeline ID | Step Chain & Behavior | Primary Use Case |
| :--- | :--- | :--- | :--- |
| **20** | `reranked-cited-answer` | 20-hit hybrid net -> Rerank on query terms -> Answer from top 8 | High-precision RAG where initial recall is wide but context window is focused. |
| **21** | `reranked-brief` | 25-hit BM25 net -> Rerank -> Brief over top 6 | Filtering noisy keyword searches before summarization. |
| **22** | `rerank-only` | Wide search -> Reorder hits (no LLM or embedding call) | Fast, zero-generation relevance scoring and debugging. |
| **23** | `deep-audit` | BM25 -> kNN -> Hybrid -> Reranker -> Cited answer (5 steps) | Maximum-depth retrieval audit with post-fusion reranking. |
| **30** | `reranked-digest` | Tag counts -> Wide search -> Reranker -> One-page digest | Producing structured executive digests across categorized corpora. |

### C. Tag-Driven & Corpus Discovery Pipelines

| # | Pipeline ID | Step Chain & Behavior | Primary Use Case |
| :--- | :--- | :--- | :--- |
| **3** | `semantic-keywords` | Vector (kNN) search -> 5 related terms to try next (JSON) | Query expansion and semantic neighborhood exploration. |
| **4** | `tag-drilldown` | Interpret query as tag path -> Cited answer scoped inside tag | Hierarchical taxonomy navigation. |
| **5** | `tag-landscape` | Tag counts + hits -> Themes & coverage gaps analysis | High-level thematic mapping of a knowledge core. |
| **7** | `tags-only` | Tag counts aggregation only (no search, no LLM call) | Cheapest, fastest smoke test for Elasticsearch connectivity. |
| **8** | `retrieval-only` | BM25 and kNN side-by-side (no LLM completion) | Side-by-side lexical vs. semantic retrieval evaluation. |
| **11** | `tag-scoped-answer` | Tag counts -> Tag-scoped kNN search -> Cited answer | Restricting vector similarity search within a known category. |
| **26** | `tag-questions` | Tag counts -> Search inside tag path -> 5 questions (JSON) | Generating FAQ sets for a specific taxonomy branch. |
| **29** | `gap-analysis` | Tag counts + hits -> Topics the corpus never covers | Identifying missing documentation and knowledge blind spots. |

### D. Structured JSON Extraction Pipelines

| # | Pipeline ID | Step Chain & Behavior | Primary Use Case |
| :--- | :--- | :--- | :--- |
| **12** | `comparison-table` | Retrieval -> Where sources agree and differ (JSON table) | Automated cross-document consensus and conflict detection. |
| **13** | `evidence-json` | Retrieval -> Each claim mapped to source hit number (JSON) | Strict programmatic fact-checking and citation verification. |
| **15** | `question-set` | Retrieval -> 5 questions the sources can already answer (JSON) | Generating evaluation benchmarks from existing documents. |
| **27** | `risk-register` | Retrieval -> Risks with severity, evidence & mitigation (JSON) | Compliance, security, and operational risk extraction. |
| **28** | `timeline-brief` | Retrieval -> Chronological timeline of events (oldest first) | Historical reconstruction from timestamped or dated documents. |

### E. Infrastructure & Self-Optimization Pipelines

| # | Pipeline ID | Step Chain & Behavior | Schedule & Purpose |
| :--- | :--- | :--- | :--- |
| **17** | `embedding-benchmark` | Times every embedding model across registered LLM endpoints | **Pre-scheduled (1h):** Ranks embedding models fastest-first. |
| **18** | `ollama-speed-test` | Pings all Ollama endpoints, measures real latency & lists served models | **Pre-scheduled (1h):** Updates live endpoint speed rankings for `LlmRouter`. |
| **19** | `embed-then-ingest` | Activates fastest embedding model -> Builds two cores from topics | Automated end-to-end core provisioning using optimal hardware. |

---

## Managing & Customizing Pipelines

```bash
# 1. List all 31 seeded pipelines and inspect available building-block components
curl -s http://localhost:8080/api/pipeline
curl -s http://localhost:8080/api/pipeline/components

# 2. Run a pipeline on demand
curl -s -X POST http://localhost:8080/api/pipeline/hybrid-cited-answer/run   -H "Content-Type: application/json"   -d '{"query":"microplastics in marine food webs"}'

# 3. Append a custom step to an existing pipeline
curl -s -X POST http://localhost:8080/api/pipeline/hybrid-cited-answer/steps   -H "Content-Type: application/json"   -d '{"component":"llm.brief"}'

# 4. Schedule a pipeline to run every hour (3,600,000 ms) and inspect run-to-run diffs
curl -s -X POST http://localhost:8080/api/pipeline/embedding-benchmark/schedule   -H "Content-Type: application/json"   -d '{"enabled":true,"everyMs":3600000,"query":"microplastics in marine food webs"}'

curl -s "http://localhost:8080/api/pipeline/embedding-benchmark/runs?limit=5"

# 5. Disable a scheduled timer (e.g., turning off one of the pre-seeded hourly benchmarks)
curl -s -X DELETE http://localhost:8080/api/pipeline/embedding-benchmark/schedule
```
