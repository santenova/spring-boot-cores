# INSTALLATION

Does the service answer, does it see both dependencies, and where are they? Every answer names the LLM host and the Elasticsearch host it talks to.

7 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/` | - | The API documentation page: every endpoint of the service as one HTML table, grouped the way this sheet is grouped. Every GET path opens its answer and every row has a TEST link that loads the request into the tester on the page, which sends it and prints the status and the answer |
| GET | `/chat` | - | The chat page: a selector for the LLM endpoint index, a voice selector over the persona registry, a picker over the stored conversations and a new conversation button. The answer streams from POST /api/chat/stream and the finished pair is stored with reply=false; the newest thread is reopened on load |
| GET | `/api/health` | - | The LLM host and the Elasticsearch host the service talks to, whether each answers, plus the core count and the persona count. Both hosts are reported before either probe runs, so a dependency that is down still names the address it tried |
| GET | `/api/models` | - | The model ids the host serves |
| GET | `/api/help` | core, query, format | The whole scripted sequence as JSON: twenty-one numbered blocks, each call with its command, its verb and its path, addressed to the host it was asked from; format=text answers the curl sheet. Block 15 runs all thirty pipelines, block 18 is the session flow, block 19 the tool registry |
| GET | `/swagger-ui.html` | - | The same catalog as Swagger UI, generated from the controllers by springdoc: every operation with its parameters and a TRY IT OUT button. Open without a key like the two pages, and reached through the session like every other path when the gateway is enforced |
| GET | `/v3/api-docs` | - | The OpenAPI 3 document Swagger UI draws itself from, so another tool can import the same catalog |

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

# GET /swagger-ui.html
curl -s -o /dev/null -w "%{http_code}" "http://localhost:8080/swagger-ui.html"   # or open http://localhost:8080/swagger-ui.html in a browser

# GET /v3/api-docs
curl -s "http://localhost:8080/v3/api-docs"
```

Back to the [reference index](../README.md).
