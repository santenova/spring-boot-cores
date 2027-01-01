# FILE INGESTION

A file becomes an index: its records are read, the mapping inferred, every record bulk indexed. Only array elements are indexed. Every successful ingest under /api/ingest/* is logged to knowledge_ingest_log with the request it was given and what it created. The S3 import is multi-tenant: one profile per tenant and bucket, and the tenant micro id is part of every index name it writes.

25 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/ingest/http` | url, plus every file ingest option (index, mode, array, include, exclude, idField, idMode, mapping, recreate, append, dryRun, embed, densevector) | Import a file that already lives at a url: the body is streamed in and the whole import comes back as one JSON object, with source, url, filename, contentType and bytes added |
| POST | `/api/ingest/http?stream=true` | - | The same import as SSE frames instead of one answer: fetch, one download frame per half megabyte, read, then done with the import result |
| POST | `/api/ingest/file` | index, mode (auto, blocks, lines, file), array, include, exclude, flatten, idField, idMode, mapping, recreate, dryRun | Upload a file as multipart — the file becomes knowledge_file_<stem>_<stamp>, unique per upload, or the index you name |
| POST | `/api/ingest/file?dryRun=true` | - | Read and type the whole file, report the mapping it would use, write nothing |
| POST | `/api/ingest/file?include=…&idField=…` | include, exclude (a trailing * matches a prefix), idField, idMode=create | Shape the records on the way in: keep named fields, take the id from a field, reject ids that already exist |
| POST | `/api/ingest/file?append=true` | index, append | Add a second file to an index that already exists — its documents stay, its mapping gains the new fields |
| POST | `/api/ingest/file (piped body)` | - | Post the file as the request body itself; ?name= stands in for the filename — the tester posts two JSON records instead of a file, and a call with no body at all answers 400 in the API error envelope |
| POST | `/api/ingest/file?embed=…&densevector=…` | embed (a comma-separated list of fields, e.g. name,summary; empty means the whole record), densevector (the field the vector is stored in, embedding by default) | Embed every record: one dense vector from the named fields, stored in a field you name — added to each document before it is stored |
| POST | `/api/ingest/file?array=…` | - | Import one named array of an export, without the wrapper object around it |
| POST | `/api/ingest/file (own mapping)` | - | Declare the field types yourself instead of letting them be inferred |
| GET | `/api/ingest/imports` | limit | The import ledger, newest first — every file import with its counts |
| POST | `/api/ingest` | queries, coreName, expandQueries, embed, resultLimit, skipSingleTag, relevanceCheck, relevanceThreshold, sourceIndices | Build a core from topics: expand the query, search every expanded term on its own across the source indices, tag, embed and index. sourceIndices narrows the read to the indices it names - every non-core index of the cluster when it is left out. With embed on, the run stops collecting at 500 hits, because every document is one model call |
| POST | `/api/ingest (relevance pass)` | relevanceCheck (off by default), relevanceThreshold (0.5 by default) | The same ingest with the optional relevance pass on: the matches of every expanded term are merged, scored against the original query and only what clears the threshold is tagged and indexed; the answer counts what it filtered |
| POST | `/api/ingest/jobs` | - | The same ingest, relevance pass included, as a background job: 202 with an id, then poll it |
| GET | `/api/ingest/jobs` | - | Every job, newest first, with its counts and log lines |
| GET | `/api/ingest/jobs/{id}` | - | One job by id: queued, running, then done or failed, with the counts it reached; an unknown id answers 404 |
| DELETE | `/api/ingest/jobs/{id}` | - | Cancel a running job — replace {id} with the id the submit printed |
| GET | `/api/ingest/log` | limit | The ingest log: one entry per successful ingest, newest first, with the parameters it was given and a summary of what it created |
| POST | `/api/samples/import` | optional index | Load the 27 shipped documents as source documents — the content the ingest, search and pipeline calls below need |
| POST | `/api/samples/import-quotes` | optional index | Load the 36,937 row quote corpus as source documents, one row each |
| POST | `/api/ingest/s3` | profile (the default when omitted), prefix, keys, limit, plus every file ingest option; stream=true for SSE frames instead of one JSON object | Import objects out of an S3-compatible bucket, one tenant at a time: each object becomes an index named knowledge_s3_<tenant>_<name>. Any host answers — MinIO, Ceph, Wasabi, AWS — because the request is signed here, not by a vendor SDK |
| POST | `/api/ingest/s3?stream=true` | - | The same import as SSE frames: profile, one fetch and one indexed frame per object, then the totals; stream=false still answers the one JSON object |
| GET | `/api/ingest/s3/profiles` | - | Every tenant profile with the default one flagged; a credential is never returned |
| POST | `/api/ingest/s3/profiles` | - | Define or replace one profile while the service runs: the tenant it belongs to, its bucket and its credentials |
| DELETE | `/api/ingest/s3/profiles/{id}` | - | Remove one profile; the last one stays, because a request needs a default |

## The same calls as curl

```bash
# POST /api/ingest/http
curl -s -X POST "http://localhost:8080/api/ingest/http?url=https://example.com/data.json&index=verify_http&idField=id"

# POST /api/ingest/http?stream=true
curl -sN -X POST "http://localhost:8080/api/ingest/http?url=https://example.com/data.json&stream=true"

# POST /api/ingest/file
curl -s -X POST "http://localhost:8080/api/ingest/file?index=verify_upload" \
  -F "file=@sample-data/quotes.csv"

# POST /api/ingest/file?dryRun=true
curl -s -X POST "http://localhost:8080/api/ingest/file?dryRun=true" \
  -F "file=@sample-data/quotes.csv"

# POST /api/ingest/file?include=…&idField=…
curl -s -X POST "http://localhost:8080/api/ingest/file?index=verify_shaped&include=name,title,price&idField=name&idMode=create" \
  -F "file=@sample-data/quotes.csv"

# POST /api/ingest/file?append=true
curl -s -X POST "http://localhost:8080/api/ingest/file?index=verify_upload&append=true" \
  -F "file=@sample-data/quotes.csv"

# POST /api/ingest/file (piped body)
curl -s -X POST "http://localhost:8080/api/ingest/file?name=sample-data/quotes.csv&index=verify_piped" \
  -H 'Content-Type: text/csv' --data-binary @sample-data/quotes.csv

# POST /api/ingest/file?embed=…&densevector=…
curl -s -X POST "http://localhost:8080/api/ingest/file?index=wiki-articles&idField=identifier&append=true&embed=name,summary&densevector=embedded" \
  -F "file=@sample-data/quotes.csv"

# POST /api/ingest/file?array=…
curl -s -X POST "http://localhost:8080/api/ingest/file?index=verify_orders&array=payload.items" \
  -F "file=@export.json"

# POST /api/ingest/file (own mapping)
curl -s -X POST "http://localhost:8080/api/ingest/file?index=verify_mapped" \
  -F "file=@sample-data/quotes.csv" \
  -F 'mapping={"properties":{"isbn":"keyword","price":"double"}}'

# GET /api/ingest/imports
curl -s "http://localhost:8080/api/ingest/imports?limit=10"

# POST /api/ingest
curl -s -X POST "http://localhost:8080/api/ingest" -H 'Content-Type: application/json' \
  -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":true}'

# POST /api/ingest (relevance pass)
curl -s -X POST "http://localhost:8080/api/ingest" -H 'Content-Type: application/json' \
  -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":false,"relevanceCheck":true,"relevanceThreshold":0.4}'

# POST /api/ingest/jobs
curl -s -X POST "http://localhost:8080/api/ingest/jobs" -H 'Content-Type: application/json' \
  -d '{"queries":["microplastics in marine food webs and marine conservation"],"coreName":"verify","embed":true}'

# GET /api/ingest/jobs
curl -s "http://localhost:8080/api/ingest/jobs"

# GET /api/ingest/jobs/{id}
curl -s "http://localhost:8080/api/ingest/jobs/{id}"

# DELETE /api/ingest/jobs/{id}
curl -s -X DELETE "http://localhost:8080/api/ingest/jobs/{id}"

# GET /api/ingest/log
curl -s "http://localhost:8080/api/ingest/log?limit=10"

# POST /api/samples/import
curl -s -X POST "http://localhost:8080/api/samples/import" -H 'Content-Type: application/json' -d '{}'

# POST /api/samples/import-quotes
curl -s -X POST "http://localhost:8080/api/samples/import-quotes" -H 'Content-Type: application/json' -d '{}'

# POST /api/ingest/s3
curl -s -X POST "http://localhost:8080/api/ingest/s3?profile=default&prefix=exports/"

# POST /api/ingest/s3?stream=true
curl -sN -X POST "http://localhost:8080/api/ingest/s3?stream=true&keys=exports/orders.json&idField=id"

# GET /api/ingest/s3/profiles
curl -s "http://localhost:8080/api/ingest/s3/profiles"

# POST /api/ingest/s3/profiles
curl -s -X POST "http://localhost:8080/api/ingest/s3/profiles" -H 'Content-Type: application/json' \
  -d '{"id":"acme","tenant":"acme","endpoint":"http://localhost:9000","region":"us-east-1","bucket":"acme-docs","accessKey":"...","secretKey":"...","pathStyle":true}'

# DELETE /api/ingest/s3/profiles/{id}
curl -s -X DELETE "http://localhost:8080/api/ingest/s3/profiles/acme"
```

Back to the [reference index](../README.md).
