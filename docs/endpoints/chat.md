# CHAT & PERSONAS

A persona is imported or defined once, then named in the body; the answer reports which one framed it. The first entry defines the Marine Biologist that the rest of this group names.

16 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/personas` | - | Define the Marine Biologist the calls below name: the id is the slug of the name, and it stays in the registry until it is deleted |
| POST | `/api/chat` | - | One complete answer, optionally framed by a persona |
| POST | `/api/chat/stream` | - | The same answer as SSE frames: deltas, then a done frame carrying tokens |
| POST | `/api/chat/conversation` | - | Create a conversation in the OpenAI shape — metadata and messages optional, items accepted too. A body ending on a user message is answered: the persona named, or the one routed from that message, and the reply comes back as the last turn with persona, persona_name and persona_reason on the document |
| POST | `/api/chat/conversation (explicit persona)` | - | Name the voice with persona, whatever the message is about — an unknown one is refused with 404 — or send reply=false to store the turns and answer nothing |
| GET | `/api/chat/conversation` | limit | The newest conversations first, in the list envelope: object, data, first_id, last_id, has_more |
| POST | `/api/chat/conversation (multi-turn, persona Marine Biologist)` | - | A thread of several turns in one body: the persona is defined inline first, every turn is stored in the order it was sent, and only the last user turn is answered — then a follow-up posts the new turn alone and it is appended to the same thread |
| GET | `/api/chat/conversation/{id}` | - | One conversation by id; a missing id answers 404 in the OpenAI error envelope with code conversation_not_found. The first line creates a conversation and keeps its id in CONV, so the read addresses a real one |
| POST | `/api/chat/conversation/{id}` | - | Grow it: the turns the body carries are appended after the stored ones and the last user turn is answered in the voice the conversation already has — a follow-up posts the new turn alone, never the whole thread. The first line creates one and keeps its id in CONV |
| DELETE | `/api/chat/conversation/{id}` | - | Delete it and report the id with deleted true. The first line creates one and keeps its id in CONV, so the delete removes a real conversation |
| POST | `/api/personas/import` | - | Import a persona file — a classpath: path or an absolute one; every persona is also written to knowledge_personas with a vector from its expertise areas and tags |
| GET | `/api/personas` | - | Every imported persona, each with the directive a chat turn sends |
| GET | `/api/personas/{id}` | - | One persona by its id or its name, with the directive built from it; an unknown one answers 404 |
| DELETE | `/api/personas/{id}` | - | Remove a persona from the registry and from the persona index, so a route no longer picks it |
| POST | `/api/personas/route` | - | The persona id that should answer this prompt, chosen by vector similarity to the persona index, why, and the answer it gave in that voice |
| POST | `/api/network/chat` | prompt or messages, persona, model, budgetChars, chunkChars | The same turn answered by the persona network instead of one voice: the plan, every handoff and the merged answer |

## The same calls as curl

```bash
# POST /api/personas
curl -s -X POST "http://localhost:8080/api/personas" -H 'Content-Type: application/json' \
  -d '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'

# POST /api/chat
curl -s -X POST "http://localhost:8080/api/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"Name one species that ingests microplastics, in one word.","persona":"marine-biologist"}'

# POST /api/chat/stream
curl -sN -X POST "http://localhost:8080/api/chat/stream" -H 'Content-Type: application/json' \
  -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web."}'

# POST /api/chat/conversation
curl -s -X POST "http://localhost:8080/api/chat/conversation" -H 'Content-Type: application/json' \
  -d '{"metadata":{"topic":"microplastics in marine food webs and marine conservation"},"messages":[{"role":"user","content":"microplastics in marine food webs and marine conservation"}]}'

# POST /api/chat/conversation (explicit persona)
curl -s -X POST "http://localhost:8080/api/chat/conversation" -H 'Content-Type: application/json' \
  -d '{"persona":"marine-biologist","messages":[{"role":"user","content":"which microplastic size class should a beach survey target first?"}]}'

# GET /api/chat/conversation
curl -s "http://localhost:8080/api/chat/conversation?limit=20"

# POST /api/chat/conversation (multi-turn, persona Marine Biologist)
curl -s -X POST "http://localhost:8080/api/personas" -H 'Content-Type: application/json' \
  -d '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range.","tone":"Precise","expertise_areas":["Marine Biology"]}'

curl -s -X POST "http://localhost:8080/api/chat/conversation" -H 'Content-Type: application/json' \
  -d '{"persona":"marine-biologist","messages":[{"role":"user","content":"Which species are most exposed to microplastics in the North Sea?"},{"role":"assistant","content":"Filter feeders take particles up directly."},{"role":"user","content":"How deep does that exposure reach?"}]}'

# GET /api/chat/conversation/{id}
CONV=$(curl -s -X POST "http://localhost:8080/api/chat/conversation" -H 'Content-Type: application/json' \
  -d '{"reply":false,"messages":[{"role":"user","content":"noted"}]}' | grep -o '"id":"conv_[^"]*"' | head -1 | cut -d'"' -f4)
curl -s "http://localhost:8080/api/chat/conversation/$CONV"

# POST /api/chat/conversation/{id}
CONV=$(curl -s -X POST "http://localhost:8080/api/chat/conversation" -H 'Content-Type: application/json' \
  -d '{"reply":false,"messages":[{"role":"user","content":"noted"}]}' | grep -o '"id":"conv_[^"]*"' | head -1 | cut -d'"' -f4)
curl -s -X POST "http://localhost:8080/api/chat/conversation/$CONV" -H 'Content-Type: application/json' \
  -d '{"messages":[{"role":"user","content":"how deep does that exposure reach?"}]}'

# DELETE /api/chat/conversation/{id}
CONV=$(curl -s -X POST "http://localhost:8080/api/chat/conversation" -H 'Content-Type: application/json' \
  -d '{"reply":false,"messages":[{"role":"user","content":"noted"}]}' | grep -o '"id":"conv_[^"]*"' | head -1 | cut -d'"' -f4)
curl -s -X DELETE "http://localhost:8080/api/chat/conversation/$CONV"

# POST /api/personas/import
curl -s -X POST "http://localhost:8080/api/personas/import" -H 'Content-Type: application/json' \
  -d '{"path":"classpath:sample-data/personas-export.json"}'

# GET /api/personas
curl -s "http://localhost:8080/api/personas"

# GET /api/personas/{id}
curl -s "http://localhost:8080/api/personas/marine-biologist"

# DELETE /api/personas/{id}
curl -s -X DELETE "http://localhost:8080/api/personas/marine-biologist"

# POST /api/personas/route
curl -s -X POST "http://localhost:8080/api/personas/route" -H 'Content-Type: application/json' \
  -d '{"prompt":"which marine species take up microplastics fastest?"}'

# POST /api/network/chat
curl -s -X POST "http://localhost:8080/api/network/chat" -H 'Content-Type: application/json' \
  -d '{"prompt":"microplastics in marine food webs and marine conservation"}'
```

Back to the [reference index](../README.md).
