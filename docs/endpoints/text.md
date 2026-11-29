# TEXT TRANSFORMS

One endpoint, four modes, and named passes inside each: grammar, consistency, formatting, clarity and bias for correction; direct and transcreation for translation; concise, expand, flow, vocabulary and SEO for improvement; tone, audience, format and hooks for variation. Each answers with the pass it ran, the text, alternatives and notes.

12 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/text/modes` | - | The four modes, what each does, and whether it needs a target language |
| POST | `/api/text/transform (correct)` | - | Fixes spelling, grammar and punctuation, changing nothing else |
| POST | `/api/text/transform (translate)` | target | Translates into the named language, keeping names and numbers |
| POST | `/api/text/transform (improve)` | - | Sharpens clarity and flow without adding facts |
| POST | `/api/text/transform (variation)` | count, tone | Rewrites the same text several ways in a given tone |
| POST | `/api/text/transform (correct, bias)` | focus | The bias check: exclusionary or outdated phrasing replaced with neutral, inclusive wording, each swap in notes |
| POST | `/api/text/transform (correct, consistency)` | focus | Aligns dates, names and terminology across the text, flagging in notes what it cannot verify instead of inventing it |
| POST | `/api/text/transform (translate, transcreation)` | focus, target | Rewrites creative copy in the target language for the same emotional impact instead of translating it literally |
| POST | `/api/text/transform (improve, seo)` | focus, keywords | Weaves the keywords into the body and the headings without stuffing; refused with 400 when keywords is missing |
| POST | `/api/text/transform (variation, audience)` | focus, audience | Retunes complexity and framing for a named reader, each version keeping every fact |
| POST | `/api/text/transform (variation, hooks)` | focus, count | Distinct versions of the opening line, headline or call to action, each a different angle to A/B test |
| POST | `/api/text/transform (variation, format)` | focus, format | Converts the shape: a paragraph into bullets, an email into a post, a script into an article |

## The same calls as curl

```bash
# GET /api/text/modes
curl -s "http://localhost:8080/api/text/modes"

# POST /api/text/transform (correct)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"their going too survey the reef tommorow","mode":"correct"}'

# POST /api/text/transform (translate)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"The microplastic survey covers twelve beaches in the marine protected area.","mode":"translate","target":"German"}'

# POST /api/text/transform (improve)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"We think the survey maybe shows microplastics are sort of everywhere.","mode":"improve"}'

# POST /api/text/transform (variation)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Microplastic concentrations are highest inside the marine protected area.","mode":"variation","count":3,"tone":"formal"}'

# POST /api/text/transform (correct, bias)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"The survey relies on manpower to cover the reef.","mode":"correct","focus":"bias"}'

# POST /api/text/transform (correct, consistency)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"The survey ran in March 2024 and again in April 2025, with 12 and twelve stations.","mode":"correct","focus":"consistency"}'

# POST /api/text/transform (translate, transcreation)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Every beach tells the same story.","mode":"translate","focus":"transcreation","target":"German"}'

# POST /api/text/transform (improve, seo)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Our survey covers twelve beaches.","mode":"improve","focus":"seo","keywords":"microplastics, marine conservation"}'

# POST /api/text/transform (variation, audience)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Microplastics are in every sample we took.","mode":"variation","focus":"audience","audience":"a 12 year old"}'

# POST /api/text/transform (variation, hooks)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Microplastics are in every sample we took.","mode":"variation","focus":"hooks","count":4}'

# POST /api/text/transform (variation, format)
curl -s -X POST "http://localhost:8080/api/text/transform" -H 'Content-Type: application/json' \
  -d '{"text":"Our survey covered twelve beaches and found microplastics at every one.","mode":"variation","focus":"format","format":"five bullet points"}'
```

Back to the [reference index](../README.md).
