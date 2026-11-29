# tactical-core API reference

Every endpoint the service answers, as Markdown: 118 calls in 14 areas, one file per area. The same catalog feeds the documentation page at `http://localhost:8080/` and the copy-paste sheet at `/api/help`, so the three can never disagree.

- **Base URL** - `http://localhost:8080` unless a command names another host.
- **Keys** - with `tactical.security.enabled` on, every `/api` call carries a key in `X-API-Key` or as `Authorization: Bearer`. An unknown or missing key answers 401, a key over its per-minute rate answers 429. The documentation page, the chat page, `/api/health`, `/api/help` and the telemetry socket stay open.
- **Errors** - a flat `{"error":"..."}` with the HTTP status, except the conversation endpoints, which answer the OpenAI envelope (`error` with `message`, `type`, `param` and `code`).
- **Bodies** - JSON, except a multipart upload; every option of a file import is also readable from the query string, so a long request can be posted either way.
- **Streams** - `POST /api/chat/stream` and the two streamed imports answer SSE `data:` frames; `WS /ws/telemetry` answers one `telemetry.event` frame per completed model call.
- **Budgets** - a daily token cap per endpoint warns or refuses with 429, and the spend is shown beside the totals in `/api/llm/usage` and `/api/telemetry`.

## The areas

| Area | Calls | What it covers |
| --- | --- | --- |
| [INSTALLATION](endpoints/install.md) | 5 | Does the service answer, and does it see both dependencies? |
| [API KEYS](endpoints/keys.md) | 3 | Who may call the service. Off by default; with tactical.security.enabled on, every /api call needs a key over X-API-Key or Authorization: Bearer, each key is limited per minute, and the key id is named in every usage... |
| [LLM ENDPOINTS](endpoints/llm.md) | 8 | Every OpenAI-compatible host the service can talk to, one entry each and exactly one active. |
| [PIPELINES](endpoints/pipeline.md) | 14 | A pipeline is a JSON document in knowledge_pipelines: an ordered list of searches, tag counts, cited answers, model passes, embedding benchmarks, directory imports and core ingests. |
| [FILE INGESTION](endpoints/ingest.md) | 24 | A file becomes an index: its records are read, the mapping inferred, every record bulk indexed. |
| [SEARCH & INSIGHT](endpoints/search.md) | 6 | One body, three retrieval modes, then the two insight passes over the hits a search returned. |
| [RAG](endpoints/rag.md) | 2 | Hits are traced back to the documents they came from, and the answer cites its sources by number. |
| [CHAT & PERSONAS](endpoints/chat.md) | 15 | A persona is imported or defined once, then named in the body; the answer reports which one framed it. |
| [TEXT TRANSFORMS](endpoints/text.md) | 12 | One endpoint, four modes, and named passes inside each: grammar, consistency, formatting, clarity and bias for correction; direct and transcreation for translation; concise, expand, flow, vocabulary and SEO for... |
| [PROMPT ENHANCEMENT](endpoints/prompt.md) | 5 | One rough prompt in, one prompt a model can act on out: the role, the context, the constraints and the format, plus what was added. |
| [SOLUTION](endpoints/solution.md) | 4 | A task in, a solution out, as a pipeline of three steps: the task is sharpened, the expertise areas it needs are ranked across the persona registry, and the answer is written in the voice that fits. |
| [PROMPT VERSIONS](endpoints/prompts.md) | 10 | A prompt is a stored template with a history: every revision is kept in the order it was written, one is marked active, and the active one is what a caller gets when it names no version. |
| [INDICE SCROLLING](endpoints/scroll.md) | 4 | A whole index read a page at a time. from/size stops at ten thousand documents; a scroll does not, because the cluster holds a cursor and hands out one page per call from a single snapshot. Open it, ask it for pages... |
| [CORES, EXPORT & REPORTS](endpoints/cores.md) | 6 | The vector field can be repaired on an existing core; the export leaves the vector out on purpose. |

## Every endpoint at a glance

| Method | Path | Area |
| --- | --- | --- |
| GET | `/` | [INSTALLATION](endpoints/install.md) |
| GET | `/chat` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/health` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/models` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/help` | [INSTALLATION](endpoints/install.md) |
| GET | `/api/keys` | [API KEYS](endpoints/keys.md) |
| POST | `/api/keys` | [API KEYS](endpoints/keys.md) |
| DELETE | `/api/keys/{id}` | [API KEYS](endpoints/keys.md) |
| GET | `/api/llm/endpoints` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/endpoints` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/llm/usage` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/telemetry` | [LLM ENDPOINTS](endpoints/llm.md) |
| WS | `/ws/telemetry` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/endpoints/{id}/activate` | [LLM ENDPOINTS](endpoints/llm.md) |
| DELETE | `/api/llm/endpoints/{id}` | [LLM ENDPOINTS](endpoints/llm.md) |
| POST | `/api/llm/embeddings/benchmark` | [LLM ENDPOINTS](endpoints/llm.md) |
| GET | `/api/pipeline` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/components` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/seed` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/{id}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline` | [PIPELINES](endpoints/pipeline.md) |
| PUT | `/api/pipeline/{id}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/{id}/steps` | [PIPELINES](endpoints/pipeline.md) |
| DELETE | `/api/pipeline/{id}/steps/{stepId}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/{id}/run` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/pipeline/{id}/schedule` | [PIPELINES](endpoints/pipeline.md) |
| DELETE | `/api/pipeline/{id}/schedule` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/{id}/runs` | [PIPELINES](endpoints/pipeline.md) |
| GET | `/api/pipeline/runs` | [PIPELINES](endpoints/pipeline.md) |
| DELETE | `/api/pipeline/{id}` | [PIPELINES](endpoints/pipeline.md) |
| POST | `/api/ingest/http` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/http?stream=false` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?dryRun=true` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?include=…&idField=…` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?append=true` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file (piped body)` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?embed=…&densevector=…` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file?array=…` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/file (own mapping)` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/imports` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/jobs` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/jobs` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/jobs/{id}` | [FILE INGESTION](endpoints/ingest.md) |
| DELETE | `/api/ingest/jobs/{id}` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/log` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/samples/import` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/samples/import-quotes` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/s3` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/s3?stream=false` | [FILE INGESTION](endpoints/ingest.md) |
| GET | `/api/ingest/s3/profiles` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/ingest/s3/profiles` | [FILE INGESTION](endpoints/ingest.md) |
| DELETE | `/api/ingest/s3/profiles/{id}` | [FILE INGESTION](endpoints/ingest.md) |
| POST | `/api/search` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search (knn)` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search (hybrid)` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/tags` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/summary` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/search/keywords` | [SEARCH & INSIGHT](endpoints/search.md) |
| POST | `/api/rag/synthesize` | [RAG](endpoints/rag.md) |
| POST | `/api/rag/chat` | [RAG](endpoints/rag.md) |
| POST | `/api/personas` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/stream` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation (explicit persona)` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/chat/conversation` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation (multi-turn, persona Marine Biologist)` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/chat/conversation/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/chat/conversation/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| DELETE | `/api/chat/conversation/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/personas/import` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/personas` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/personas/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| DELETE | `/api/personas/{id}` | [CHAT & PERSONAS](endpoints/chat.md) |
| POST | `/api/personas/route` | [CHAT & PERSONAS](endpoints/chat.md) |
| GET | `/api/text/modes` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (correct)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (translate)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (improve)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (correct, bias)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (correct, consistency)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (translate, transcreation)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (improve, seo)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation, audience)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation, hooks)` | [TEXT TRANSFORMS](endpoints/text.md) |
| POST | `/api/text/transform (variation, format)` | [TEXT TRANSFORMS](endpoints/text.md) |
| GET | `/api/prompt/styles` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/enhance` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/enhance (detailed)` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/enhance (concise)` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/prompt/expand` | [PROMPT ENHANCEMENT](endpoints/prompt.md) |
| POST | `/api/solution` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/solution (detailed)` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/solution (blank task)` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/solution (style, not translation)` | [SOLUTION](endpoints/solution.md) |
| POST | `/api/prompts` | [PROMPT VERSIONS](endpoints/prompts.md) |
| POST | `/api/prompts/{id}/versions` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}/versions` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}/versions/{version}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}/active` | [PROMPT VERSIONS](endpoints/prompts.md) |
| POST | `/api/prompts/{id}/activate` | [PROMPT VERSIONS](endpoints/prompts.md) |
| PUT | `/api/prompts/{id}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts` | [PROMPT VERSIONS](endpoints/prompts.md) |
| GET | `/api/prompts/{id}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| DELETE | `/api/prompts/{id}` | [PROMPT VERSIONS](endpoints/prompts.md) |
| POST | `/api/scroll` | [INDICE SCROLLING](endpoints/scroll.md) |
| POST | `/api/scroll (query)` | [INDICE SCROLLING](endpoints/scroll.md) |
| POST | `/api/scroll/next` | [INDICE SCROLLING](endpoints/scroll.md) |
| POST | `/api/scroll/clear` | [INDICE SCROLLING](endpoints/scroll.md) |
| GET | `/api/cores` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| GET | `/api/cores/verify/mapping` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| POST | `/api/cores/verify/mapping` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| GET | `/api/export/cores/verify` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| GET | `/api/reports/overview` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |
| DELETE | `/api/cores/knowledge_core_verify` | [CORES, EXPORT & REPORTS](endpoints/cores.md) |

Back to the [project README](../README.md).
