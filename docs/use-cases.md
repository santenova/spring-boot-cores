# tactical-core use cases

What this service is good for. Every case below is read off what the README already promises -
cited retrieval, personas, the persona network, versioned ideas, scheduled pipelines, ingestion from
files and urls and S3, per-key limits, a daily cap per host, a local model host - and says which
calls carry it and what has to be true before it ships.

Nothing here needs new code. Each case is a different answer to two questions: whose documents are
these, and who is allowed to ask.

## The four moves behind every case

| Move | The calls | What it gives you |
| --- | --- | --- |
| put the documents in | POST /api/ingest, /api/ingest/file, /api/ingest/http, /api/ingest/s3, /api/ingest/jobs | one core per subject, built from an index, a file, a url or a bucket, with a relevance pass that drops what is not about the subject |
| find the right ones | POST /api/search, /api/search/tags | BM25, kNN or both fused, scoped by core or by tag |
| answer with citations | POST /api/rag/chat, /api/rag/synthesize, POST /api/chat | the full source behind every hit is read, and the answer names the sources by number |
| keep it visible | /api/keys, /api/llm/usage, /api/telemetry, WS /ws/telemetry, /api/session/* | who called, what it cost, which host answered, and who was let in |

A case that skips the fourth move is a demo. The ones below are written for the fourth move.

## At a glance

| Use case | Who it is for | The job it replaces | The calls that carry it |
| --- | --- | --- | --- |
| Cited research desk | consultancies, analyst teams, in-house research | a junior reading a document set and writing it up | ingest, search, rag/chat, export |
| On-premise assistant | public sector, health, legal, any air-gapped site | a vendor SaaS that cannot be allowed to see the documents | ingest, chat, session, keys, telemetry |
| Bid and proposal writing | agencies, bid teams | rewriting the last winning proposal by hand | personas, prompts with versions, text/transform, rag/chat |
| Programme and innovation design | foundations, NGOs, innovation units | a workshop that produces ideas nobody expands | network/ideas, ideas/search, ideas/expand, projects |
| Multi-specialist advisory | professional services | a partner assembling four specialists for one answer | network/chat, network/log, personas |
| Support and internal help desk | operations, support teams | the same three questions answered by a person each time | ingest, chat with a persona, keys, usage |
| Evidence monitoring | compliance, policy, market watch | a person re-running the same search every morning | pipeline schedules, pipeline runs, reports, exports |
| Document intake | back office, data teams | a script per file shape, and no record of what landed | ingest/file, ingest/http, ingest/log, ingest/imports |
| Internal AI gateway | platform teams serving other teams | every team wiring its own model key and its own spend | keys, rate limit, daily caps, telemetry, the API page |
| Model and host procurement | whoever pays for inference | choosing a host on a vendor benchmark | llm/speed-test, embeddings/benchmark, llm/fastest, schedules |

## Cited research desk

The ask: here are four hundred documents, tell me what they say about one question, and show me
where each sentence came from.

The flow: POST /api/ingest/file for the document set, POST /api/rag/chat with mode hybrid for the
question, and GET /api/export/cores/{name} when the answer has to travel with its evidence. The
answer cites by number, so the reader can open the source instead of trusting the paragraph.

Why this service: the retrieval is the three modes and the fusion is RRF, so a question phrased
differently from the document still lands; and the synthesis reads the original document rather
than the stored snippet, so the citation holds.

Before it ships: the embedding model pulled (ollama pull nomic-embed-text), the core ingested with
embed true, and the reader told what a citation number means.

## On-premise assistant

The ask: the same assistant, but no document and no prompt leaves the building.

The flow: the compose stack with Ollama on the host or on the card (./start.sh --gpu), the session
gateway on (./start.sh --auth), one key per team, a daily cap per host, and /api/telemetry for what
was spent. The chat page at /chat is the whole UI.

Why this service: every model call goes to an OpenAI-compatible host you name, so the host can be
this machine; nginx puts the login in front of the API and of /v1 alike, and the key filter refuses
a call with no key when SECURITY_ENABLED is true.

Before it ships: the realm seeded (scripts/keycloak-seed.sh), the cap decided, and a backup of the
two volumes that hold the indices and the models.

## Bid and proposal writing

The ask: a response to a tender in the client's own voice, built from what we have already won.

The flow: ingest the past proposals, define a persona per client voice, POST /api/prompt/enhance on
the brief, POST /api/text/transform for the register the tender asks for, POST /api/solution when
the answer needs a ten point agenda, and POST /api/rag/chat with the persona for the sections that
must cite precedent. Prompt revisions are stored and rolled back, so a house style is versioned
rather than remembered.

Why this service: a persona is a registry entry plus one body field, and the prompt surface keeps
its own history - the two things a bid team argues about.

Before it ships: the persona written for the client's voice, and the past proposals ingested as a
core of their own rather than mixed into everything.

## Programme and innovation design

The ask: twenty ideas for a programme, each one expanded into a plan somebody could fund.

The flow: POST /api/network/ideas writes a batch under a run version, POST
/api/network/ideas/search reads one run back, and POST /api/network/ideas/expand turns an idea into
requirements, first moves and an action list. POST /api/network/chat answers a win-win request with
manifests of twenty actions each, and GET /api/projects lists them.

Why this service: the ideas are versioned and searched rather than printed, so a second pass
refines a run instead of starting again, and the expansion is the part a workshop never gets to.

Before it ships: a model that can hold a JSON shape (qwen3 or llama3 from the pull job), and one
run read end to end before it is put in front of a funder.

## Multi-specialist advisory

The ask: one question that no single expert answers - a monitoring plan needs a marine biologist, a
budget person and someone who knows the local fishery.

The flow: POST /api/network/chat plans the request into subtasks, routes each to the persona fitted
to it, runs them in sequence or in parallel and merges the answers; GET /api/network/log is the
working paper - the plan, each persona's prompt and answer, the merge - and GET
/api/network/state/{conversation} holds the summary.

Why this service: the trail is the deliverable's audit, and the turn runs on the fastest host the
speed test found, so a slow active host does not decide the latency.

Before it ships: the personas written and routed (POST /api/personas, POST /api/personas/route), and
the merge read for tone - it is a model call, not a template.

## Support and internal help desk

The ask: the same questions, answered the same way, with the runbook behind the answer.

The flow: ingest the runbooks, the resolved tickets and the release notes, POST /api/chat with a
support persona for the reply, one key per channel, and GET /api/llm/usage to see what a hundred
tickets cost.

Why this service: the relevance pass keeps a ticket about a different product out of the context,
and the per-key limits stop one integration from spending the month's budget in an hour.

Before it ships: the runbooks ingested per product as separate cores, and a rule for what the
assistant must escalate rather than answer.

## Evidence monitoring

The ask: the same question every morning, and a note when the answer changed.

The flow: a pipeline of search, rerank, llm and transform, scheduled with POST
/api/pipeline/{id}/schedule; each run is stored and diffed against the run before it, so the change
is the output. The seeded benchmark pipelines show the schedule already switched on at one hour.

Why this service: the diff between two runs is stored, not recomputed, and a pipeline is a stored
chain rather than a cron job with a script nobody can read.

Before it ships: the pipeline built from the components (GET /api/pipeline/components) and run by
hand once, so the first scheduled run is not the first run.

## Document intake

The ask: whatever the team drops in - a CSV export, a JSON dump, a file at a url - lands in the
right index, typed sensibly, with a record of what happened.

The flow: POST /api/ingest/file with dryRun=true first, which answers the mapping and writes
nothing; then the real import, with array, include, exclude, idField, append and idMode=create as
the shape needs. POST /api/ingest/http for a file that lives at an address, /api/ingest/s3 for a
bucket. GET /api/ingest/log and /api/ingest/imports are the ledger.

Why this service: the mapping is inferred from the records themselves - prose becomes text with a
keyword subfield, identity fields open the mapping - and a dry run costs nothing.

Before it ships: the multipart limit raised if the files are large, and one dry run read by the
person who owns the data before anything is written.

## Internal AI gateway

The ask: four teams want a model, one budget, and nobody wants to be the person who explains the
invoice.

The flow: one key per team from POST /api/keys, SECURITY_RATE_LIMIT for calls per minute, a daily
cap per endpoint, GET /api/llm/usage and the telemetry socket for spend, and the documentation page
at / plus Swagger UI for onboarding - so a team integrates from the catalog instead of asking.

Why this service: the key that made a call is on the usage record, and the cap is per endpoint, so
one team's spike cannot take the model away from another's.

Before it ships: SECURITY_ENABLED true, the caps decided per host, and a written rule for who holds
an admin key.

## Model and host procurement

The ask: which host, which chat model and which embedding model, decided on this machine's numbers.

The flow: POST /api/llm/speed-test ranks the hosts on one probe each, POST
/api/llm/embeddings/benchmark times every embedding model in the index, GET /api/llm/fastest reads
the ranking without running a test, and the two benchmark pipelines are scheduled hourly so the
numbers stay current. POST /api/llm/route answers one prompt on the winner.

Why this service: the ranking is the probe alone and the chat history is reported beside it, never
scored into it, so the order means what it says.

Before it ships: the hosts in the index with the models they actually serve, and the run done on
the machine that will serve the traffic rather than on a laptop.

## Choosing between them

Start with the cited research desk. It is four calls, no persona, no schedule, and it proves the
ingest, the retrieval and the synthesis on your own documents in an afternoon.

Then add the one move the case needs: a persona for voice, the network for specialities, a schedule
for anything that repeats, keys and caps the moment a second person or a second team touches it.

---

Back to the [documentation index](README.md), or the [project README](../README.md).
