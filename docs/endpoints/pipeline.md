# PIPELINES

A pipeline is a JSON document in knowledge_pipelines: an ordered list of searches, tag counts, cited answers, model passes, embedding benchmarks, directory imports and core ingests. Thirty samples are seeded: six that cover the main routes, ten for testing every shape the runner executes, one that times the embedding models, one that benchmarks them and then builds two cores with the winner, and twelve that put the reranker, the sharpened task and the JSON answer shapes through their paces.

14 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/pipeline` | - | Every stored pipeline, newest change first, each with the schedule the timer runs it on - enabled, everyMs, the query and the next run due - which is what the Scheduled pipelines card on the documentation page reads |
| GET | `/api/pipeline/components` | - | The components a pipeline is built from, each with the endpoint it mirrors and the steps it adds |
| POST | `/api/pipeline/seed` | - | Write the thirty-one sample pipelines; replace=true rewrites the ones already stored. The two benchmark pipelines - embedding-benchmark and ollama-speed-test - are seeded with an hourly schedule already switched on, so their timings refresh without a schedule being defined first |
| GET | `/api/pipeline/{id}` | - | One pipeline, the whole JSON definition including every step |
| POST | `/api/pipeline` | - | Create a pipeline: the id comes from the body or from the name, and the steps are validated before they are stored |
| PUT | `/api/pipeline/{id}` | - | Update name, description, tags, steps, persona or model, then the whole definition is validated again |
| POST | `/api/pipeline/{id}/steps` | component or endpoint, params | Add a component to a stored pipeline — by its key, or by the endpoint it mirrors; params override the template |
| DELETE | `/api/pipeline/{id}/steps/{stepId}` | - | Remove one step by its id |
| POST | `/api/pipeline/{id}/run` | query, model, persona | Run the pipeline: one result JSON with every step output, its time and the last result |
| POST | `/api/pipeline/{id}/schedule` | enabled, everyMs, query, optional model and persona | Run a pipeline on a timer: the schedule is a field of the pipeline document, and the first run is due one interval from now |
| DELETE | `/api/pipeline/{id}/schedule` | - | Switch a pipeline schedule off; the runs it already made stay |
| GET | `/api/pipeline/{id}/runs` | limit | That pipeline stored runs, newest first, each with the diff against the run before it: the hits, the status, the timing and whether the answer moved |
| GET | `/api/pipeline/runs` | limit | The newest stored runs of every pipeline, newest first |
| DELETE | `/api/pipeline/{id}` | - | Delete a pipeline outright |

## The same calls as curl

```bash
# GET /api/pipeline
curl -s "http://localhost:8080/api/pipeline"

# GET /api/pipeline/components
curl -s "http://localhost:8080/api/pipeline/components"

# POST /api/pipeline/seed
curl -s -X POST "http://localhost:8080/api/pipeline/seed" -H 'Content-Type: application/json' -d '{}'

# GET /api/pipeline/{id}
curl -s "http://localhost:8080/api/pipeline/hybrid-cited-answer"

# POST /api/pipeline
curl -s -X POST "http://localhost:8080/api/pipeline" -H 'Content-Type: application/json' \
  -d '{"name":"My pipeline","steps":[{"id":"s1","type":"search","mode":"hybrid","k":5}]}'

# PUT /api/pipeline/{id}
curl -s -X PUT "http://localhost:8080/api/pipeline/hybrid-cited-answer" -H 'Content-Type: application/json' \
  -d '{"name":"Hybrid search, cited answer","steps":[{"id":"s1","type":"search","mode":"hybrid","k":10},{"id":"s2","type":"rag","limit":10}]}'

# POST /api/pipeline/{id}/steps
curl -s -X POST "http://localhost:8080/api/pipeline/hybrid-cited-answer/steps" \
  -H 'Content-Type: application/json' \
  -d '{"component":"llm.brief"}'

# DELETE /api/pipeline/{id}/steps/{stepId}
curl -s -X DELETE "http://localhost:8080/api/pipeline/hybrid-cited-answer/steps/s2"

# POST /api/pipeline/{id}/run
curl -s -X POST "http://localhost:8080/api/pipeline/hybrid-cited-answer/run" \
  -H 'Content-Type: application/json' \
  -d '{"query":"microplastics in marine food webs and marine conservation"}'

# POST /api/pipeline/{id}/schedule
curl -s -X POST "http://localhost:8080/api/pipeline/hybrid-cited-answer/schedule" \
  -H 'Content-Type: application/json' \
  -d '{"everyMs":900000,"query":"microplastics in marine food webs and marine conservation"}'

# DELETE /api/pipeline/{id}/schedule
curl -s -X DELETE "http://localhost:8080/api/pipeline/hybrid-cited-answer/schedule"

# GET /api/pipeline/{id}/runs
curl -s "http://localhost:8080/api/pipeline/hybrid-cited-answer/runs?limit=20"

# GET /api/pipeline/runs
curl -s "http://localhost:8080/api/pipeline/runs?limit=20"

# DELETE /api/pipeline/{id}
curl -s -X DELETE "http://localhost:8080/api/pipeline/my-pipeline"
```

Back to the [reference index](../README.md).
