# tactical-core documentation

The [project README](../README.md) covers building, running and operating the service,
[architecture.md](architecture.md) draws how the pieces fit, and [use-cases.md](use-cases.md) says
what the service is good for. This folder is the API reference: 180
calls in 21 areas, one file per area, plus every call in one file. The same catalog
feeds the documentation page at `http://localhost:8080/` and the JSON help document at `/api/help`, so
the three can never disagree.

## Menu

- [Architecture](architecture.md) - the diagrams: the stack, search and ingest, routing, the tools,
  the overlays, the session gateway, the network, ideas and pipelines
- [Use cases](use-cases.md) - what the service is good for, the calls that carry each case and what
  it needs before it ships
- [Full API reference](endpoints/full-api-reference.md) - every call, the conventions and the
  at-a-glance table in one file
- [INSTALLATION](endpoints/install.md) - 7 calls
- [API KEYS](endpoints/keys.md) - 3 calls
- [LLM ENDPOINTS](endpoints/llm.md) - 11 calls
- [PIPELINES](endpoints/pipeline.md) - 14 calls
- [FILE INGESTION](endpoints/ingest.md) - 25 calls
- [SEARCH & INSIGHT](endpoints/search.md) - 9 calls
- [RAG](endpoints/rag.md) - 2 calls
- [QUEUES](endpoints/queue.md) - 6 calls
- [CHAT & PERSONAS](endpoints/chat.md) - 16 calls
- [PERSONA NETWORK](endpoints/network.md) - 15 calls
- [IDEA PIPELINE](endpoints/ideas.md) - 10 calls
- [GENETIC SELECTION](endpoints/evolve.md) - 2 calls
- [TEXT TRANSFORMS](endpoints/text.md) - 12 calls
- [PROMPT ENHANCEMENT](endpoints/prompt.md) - 5 calls
- [SOLUTION](endpoints/solution.md) - 3 calls
- [PROMPT VERSIONS](endpoints/prompts.md) - 10 calls
- [INDICE SCROLLING](endpoints/scroll.md) - 4 calls
- [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) - 9 calls
- [WEB SEARCH](endpoints/websearch.md) - 3 calls
- [CUSTOM TOOLS](endpoints/tools.md) - 8 calls
- [CORES, EXPORT & REPORTS](endpoints/cores.md) - 6 calls

## The areas

| Area | Calls | What it covers |
| --- | --- | --- |
| [INSTALLATION](endpoints/install.md) | 7 | Does the service answer, does it see both dependencies, and where are they? Every answer names the LLM host and the Elasticsearch host it talks to. |
| [API KEYS](endpoints/keys.md) | 3 | Who may call the service. Off by default; with tactical.security.enabled on, every /api call needs a key over X-API-Key or Authorization: Bearer, each key is limited per minute, and the key id is named in every usage... |
| [LLM ENDPOINTS](endpoints/llm.md) | 11 | Every OpenAI-compatible host the service can talk to, one entry each and exactly one active. |
| [PIPELINES](endpoints/pipeline.md) | 14 | A pipeline is a JSON document in knowledge_pipelines: an ordered list of searches, tag counts, cited answers, model passes, embedding benchmarks, directory imports and core ingests. |
| [FILE INGESTION](endpoints/ingest.md) | 25 | A file becomes an index: its records are read, the mapping inferred, every record bulk indexed. |
| [SEARCH & INSIGHT](endpoints/search.md) | 9 | One body, three retrieval modes, then the five insight calls over the hits a search returned: a summary, the keywords to try next, the questions left open, the evidence gaps, and an inventory of what was retrieved. |
| [RAG](endpoints/rag.md) | 2 | Hits are traced back to the documents they came from, and the answer cites its sources by number. |
| [QUEUES](endpoints/queue.md) | 6 | A queue is a stored prompt and a list of strings: one model call per string, with the prompt in front of it. |
| [CHAT & PERSONAS](endpoints/chat.md) | 16 | A persona is imported or defined once, then named in the body; the answer reports which one framed it. |
| [PERSONA NETWORK](endpoints/network.md) | 15 | One request that no single context window can hold. |
| [IDEA PIPELINE](endpoints/ideas.md) | 10 | One long list, three calls, one index. A run writes the idea list of a prompt into knowledge_network_ideas, a second call searches what that run stored, and a third expands every stored idea into its manifest, its... |
| [GENETIC SELECTION](endpoints/evolve.md) | 2 | An isolated layer over the persona network: it evolves three genes - the vital personas, the moderator and the division of the request into subtasks - one generation per turn of a conversation with the same persona pool. |
| [TEXT TRANSFORMS](endpoints/text.md) | 12 | One endpoint, four modes, and named passes inside each: grammar, consistency, formatting, clarity and bias for correction; direct and transcreation for translation; concise, expand, flow, vocabulary and SEO for... |
| [PROMPT ENHANCEMENT](endpoints/prompt.md) | 5 | One rough prompt in, one prompt a model can act on out: the role, the context, the constraints and the format, plus what was added. |
| [SOLUTION](endpoints/solution.md) | 3 | A task in, a solution out, as a pipeline of three steps: the task is sharpened, the expertise areas it needs are ranked across the persona registry, and the answer is written in the voice that fits. |
| [PROMPT VERSIONS](endpoints/prompts.md) | 10 | A prompt is a stored template with a history: every revision is kept in the order it was written, one is marked active, and the active one is what a caller gets when it names no version. |
| [INDICE SCROLLING](endpoints/scroll.md) | 4 | A whole index read a page at a time. from/size stops at ten thousand documents; a scroll does not, because the cluster holds a cursor and hands out one page per call from a single snapshot. Open it, ask it for pages... |
| [SESSION GATEWAY (KEYCLOAK)](endpoints/session.md) | 9 | With tactical.session.enabled true every /api call needs a Keycloak login, and the key issued for that session is the credential: a browser carries it in an HttpOnly cookie, a client sends it as a bearer token. |
| [WEB SEARCH](endpoints/websearch.md) | 3 | One call, two free providers. ollama.com's web search answers first when a key is configured - it needs the API key of a free ollama.com account, set as OLLAMA_WEBSEARCH_KEY - and DuckDuckGo answers otherwise... |
| [CUSTOM TOOLS](endpoints/tools.md) | 8 | A small registry of named HTTP requests the API can make on its behalf: a method, a url, a few headers and a body, each able to carry a {{placeholder}} a run fills from its args. |
| [CORES, EXPORT & REPORTS](endpoints/cores.md) | 6 | The vector field can be repaired on an existing core; the export leaves the vector out on purpose. |

Back to the [project README](../README.md).
