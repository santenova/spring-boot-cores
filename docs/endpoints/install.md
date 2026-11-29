# INSTALLATION

Does the service answer, and does it see both dependencies?

5 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/` | - | The API documentation page: every endpoint of the service as one HTML table, grouped the way this sheet is grouped. Every GET path opens its answer and every row has a TEST link that loads the request into the tester on the page, which sends it and prints the status and the answer |
| GET | `/chat` | - | The chat page: a selector for the LLM endpoint index, a voice selector over the persona registry, a picker over the stored conversations and a new conversation button. The answer streams from POST /api/chat/stream and the finished pair is stored with reply=false; the newest thread is reopened on load |
| GET | `/api/health` | - | Ollama and Elasticsearch reachability, plus the core count |
| GET | `/api/models` | - | The model ids the host serves |
| GET | `/api/help` | core, query | The whole scripted sequence as eighteen numbered blocks, one curl command per line, addressed to the host it was asked from — block 15 runs all thirty pipelines |

## The same calls as curl

```bash
# GET /
curl -s "http://localhost:8080/"   # or open http://localhost:8080 in a browser

# GET /chat
curl -s "http://localhost:8080/chat"   # or open http://localhost:8080/chat in a browser

# GET /api/health
curl -s "http://localhost:8080/api/health"

# GET /api/models
curl -s "http://localhost:8080/api/models"

# GET /api/help
curl -s "http://localhost:8080/api/help?core=verify&query=microplastics in marine food webs and marine conservation"
```

Back to the [reference index](../README.md).
