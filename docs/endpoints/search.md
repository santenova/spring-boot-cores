# SEARCH & INSIGHT

One body, three retrieval modes, then the five insight calls over the hits a search returned: a summary, the keywords to try next, the questions left open, the evidence gaps, and an inventory of what was retrieved. Every one of them runs the search itself when the body carries an empty hits array.

9 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/search` | query, mode, k, cores, tags | BM25 full text — swap mode to knn for vectors, hybrid for both fused with RRF |
| POST | `/api/search (knn)` | - | Dense vector search; a core without vectors degrades and says so in scopeNote |
| POST | `/api/search (hybrid)` | - | Both lists, fused by reciprocal rank — the input the RAG synthesis expects |
| POST | `/api/search/tags` | - | Tag and count pairs behind the navigation rail |
| POST | `/api/search/summary` | - | The hits grouped into themes, in plain prose and without citations; send the query with no hits and the search runs first |
| POST | `/api/search/keywords` | - | The keywords the findings never carried, each with a reason; an empty hits array searches first |
| POST | `/api/search/questions` | query, optional hits, limit and model | The questions the hits leave open, each with what its answer would settle; an empty hits array searches first |
| POST | `/api/search/gaps` | query, optional hits, limit and model | The evidence the set lacks — a figure, a date, a named method, a contrary finding, a second source — each with the query that would find it |
| POST | `/api/search/inventory` | query, optional hits and limit | What was retrieved, as a list: the total, the count per source index and per tag, and one row per document with the size of its text. No model call |

## The same calls as curl

```bash
# POST /api/search
curl -s -X POST "http://localhost:8080/api/search" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","mode":"text","k":5}'

# POST /api/search (knn)
curl -s -X POST "http://localhost:8080/api/search" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","mode":"knn","k":5}'

# POST /api/search (hybrid)
curl -s -X POST "http://localhost:8080/api/search" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","mode":"hybrid","k":5}'

# POST /api/search/tags
curl -s -X POST "http://localhost:8080/api/search/tags" -H 'Content-Type: application/json' \
  -d '{"cores":["knowledge_core_verify"]}'

# POST /api/search/summary
curl -s -X POST "http://localhost:8080/api/search/summary" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","limit":10}'

# POST /api/search/keywords
curl -s -X POST "http://localhost:8080/api/search/keywords" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'

# POST /api/search/questions
curl -s -X POST "http://localhost:8080/api/search/questions" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'

# POST /api/search/gaps
curl -s -X POST "http://localhost:8080/api/search/gaps" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'

# POST /api/search/inventory
curl -s -X POST "http://localhost:8080/api/search/inventory" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'
```

Back to the [reference index](../README.md).
