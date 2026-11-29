# PROMPT ENHANCEMENT

One rough prompt in, one prompt a model can act on out: the role, the context, the constraints and the format, plus what was added.

5 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/prompt/styles` | - | The five rewrite styles and what each one changes |
| POST | `/api/prompt/enhance` | - | Rewrites a prompt in the balanced style, about the length of the original |
| POST | `/api/prompt/enhance (detailed)` | style, audience | Expands it into a full brief, for a named audience |
| POST | `/api/prompt/enhance (concise)` | style | Cuts it to the essentials: one goal, one format, no preamble |
| POST | `/api/prompt/expand` | prompt, optional audience and model | The same rewrite under its own name, fixed to the full brief: a fragment in, a task a model can start on out, style "expanded" |

## The same calls as curl

```bash
# GET /api/prompt/styles
curl -s "http://localhost:8080/api/prompt/styles"

# POST /api/prompt/enhance
curl -s -X POST "http://localhost:8080/api/prompt/enhance" -H 'Content-Type: application/json' \
  -d '{"prompt":"write about our microplastic monitoring programme"}'

# POST /api/prompt/enhance (detailed)
curl -s -X POST "http://localhost:8080/api/prompt/enhance" -H 'Content-Type: application/json' \
  -d '{"prompt":"write about our microplastic monitoring programme","style":"detailed","audience":"the marine conservation board"}'

# POST /api/prompt/enhance (concise)
curl -s -X POST "http://localhost:8080/api/prompt/enhance" -H 'Content-Type: application/json' \
  -d '{"prompt":"summarise the microplastic survey report","style":"concise"}'

# POST /api/prompt/expand
curl -s -X POST "http://localhost:8080/api/prompt/expand" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in the North Sea","audience":"the marine conservation board"}'
```

Back to the [reference index](../README.md).
