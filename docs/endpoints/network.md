# PERSONA NETWORK

One request that no single context window can hold. The conversation is summarised, the turns that share a term with the request are retrieved, a prompt longer than the chunk size is summarised section by section, the request is planned into bounded subtasks, the personas the plan names answer them in sequence or in parallel, and every answer leaves a short handoff that the steps depending on it and the coordinator read. Persona exchanges are published on /ws/telemetry as network.handoff and network.turn events, never as conversation messages. The conversation endpoints run this network by default; network=false answers a turn in one voice again. Every completed turn is filed in knowledge_network_turns under the key of the prompt it answered, so when the coordinator answers a request that has been through the network before, the turn reports how that earlier run performed: how many runs, how long it took, how many characters and tokens it produced and the score the genetic layer gave it. A request that asks for win-win situations is answered with the projects themselves: as many manifests as it names (three by default), each with its requirements, its first moves, its actions and its summary, filed in knowledge_projects and announced in knowledge_network_log under the turn. The subject comes from the request too: categories and goals are sent as fields or stated in its text, and frame every manifest. A request may also bind a custom tool to one subtask, or let a step name one from the registry itself; the tool runs for that subtask only and its run is logged. The vital list - the personas a turn may draw on - is built per request from the persona index and holds up to tactical.network.vital-list entries, a hundred by default.

15 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/network/chat` | prompt or messages, persona, model, endpoint, budgetChars, chunkChars, conversation, categories, goals, tools | One prompt answered by the network: the plan, every handoff, the merged answer, the host the turn ran on, the size of the context it was built from, the duration of every segment (context, chunking, selection, plan, evolution, one per persona, synthesis, projects, summary, state, scoring, history) and, when the same prompt was processed before, how that run performed (previous.runs, lastTookMs, lastChars, lastTokens, lastScore). The whole turn - the plan, every step, the merge and the summaries - runs on the fastest host the speed test found, never on a slow host just because it is the active one; endpoint pins it to one host instead. A prompt that asks for win-win situations answers with the manifests as well: projects holds as many as the prompt names (three by default), each with its partnership, its win-win, its requirements, its first moves, its actions and its summary, and answer becomes the overall summary over them. The answer also carries the version of the ideas it belongs to - prompt_fingerprint, run_version and evolution_generation: a turn that produced manifests opens a new run version of that prompt and files them in knowledge_network_ideas under it, so a rerun is a version beside the one before it rather than over it, and a turn that produced none reports the version its prompt already has |
| POST | `/api/network/chat (host)` | prompt, endpoint (an id from GET /api/llm/endpoints), model | Which host a turn runs on: the fastest host of the index by default, from the ranking the speed test keeps (re-tested when it is stale), and the id the body names in endpoint when a run has to be pinned to one host. The whole turn - the plan, every step, the merge and the summaries - uses that one host, the answer reports it in endpoint, and the usage log files each of its calls under it |
| POST | `/api/network/chat (vital list)` | prompt, persona, model | The vital list - the personas a turn may draw on - is built per request from the persona index and holds up to tactical.network.vital-list entries, a hundred by default: nearest first, never fewer than two, never more than the registry holds. The planner reads the first tactical.network.max-personas * 2 of them, and the plan entry of the log carries the whole list |
| POST | `/api/network/chat (pass rules)` | prompt, persona, model | A step is passed on under one rule: a persona that finds the step needs an expertise it does not have, evidence it was not given, or is really several steps ends its answer with a PASS line naming the voice that should take it and why, and a complex step - a long title or one that reads two other steps - whose answer comes back under tactical.network.pass-chars is passed to the next voice of the vital list on its own. A step passes at most tactical.network.max-passes times, never to the voice that just answered, and only to a persona the vital list already holds; the pass, its reason and who took it are written into knowledge_network_log beside the step, and the handoff names the voice that actually answered |
| POST | `/api/network/chat (document references)` | prompt, persona, model | A step does not repeat what is already stored: the turn offers its personas the nearest documents the cores hold (tactical.network.documents, five by default) as index/id, title and a short snippet, and a persona may answer short and end with a REFS line naming the documents it used. The REFS line is taken out of the answer and written into knowledge_network_log beside the step, and the coordinator reads those documents from the cluster itself before it merges - at most eight, clipped - so a cited document is read once instead of quoted by every step. A turn whose cores hold nothing, or whose cluster does not answer, runs without documents |
| POST | `/api/network/chat (a tool on one subtask)` | prompt, tools: [{subtask, tool, args}] | One custom tool bound to one subtask: tools names the step - by its id, its title or its persona - the tool id and the args its run fills in. The tool runs for that subtask only, its output is handed to the persona answering it, and the tool, its args, its status and its output are written into knowledge_network_log under the turn. A step that needs live data may also name a tool from the registry itself; an explicit binding always wins. The es-cli tool keeps the read-only restrictions of its wrapper |
| POST | `/api/network/chat (a long request)` | chunkChars, budgetChars | A request longer than chunkChars is summarised section by section before it is planned, and budgetChars bounds every call the network assembles, so the request length and the history length stop being the limit |
| POST | `/api/network/chat (continued)` | conversation, messages | The same conversation again: the running summary and the handoffs of the turn before are read back by conversation id, so a follow-up is planned with the thread in mind |
| POST | `/api/network/chat (win-win projects)` | prompt, persona, model | A prompt that asks for win-win situations - a partnership someone could create - is answered with the projects themselves, as many as the prompt names: "list 3 win win situations ... with a 20 point action document" is three manifests of twenty actions, while a prompt that names no number gets tactical.projects.count and tactical.projects.actions. Each manifest carries who partners with whom, what each side gains, what has to be in place, the first moves, its actions in the order they happen and a summary, closed by an overall summary as the answer. Every project is filed in knowledge_projects under a stable id and announced in knowledge_network_log under the turn |
| POST | `/api/network/chat (categories and goals)` | prompt, categories, goals, persona, model | The subject of the manifests is part of the request: categories and goals are sent as fields, or stated in the prompt itself ("categories: tourism, fisheries", "goals: cut plastic intake by half"), and both are accepted together. Whatever was given is put in front of every call the manifests are written from - the sketch and each project - so the projects are written for that subject rather than a fixed one, and each stored project carries the categories and goals it was written for. A request that names only categories or goals is answered with manifests too |
| GET | `/api/projects` | limit | Every project manifest that was produced, newest first, in the OpenAI list envelope: title, partnership, win_win, requirements, start, the twenty actions, actions_count, the summary, the persona that wrote it and the turn it came from |
| GET | `/api/projects/{id}` | - | One project by its id, with everything it carries; 404 when it is not stored |
| GET | `/api/network/state/{conversation}` | - | What the network keeps for one conversation: the folded summary, the last plan and the last handoffs |
| GET | `/api/network/log` | conversation, kind, turn, limit | Everything that crossed the network, out of knowledge_network_log: one document per event, all carrying the same turn id - request (the user turn as it arrived), chunk (each batch a long request was cut into), assembled (what the personas were actually given), plan (the subtasks with the vital list and the moderator), persona (one per persona: its prompt and its answer), synthesis (the merge), project (one per manifest, with its id, its win-win and its action count), projects (the overall summary over them) and response (the answer with its timings). Newest first; filter with conversation, kind, turn and limit |
| GET | `/api/network/genomes` | fingerprint, limit | The genetic layer: the settings it runs on (on or off, the mutation percent, the vital min and max, the population, the target length and the success threshold) and every stored genome with its vital personas, its moderator, its division, its score and the messages, characters and tokens it produced |

## The same calls as curl

```bash
# POST /api/network/chat
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'

# POST /api/network/chat (host)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","endpoint":"ollama-host"}'

# POST /api/network/chat (vital list)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'

# POST /api/network/chat (pass rules)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'

# POST /api/network/chat (document references)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'

# POST /api/network/chat (a tool on one subtask)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","tools":[{"subtask":"t1","tool":"es-cli","args":{"args":"-i knowledge_core_verify -q \"microplastics in marine food webs and marine conservation\" --dry-run"}}]}'

# POST /api/network/chat (a long request)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","chunkChars":2000,"budgetChars":4000}'

# POST /api/network/chat (continued)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"conversation":"conv_sample","messages":[{"role":"user","content":"microplastics in marine food webs and marine conservation"}]}'

# POST /api/network/chat (win-win projects)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'

# POST /api/network/chat (categories and goals)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"list 3 win win situations","categories":["tourism","fisheries"],"goals":["cut plastic intake by half"]}'

# GET /api/projects
curl -s "http://localhost:8080/api/projects?limit=10"

# GET /api/projects/{id}
curl -s "http://localhost:8080/api/projects/proj_1a2b3c4d_24"

# GET /api/network/state/{conversation}
curl -s "http://localhost:8080/api/network/state/conv_sample"

# GET /api/network/log
curl -s "http://localhost:8080/api/network/log?kind=persona&limit=50"

# GET /api/network/genomes
curl -s "http://localhost:8080/api/network/genomes?limit=20"
```

Back to the [reference index](../README.md).
