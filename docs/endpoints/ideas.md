# IDEA PIPELINE

One long list, three calls, one index. A run writes the idea list of a prompt into knowledge_network_ideas, a second call searches what that run stored, and a third expands every stored idea into its manifest, its requirements, its action document and its plan. Every record of all three stages lives in that one index, told apart by record_type and tied together by the idea id, so a plan always traces back to its idea, the search that found it and the run that wrote it. A prompt is versioned twice, with the two counters kept apart: run_version counts the runs of that prompt, so rerunning it writes version 2 beside version 1 and nothing earlier is overwritten, while evolution_generation counts the vital-list refinements a run belongs to and records the parent run and generation it came from. A batch that fails leaves everything before it stored and answers the index to resume from, and an expansion is written per idea, so a set that was cut short is continued rather than redone. A network turn that answers with manifests joins the same counter: it opens a new run version of its prompt, files the manifests as the ideas of that version with the project id they came from, and reports the version in its own answer.

10 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/network/ideas` | prompt, count, batch, from, model, categories, goals, conversation, runVersion | Write the idea list of one prompt: count ideas (a hundred by default) asked for in batches of tactical.ideas.batch, each filed under a stable idea id with the prompt fingerprint, the run version of that prompt and the evolution generation it belongs to. The answer carries the fingerprint, both version numbers, the ideas it wrote and whether the run is complete |
| POST | `/api/network/ideas (a rerun is a new version)` | prompt, evolve, parentRun, parentGeneration | The same prompt again: the run counter of that prompt moves to the next number and the ideas of the run before it stay where they are, so two runs of one prompt are compared rather than merged. A refinement of the vital list is its own layer: parentRun and parentGeneration record where it came from and take the generation after it, evolve takes the next generation of the prompt, and neither touches the run counter |
| POST | `/api/network/ideas (resume a run)` | prompt, from, count, runVersion | A run that stopped early answers next_index and complete false: send the same prompt with from set to that index and only the missing ideas are asked for, because every idea id is derived from the prompt, the versions and its place in the list - a resumed batch replaces its own records instead of adding a second copy |
| POST | `/api/network/ideas/search` | prompt or query, promptFingerprint, runVersion, generation, limit, engine | Search the ideas one run stored: the nearest persona of the index routes the query, its keywords are read, and the matches come back with their idea ids and are filed as a search record beside them, carrying the run version and the generation it searched. The search runs over that run only when runVersion is sent |
| POST | `/api/network/ideas/search (es-cli)` | query, engine=es-cli, limit | The same search through the es-cli tool, over the same index: the idea ids the CLI prints are read back from the cluster and filed as the same search record. A CLI that does not answer leaves the search to the cluster itself, and the record says which engine ran |
| POST | `/api/network/ideas/expand` | prompt or promptFingerprint, runVersion, generation, steps, limit, replace | Expand every idea of a run into its detail: a manifest, its requirements, an action document and a plan of steps points (a hundred by default), filed as an expansion record under the idea id. The answer counts what it expanded, what it skipped because the idea already had one, what failed and what it could not find, so the same call resumes a set that was cut short |
| POST | `/api/network/ideas/expand (named ideas)` | ids, steps, replace | Expand exactly the ideas a search returned, by id: the ids of one search record are what this call is given, and replace true rewrites a detail that is already stored |
| GET | `/api/network/ideas` | promptFingerprint, runVersion, generation, recordType, stage, ideaId, query, limit | The records of the pipeline, newest first: filter by prompt fingerprint, run version, evolution generation, record type (run, idea, search, expansion), stage or idea id, and read a text with query |
| GET | `/api/network/ideas/versions` | prompt or promptFingerprint | Every run version of one prompt with its parent lineage, its status and how many ideas and expansions it holds, and the generations those runs belong to - the two counters side by side, which is what a rerun or a refinement is compared with, and what the Idea family tree on the documentation page draws |
| GET | `/api/network/ideas/{id}` | - | One idea with its lineage: the run it belongs to, every search that matched it and its expansion, so a plan reads back with the idea and the run it came from |

## The same calls as curl

```bash
# POST /api/network/ideas
curl -s -X POST "http://localhost:8080/api/network/ideas" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","count":100}'

# POST /api/network/ideas (a rerun is a new version)
curl -s -X POST "http://localhost:8080/api/network/ideas" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","evolve":true,"parentRun":1,"parentGeneration":0}'

# POST /api/network/ideas (resume a run)
curl -s -X POST "http://localhost:8080/api/network/ideas" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","from":51,"count":100,"runVersion":1}'

# POST /api/network/ideas/search
curl -s -X POST "http://localhost:8080/api/network/ideas/search" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","runVersion":1,"limit":10}'

# POST /api/network/ideas/search (es-cli)
curl -s -X POST "http://localhost:8080/api/network/ideas/search" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","engine":"es-cli","limit":10}'

# POST /api/network/ideas/expand
curl -s -X POST "http://localhost:8080/api/network/ideas/expand" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","runVersion":1,"steps":100}'

# POST /api/network/ideas/expand (named ideas)
curl -s -X POST "http://localhost:8080/api/network/ideas/expand" -H 'Content-Type: application/json' \
  -d '{"ids":["idea_fp_1a2b3c4d_v1_g0_001"],"steps":100,"replace":true}'

# GET /api/network/ideas
curl -s "http://localhost:8080/api/network/ideas?runVersion=1&recordType=idea&limit=100"

# GET /api/network/ideas/versions
curl -s "http://localhost:8080/api/network/ideas/versions?prompt=microplastics in marine food webs and marine conservation"

# GET /api/network/ideas/{id}
curl -s "http://localhost:8080/api/network/ideas/idea_fp_1a2b3c4d_v1_g0_001"
```

Back to the [reference index](../README.md).
