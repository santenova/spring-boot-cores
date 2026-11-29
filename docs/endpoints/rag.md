# RAG

Hits are traced back to the documents they came from, and the answer cites its sources by number.

2 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/rag/synthesize` | - | A cited answer over the hits of a search — the three lines below run as one block, and the tester sends the query with no hits, so it answers the empty-source case |
| POST | `/api/rag/chat` | - | Retrieval and synthesis in one call, optionally framed by a persona |

## The same calls as curl

```bash
# POST /api/rag/synthesize
curl -s -X POST "http://localhost:8080/api/search" -H 'Content-Type: application/json' -d '{"query":"microplastics in marine food webs and marine conservation","mode":"hybrid","k":5}' > /tmp/hits.json
jq -c '{query:"microplastics in marine food webs and marine conservation", hits:.hits}' /tmp/hits.json > /tmp/rag.json
curl -s -X POST "http://localhost:8080/api/rag/synthesize" -H 'Content-Type: application/json' -d @/tmp/rag.json

# POST /api/rag/chat
curl -s -X POST "http://localhost:8080/api/rag/chat" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","mode":"hybrid","k":5,"persona":"marine-biologist"}'
```

Back to the [reference index](../README.md).
