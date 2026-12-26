# QUEUES

A queue is a stored prompt and a list of strings: one model call per string, with the prompt in front of it. It is defined once by POST /api/queue, named by the slug of its name, and activated by POST /api/queue/{id}/run. Every run is written to the run log with the answer each string got, so a queue can be re-run and compared later.

6 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/queue` | name, prompt, items, optional model | Define or replace a queue: the id is the slug of the name, so posting the same name again updates that queue. One model call is made per string, with the prompt in front of it |
| GET | `/api/queue` | limit | Every stored queue, newest change first, each with its prompt, its strings and how its last run went |
| GET | `/api/queue/{id}` | - | One queue by id: the prompt, the model, every string and the counts of the last run |
| POST | `/api/queue/{id}/run` | no body | Activate it: every string is sent to the model with the stored prompt in front of it, and the answers come back in the order the strings were given. A string that fails is recorded and the run carries on |
| GET | `/api/queue/{id}/runs` | limit | The runs that queue has made, newest first, each with the answer every string got |
| DELETE | `/api/queue/{id}` | - | Remove a queue; the runs it already made stay in the log |

## The same calls as curl

```bash
# POST /api/queue
curl -s -X POST "http://localhost:8080/api/queue" -H 'Content-Type: application/json' \
  -d '{"name":"summary-creation","prompt":"create a summary about the provided information","model":"llama3:latest","items":["Satellite construction with Raspberry Pi → Hardware requirements","Satellite construction with Raspberry Pi → Power management in space","Satellite construction with Raspberry Pi → Communication protocols"]}'

# GET /api/queue
curl -s "http://localhost:8080/api/queue?limit=20"

# GET /api/queue/{id}
curl -s "http://localhost:8080/api/queue/summary-creation"

# POST /api/queue/{id}/run
curl -s -X POST "http://localhost:8080/api/queue/summary-creation/run"

# GET /api/queue/{id}/runs
curl -s "http://localhost:8080/api/queue/summary-creation/runs?limit=10"

# DELETE /api/queue/{id}
curl -s -X DELETE "http://localhost:8080/api/queue/summary-creation"
```

Back to the [reference index](../README.md).
