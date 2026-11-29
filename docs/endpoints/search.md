# SEARCH & INSIGHT

One body, three retrieval modes, then the two insight passes over the hits a search returned.

6 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/search` | query, mode, k, cores, tags | BM25 full text — swap mode to knn for vectors, hybrid for both fused with RRF |
| POST | `/api/search (knn)` | - | Dense vector search; a core without vectors degrades and says so in scopeNote |
| POST | `/api/search (hybrid)` | - | Both lists, fused by reciprocal rank — the input the RAG synthesis expects |
| POST | `/api/search/tags` | - | Tag and count pairs behind the navigation rail |
| POST | `/api/search/summary` | - | The hits grouped into themes, in plain prose and without citations |
| POST | `/api/search/keywords` | - | The keywords the findings never carried, each with a reason |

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
  -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'

# POST /api/search/keywords
curl -s -X POST "http://localhost:8080/api/search/keywords" -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation","hits":[]}'
```

Back to the [reference index](../README.md).
