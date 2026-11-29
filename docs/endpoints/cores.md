# CORES, EXPORT & REPORTS

The vector field can be repaired on an existing core; the export leaves the vector out on purpose.

6 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/cores` | - | Index, label, document count, vector readiness and width |
| GET | `/api/cores/verify/mapping` | - | The dense_vector field of one core, or 404 when it has none |
| POST | `/api/cores/verify/mapping` | - | Add the vector field to a core that predates embeddings |
| GET | `/api/export/cores/verify` | format (ndjson, csv), limit | A core as a file — swap format to csv for a header row and one document per line |
| GET | `/api/reports/overview` | - | Cores, documents, vectors, personas and ingest totals in one response |
| DELETE | `/api/cores/knowledge_core_verify` | - | Destructive: drops the core index and every document in it |

## The same calls as curl

```bash
# GET /api/cores
curl -s "http://localhost:8080/api/cores"

# GET /api/cores/verify/mapping
curl -s "http://localhost:8080/api/cores/verify/mapping"

# POST /api/cores/verify/mapping
curl -s -X POST "http://localhost:8080/api/cores/verify/mapping"

# GET /api/export/cores/verify
curl -s "http://localhost:8080/api/export/cores/verify?format=ndjson&limit=100" > core.ndjson

# GET /api/reports/overview
curl -s "http://localhost:8080/api/reports/overview"

# DELETE /api/cores/knowledge_core_verify
curl -s -X DELETE "http://localhost:8080/api/cores/knowledge_core_verify"
```

Back to the [reference index](../README.md).
