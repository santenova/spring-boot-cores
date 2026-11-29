# PROMPT VERSIONS

A prompt is a stored template with a history: every revision is kept in the order it was written, one is marked active, and the active one is what a caller gets when it names no version. Editing a prompt is a new revision rather than an overwrite, so the text that read better last week is one call away.

10 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| POST | `/api/prompts` | name, content, description, category, tags, note | Define a prompt with its first revision: name (or id), content, and optional description, category, tags and note |
| POST | `/api/prompts/{id}/versions` | content, note, activate | Append a revision and make it active; activate false stores it beside the active one without switching the prompt to it |
| GET | `/api/prompts/{id}/versions` | - | The whole history, newest first, each revision with its text, its note and the second it was added |
| GET | `/api/prompts/{id}/versions/{version}` | - | One revision by its number, which is what a run can quote when it says which prompt text it used |
| GET | `/api/prompts/{id}/active` | - | The revision a caller uses when it names none: the active one, its text included |
| POST | `/api/prompts/{id}/activate` | version | Point the prompt back at a revision it already has. The rollback writes nothing to the history, so it is undoable in the same call |
| PUT | `/api/prompts/{id}` | name, description, category, tags | Edit the metadata of a prompt - name, description, category, tags - leaving every revision as it was |
| GET | `/api/prompts` | - | Every stored prompt, newest change first, with its version count, the active revision and a preview of it |
| GET | `/api/prompts/{id}` | - | One prompt with every revision it ever had, exactly as it was stored |
| DELETE | `/api/prompts/{id}` | - | Delete a prompt and every revision it kept |

## The same calls as curl

```bash
# POST /api/prompts
curl -s -X POST "http://localhost:8080/api/prompts" -H 'Content-Type: application/json' \
  -d '{"name":"Survey brief","category":"science","tags":["marine","brief"],"content":"Write three sentences on microplastics in marine food webs and marine conservation for the conservation board.","note":"first draft"}'

# POST /api/prompts/{id}/versions
curl -s -X POST "http://localhost:8080/api/prompts/survey-brief/versions" -H 'Content-Type: application/json' \
  -d '{"content":"Write four sentences on microplastics in marine food webs and marine conservation, naming the species.","note":"name the species"}'

# GET /api/prompts/{id}/versions
curl -s "http://localhost:8080/api/prompts/survey-brief/versions"

# GET /api/prompts/{id}/versions/{version}
curl -s "http://localhost:8080/api/prompts/survey-brief/versions/1"

# GET /api/prompts/{id}/active
curl -s "http://localhost:8080/api/prompts/survey-brief/active"

# POST /api/prompts/{id}/activate
curl -s -X POST "http://localhost:8080/api/prompts/survey-brief/activate" -H 'Content-Type: application/json' \
  -d '{"version":1}'

# PUT /api/prompts/{id}
curl -s -X PUT "http://localhost:8080/api/prompts/survey-brief" -H 'Content-Type: application/json' \
  -d '{"description":"The brief every survey answer is written from.","tags":["marine","brief","board"]}'

# GET /api/prompts
curl -s "http://localhost:8080/api/prompts"

# GET /api/prompts/{id}
curl -s "http://localhost:8080/api/prompts/survey-brief"

# DELETE /api/prompts/{id}
curl -s -X DELETE "http://localhost:8080/api/prompts/survey-brief"
```

Back to the [reference index](../README.md).
