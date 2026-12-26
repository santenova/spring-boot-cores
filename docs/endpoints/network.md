# PERSONA NETWORK

One request that no single context window can hold. The conversation is summarised, the turns that share a term with the request are retrieved, a prompt longer than the chunk size is summarised section by section, the request is planned into bounded subtasks, the personas the plan names answer them in sequence or in parallel, and every answer leaves a short handoff that the steps depending on it and the coordinator read. Persona exchanges are published on /ws/telemetry as network.handoff and network.turn events, never as conversation messages. The conversation endpoints run this network by default; network=false answers a turn in one voice again. Every completed turn is filed in knowledge_network_turns under the key of the prompt it answered, so when the coordinator answers a request that has been through the network before, the turn reports how that earlier run performed: how many runs, how long it took, how many characters and tokens it produced and the score the genetic layer gave it.

5 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/network/chat` | prompt or messages, persona, model, budgetChars, chunkChars, conversation | One prompt answered by the network: the plan, every handoff, the merged answer, the size of the context it was built from, the duration of every segment (context, chunking, selection, plan, evolution, one per persona, synthesis, summary, state, scoring, history) and, when the same prompt was processed before, how that run performed (previous.runs, lastTookMs, lastChars, lastTokens, lastScore) |
| POST | `/api/network/chat (a long request)` | chunkChars, budgetChars | A request longer than chunkChars is summarised section by section before it is planned, and budgetChars bounds every call the network assembles, so the request length and the history length stop being the limit |
| POST | `/api/network/chat (continued)` | conversation, messages | The same conversation again: the running summary and the handoffs of the turn before are read back by conversation id, so a follow-up is planned with the thread in mind |
| GET | `/api/network/state/{conversation}` | - | What the network keeps for one conversation: the folded summary, the last plan and the last handoffs |
| GET | `/api/network/genomes` | fingerprint, limit | The genetic layer: the settings it runs on (on or off, the mutation percent, the vital min and max, the population, the target length and the success threshold) and every stored genome with its vital personas, its moderator, its division, its score and the messages, characters and tokens it produced |

## The same calls as curl

```bash
# POST /api/network/chat
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'

# POST /api/network/chat (a long request)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation","chunkChars":2000,"budgetChars":4000}'

# POST /api/network/chat (continued)
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"conversation":"conv_sample","messages":[{"role":"user","content":"microplastics in marine food webs and marine conservation"}]}'

# GET /api/network/state/{conversation}
curl -s "http://localhost:8080/api/network/state/conv_sample"

# GET /api/network/genomes
curl -s "http://localhost:8080/api/network/genomes?limit=20"
```

Back to the [reference index](../README.md).
