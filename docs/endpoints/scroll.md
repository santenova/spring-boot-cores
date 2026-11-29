# INDICE SCROLLING

A whole index read a page at a time. from/size stops at ten thousand documents; a scroll does not, because the cluster holds a cursor and hands out one page per call from a single snapshot. Open it, ask it for pages until one comes back empty, and clear it when you stop early.

4 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/scroll` | index, query, esQuery, size, ttl | Open a cursor on one index and answer its first page: scroll_id, the documents with their index, id and source, the total, and whether more are waiting |
| POST | `/api/scroll (query)` | index, query, size, ttl | The same cursor over the documents that match a text, or over a whole Elasticsearch query under esQuery; a wildcard or a comma list reads several indices at once |
| POST | `/api/scroll/next` | scrollId, ttl | The next page, asked with the scroll_id the page before it carried. An empty page ends the cursor, so a reader stops on done true instead of counting pages |
| POST | `/api/scroll/clear` | scrollId | Release the cursor before its keep-alive runs out. A cursor that already expired answers cleared false with the reason, because it is gone either way |

## The same calls as curl

```bash
# POST /api/scroll
curl -s -X POST "http://localhost:8080/api/scroll" -H 'Content-Type: application/json' \
  -d '{"index":"knowledge_core_verify","size":100}'

# POST /api/scroll (query)
curl -s -X POST "http://localhost:8080/api/scroll" -H 'Content-Type: application/json' \
  -d '{"index":"knowledge_core_*","query":"microplastics in marine food webs and marine conservation","size":250,"ttl":"2m"}'

# POST /api/scroll/next
curl -s -X POST "http://localhost:8080/api/scroll/next" -H 'Content-Type: application/json' \
  -d '{"scrollId":"paste the scroll_id here"}'

# POST /api/scroll/clear
curl -s -X POST "http://localhost:8080/api/scroll/clear" -H 'Content-Type: application/json' \
  -d '{"scrollId":"paste the scroll_id here"}'
```

Back to the [reference index](../README.md).
