# SOLUTION

A task in, a solution out, as a pipeline of three steps: the task is sharpened, the expertise areas it needs are ranked across the persona registry, and the answer is written in the voice that fits. The structured fields and the ten point agenda the solution ends with come back; the run trace does not, so the JSON stays the solution. style is the enhancement of the task, never a translation.

4 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/solution` | task, style, top, model | The task, its enhancement, expertise_areas ranked best first with the personas behind them, the solution, its ten point agenda and tookMs - the run trace is left out |
| POST | `/api/solution (detailed)` | style, top | The same route with a detailed enhancement and the top eight areas |
| POST | `/api/solution (blank task)` | - | Refused with 400: a blank task is never sent to the model |
| POST | `/api/solution (style, not translation)` | task, style, top | style is the enhancement — balanced, concise, detailed, technical or creative — and never a language switch: the task is solved in its own language. Translating a finished text is mode translate with a target on /api/text/transform |

## The same calls as curl

```bash
# POST /api/solution
curl -s -X POST "http://localhost:8080/api/solution" -H 'Content-Type: application/json' \
  -d '{"task":"design a monitoring plan for microplastic concentrations inside a marine protected area"}'

# POST /api/solution (detailed)
curl -s -X POST "http://localhost:8080/api/solution" -H 'Content-Type: application/json' \
  -d '{"task":"plan a seagrass restoration programme for a coastal marine reserve","style":"detailed","top":8}'

# POST /api/solution (blank task)
curl -s -X POST "http://localhost:8080/api/solution" -H 'Content-Type: application/json' -d '{"task":""}'

# POST /api/solution (style, not translation)
curl -s -X POST "http://localhost:8080/api/solution" -H 'Content-Type: application/json' \
  -d '{"task":"our checkout conversion dropped 12% after the redesign","style":"detailed","top":5}'

curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Our checkout conversion dropped 12% after the redesign.","mode":"translate","target":"German"}'
```

Back to the [reference index](../README.md).
