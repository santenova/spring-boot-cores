package com.tactical.core.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET / - the API documentation page. A browser asks for the root with no path at all, so the
 * service answers with one HTML page listing every endpoint instead of the JSON envelope a REST
 * call would get. The catalog below is the single place the page is built from: a section line
 * starting with ## , then one METHOD|path|description per line. Every row carries a TEST link that
 * loads the request into the tester at the top of the page, and every GET path is a link that opens
 * the answer directly.
 */
@RestController
public class ApiDocs {

    /** Every endpoint of the service, grouped the way the guide groups them. */
    private static final String CATALOG = """
## Installation
GET|/api/health|Ollama and Elasticsearch reachability, the core count and the persona count
GET|/api/models|The model ids the active host serves
GET|/chat|The chat page: an endpoint selector, a model selector over the ids the active host serves, a voice selector, a picker over the stored conversations and a new button, every turn stored by /api/chat/conversation
GET|/api/help|Every scripted call as JSON: the blocks, each call with its command, its verb and its path; format=text answers the curl sheet
GET|/api/telemetry|The newest usage records as an OpenAI-style list, with the totals of the whole log
WS|/ws/telemetry|Subscribe to the live feed: one telemetry.event per completed model call
## LLM endpoints
GET|/api/llm/endpoints|The endpoint index: the active id and every host, with whether a token is set
POST|/api/llm/endpoints|Define or replace one OpenAI-compatible host, id slugged from the body or the label
POST|/api/llm/endpoints/{id}/activate|Make one endpoint the host every model call goes to
DELETE|/api/llm/endpoints/{id}|Remove one endpoint and report the new active id
GET|/api/llm/fastest|The ranking the last speed test left, fastest first, with when it was taken and the cache window: read without pinging a host, so a dashboard can show the host a route or a network turn would use now
POST|/api/llm/route|One prompt answered by the fastest working endpoint: the Ollama hosts ranked on one short ping each, the fastest called, a failed host passed over and every other host of the index tried as a fallback, so a host that is down cannot fail the call
POST|/api/llm/speed-test|The hosts of the index pinged and ranked, or only the ids the body names: fastest probe first, the rank beside each host, the rows as a table and the winner as fastest, with the chat timings of the usage log reported but never used for the order
POST|/api/llm/embeddings/benchmark|Every embedding model of the index timed on one probe, fastest first
GET|/api/llm/usage|The calls made, the input and output tokens, the per-model, per-key and per-operation breakdowns - chats, network turns, embeddings and pings each on their own line - the newest calls and the budget of the active endpoint
## API keys
GET|/api/keys|Every key with its rate and what it has spent, and whether the service asks for one
POST|/api/keys|Create a key: name and an optional perMinute; the secret is returned once
DELETE|/api/keys/{id}|Remove one key and report how many are left
## Personas
GET|/api/personas|Every imported persona, each with the directive a chat turn sends
GET|/api/personas/{id}|One persona by id or name, 404 when unknown
POST|/api/personas|Define a persona inline, with the directive built from its fields
POST|/api/personas/import|Import a persona export and mirror it into knowledge_personas
DELETE|/api/personas/{id}|Remove one persona from the registry
POST|/api/personas/route|The persona that should answer this prompt, why, and the answer in that voice
## Chat
POST|/api/chat|One complete answer, optionally framed by a persona; network=true answers it through the persona network
POST|/api/chat/stream|The same answer as SSE frames: deltas, then a done frame carrying tokens
## Conversations
POST|/api/chat/conversation|Create an OpenAI-shaped conversation, answering its last user turn through the persona network
GET|/api/chat/conversation|The newest conversations first, in the list envelope
GET|/api/chat/conversation/{id}|One conversation, 404 in the OpenAI error envelope
POST|/api/chat/conversation/{id}|Append the turns the body carries and answer the last user turn through the network; network=false answers in one voice
DELETE|/api/chat/conversation/{id}|Delete one conversation
## Persona network
POST|/api/network/chat|One prompt answered by a network of personas: planned subtasks, bounded handoffs, a merged answer, the trace, the duration of every segment and how the same prompt performed if it was processed before. A prompt that asks for win-win situations answers with the projects too: as many manifests as it names (three by default), each with its requirements, its first moves, its actions and its summary, and an overall summary as the answer. categories and goals frame those manifests, sent as fields or stated in the prompt; tools binds a custom tool to one subtask, by its id, title or persona, and the tool runs for that step only. The vital list holds up to tactical.network.vital-list personas, a hundred by default, nearest to the request first. A step may cite a stored document instead of repeating it: the turn offers the nearest documents the cores hold, a persona ends its answer with a REFS line naming the ones it used, and the coordinator reads those documents itself before it merges. The whole turn runs on the fastest host the speed test found, never on a slow host just because it is active; endpoint pins it to one host instead, and the answer reports the host it ran on. A step is passed on under one rule: a persona that needs an expertise it does not have, evidence it was not given, or finds the step is really several ends with a PASS line naming the voice that should take it, and a complex step whose answer comes back under tactical.network.pass-chars is passed to the next voice of the vital list on its own - at most tactical.network.max-passes times, never back to the voice that just answered
GET|/api/network/state/{conversation}|The summary, the last plan and the last handoffs the network keeps for a conversation
GET|/api/network/log|The trail out of knowledge_network_log: the request, each batch it was cut into, the plan with the vital list and the tools it bound, every tool run with its args and output, every persona's prompt and answer, the merge, each project, the overall summary and the answer, all under one turn id
## Project manifests
GET|/api/projects|Every project manifest that was produced, newest first: title, partnership, win_win, requirements, start, the twenty actions and the summary
GET|/api/projects/{id}|One project by its id, with the turn it came from; 404 when it is not stored
## Idea pipeline
POST|/api/network/ideas|The idea list of one prompt: count ideas (a hundred by default) asked for in batches, each filed in knowledge_network_ideas under a stable idea id with the run version of that prompt and the evolution generation it belongs to. A rerun of the same prompt is a new run version and the earlier ideas stay, from resumes a run that stopped early, and every batch is stored as it is written so nothing completed is lost
POST|/api/network/ideas/search|The ideas of one run that match a query: the nearest persona routes it, its keywords are read, and the matches come back with their idea ids and are filed as a search record beside them. engine=es-cli runs the same search through the es-cli tool and falls back to the cluster when the CLI is not up
POST|/api/network/ideas/expand|Every selected idea written out: a manifest, its requirements, an action document and a plan of steps points (a hundred by default), filed as an expansion record under its idea id. An idea that already has an expansion is skipped unless replace is true, so a large set is resumed rather than repeated
GET|/api/network/ideas|The records of the pipeline: filter by prompt fingerprint, run version, evolution generation, record type, stage or idea id, newest first
GET|/api/network/ideas/versions|Every run version and evolution generation of one prompt, with its parent lineage, its status and how many ideas and expansions it holds
GET|/api/network/ideas/{id}|One idea with its lineage: the run it belongs to, every search that matched it and its expansion
## Genetic selection
GET|/api/network/genomes|The genetic layer's settings and every stored genome, with its vital personas, its moderator, its division, its score and the messages, characters and tokens it produced
## Text
GET|/api/text/modes|The four modes and every named pass each one carries
POST|/api/text/transform|Correct, translate, improve or vary a text, with an optional named pass
## Prompt
GET|/api/prompt/styles|The five rewrite styles and what each one changes
POST|/api/prompt/enhance|Rewrite a prompt into one a model can act on, reporting what was added
POST|/api/prompt/expand|The same rewrite fixed to the full brief
## Solution
POST|/api/solution|A task sharpened, its expertise areas ranked, then the solution and its agenda
## Search
POST|/api/search|BM25, kNN or hybrid retrieval; a body carrying tags becomes the tag-scoped kNN search
POST|/api/search/tags|The tag and count pairs behind the navigation
POST|/api/search/summary|The hits grouped into themes, in plain prose; with no hits sent the search runs first
POST|/api/search/keywords|The keywords the findings never carried, each with a reason; an empty hits array searches first
POST|/api/search/questions|The questions the hits leave open, each with what its answer would settle; an empty hits array searches first
POST|/api/search/gaps|The evidence the set lacks, and the query that would find it; an empty hits array searches first
POST|/api/search/inventory|What was retrieved: the total, the sources, the tags and one row per document; no model call
## Queue
POST|/api/queue|Define or replace a queue: a name, a prompt and the list of strings to run it over
GET|/api/queue|Every stored queue, newest change first
GET|/api/queue/{id}|One queue: its prompt, its strings and how its last run went
POST|/api/queue/{id}/run|Activate it: one model call per string, with each answer returned
GET|/api/queue/{id}/runs|The runs that queue has made, newest first
DELETE|/api/queue/{id}|Remove a queue; the runs it already made stay in the log
## Session gateway
GET|/api/session/login|Starts a login: 302 to Keycloak with a one-time state; ?next= is where the browser lands afterwards
GET|/api/session/callback|Where Keycloak returns: exchanges the code, reads the identity, issues the session key and sets the cookie; a stale or reused state is refused with 401
GET|/api/session/status|Whether the caller is logged in, who, the roles, when the session expires and the csrf token to send back, and the mode the gateway is in (enforce or observe); the key is never included
POST|/api/session/logout|Ends the session and clears the cookie; idempotent, and it also names the Keycloak logout page
POST|/api/session/key/rotate|Replaces the session key and returns the new one once; the retired key stops resolving immediately
GET|/api/session/sessions|Every session, newest first, with its user, Keycloak session id, expiry and revocation state. Administrators only
DELETE|/api/session/sessions/{id}|Revokes one session; every later request with its key is refused with the reason
GET|/api/session/audit|The trail: logins, refusals, expiries, logouts, rotations and revocations, with counts per outcome; filter with user and outcome
GET|/internal/session/validate|What nginx asks before it proxies anything: needs X-Internal-Token, answers 200 with the identity, 401 for a bad session, and in observe mode 200 with the user or anonymous so nothing is refused; nginx answers 404 for /internal
## Custom tools
GET|/api/tools|Every tool in the registry, the seeded curl request first, then service-health, recent-telemetry and es-cli
GET|/api/tools/{id}|One tool: its verb, its url with the placeholders still in it, its headers and its body
POST|/api/tools|Define or replace one tool: the id is the slug of the name, the verb defaults to GET, and the url must be http or https
POST|/api/tools/{id}/run|Make the request: the placeholders are filled from args, an arg the tool does not name is appended to the url as a query parameter, then the answer reports the status, the time and the body
POST|/api/tools/es-cli/run|The schema-aware Elasticsearch CLI through its HTTP wrapper: args is the CLI's own argument string, read-only flags only, and --es-url is refused
DELETE|/api/tools/{id}|Remove one tool; a seeded tool answers 409 and stays
## Cores
GET|/api/cores|Index, label, document count, vector readiness and width
GET|/api/cores/{name}/mapping|The dense_vector field of one core, or 404
POST|/api/cores/{name}/mapping|Add the vector field to a core that predates embeddings
DELETE|/api/cores/{name}|Drop one core index and every document in it
## Prompt versions
GET|/api/prompts|Every stored prompt: its version count, the active revision and a preview of it
GET|/api/prompts/{id}|One prompt with every revision it ever had
POST|/api/prompts|Define a prompt: name (or id), content for its first version, optional description, category, tags and note
PUT|/api/prompts/{id}|Edit the metadata of a prompt - name, description, category, tags - never its text
DELETE|/api/prompts/{id}|Delete a prompt and every revision it kept
GET|/api/prompts/{id}/versions|Every revision, newest first, each with its text, its note and the second it was added
POST|/api/prompts/{id}/versions|Append a revision: content is required, activate false stores it without switching the prompt to it
GET|/api/prompts/{id}/versions/{version}|One revision by its number
GET|/api/prompts/{id}/active|The revision a caller uses when it names none: the active one, its text included
POST|/api/prompts/{id}/activate|Point the prompt back at a revision it already has, without writing to the history
## Scrolling
POST|/api/scroll|Open a cursor on an index: the first page, the total and the scroll_id every next page is asked with
POST|/api/scroll/next|The next page of an open cursor, one call per page until a page comes back empty
POST|/api/scroll/clear|Release a cursor early, so the cluster drops the snapshot it holds
## Ingest
POST|/api/ingest|Build a core from topics: expand, one search per expanded term, tag, embed and bulk index. relevanceCheck scores the merged matches against the original query and drops what falls below relevanceThreshold
POST|/api/ingest/jobs|The same ingest as a background job, relevance pass included, 202 with an id to poll
GET|/api/ingest/jobs|Every job, newest first
GET|/api/ingest/jobs/{id}|One job with its counts and its log lines
DELETE|/api/ingest/jobs/{id}|Cancel a running job
GET|/api/ingest/log|One entry per successful ingest, with the request and what it created
## File ingestion
POST|/api/ingest/file|Upload a file: records read, mapping inferred, index written in batches
POST|/api/ingest/http|Import a file that already lives at a url: one JSON object, or SSE frames with stream=true
GET|/api/ingest/imports|The import ledger, newest first
## S3
POST|/api/ingest/s3|Import objects out of a bucket, one tenant at a time
GET|/api/ingest/s3/profiles|Every tenant profile, the default one flagged, no credential returned
POST|/api/ingest/s3/profiles|Define or replace one tenant profile while the service runs
DELETE|/api/ingest/s3/profiles/{id}|Remove one profile; the last one cannot go
## RAG
POST|/api/rag/synthesize|A cited answer over the hits a search returned
POST|/api/rag/chat|Retrieval and synthesis in one call, optionally framed by a persona
## Pipelines
GET|/api/pipeline|Every stored pipeline, newest change first
GET|/api/pipeline/components|The components a pipeline is built from, each with the endpoint it mirrors
POST|/api/pipeline/seed|Write the seeded sample pipelines
GET|/api/pipeline/{id}|One pipeline, the whole JSON definition
POST|/api/pipeline|Create a pipeline; its steps are validated before they are stored
PUT|/api/pipeline/{id}|Update a pipeline and validate the whole definition again
DELETE|/api/pipeline/{id}|Delete a pipeline outright
POST|/api/pipeline/{id}/steps|Append a component, by its key or by the endpoint it mirrors
DELETE|/api/pipeline/{id}/steps/{stepId}|Remove one step by its id
POST|/api/pipeline/{id}/run|Run a pipeline: one result JSON with every step output and its time
POST|/api/pipeline/{id}/schedule|Run a pipeline on a timer: enabled, everyMs, the query and its next slot
DELETE|/api/pipeline/{id}/schedule|Switch a pipeline's schedule off and keep the runs it made
GET|/api/pipeline/{id}/runs|That pipeline's stored runs, newest first, each diffed against the run before it
GET|/api/pipeline/runs|The newest stored runs of every pipeline, newest first
## Export and reports
GET|/api/export/cores/{name}|A core as a downloadable file, ndjson or csv
GET|/api/reports/overview|Cores, documents, vectors, personas and ingest totals in one answer
## Samples
POST|/api/samples/import|Load the shipped sample documents into a source index
POST|/api/samples/import-quotes|Load the shipped quote corpus the same way
""";

    /** The page styling: the same dark, neon palette the browser app uses. */
    private static final String STYLE = """
<style>
:root { color-scheme: dark; }
* { box-sizing: border-box; }
body { margin: 0; background: #001010; color: #cdfff5; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
main { max-width: 1120px; margin: 0 auto; padding: 32px 20px 64px; }
h1 { margin: 0 0 8px; font-size: 1.5rem; letter-spacing: 3px; text-transform: uppercase; color: #00ffcc; }
h2 { margin: 34px 0 10px; font-size: 0.8rem; letter-spacing: 2px; text-transform: uppercase; color: #00ffcc; opacity: 0.85; }
.lede { color: rgba(205,255,245,0.75); font-size: 0.85rem; line-height: 1.65; margin: 0; }
a { color: #00f3ff; }
table { width: 100%; border-collapse: collapse; font-size: 0.8rem; }
th { text-align: left; padding: 6px 10px; border-bottom: 1px solid rgba(0,255,204,0.25); color: rgba(0,255,204,0.7); font-size: 0.68rem; letter-spacing: 1px; text-transform: uppercase; }
td { padding: 6px 10px; border-bottom: 1px solid rgba(0,255,204,0.1); vertical-align: top; line-height: 1.5; }
code { color: #00ffcc; word-break: break-word; }
.m { display: inline-block; min-width: 56px; text-align: center; padding: 1px 6px; border: 1px solid rgba(0,255,204,0.4); border-radius: 3px; font-size: 0.66rem; letter-spacing: 1px; }
.m.get { color: #00ffcc; }
.m.post { color: #7eb8ff; border-color: rgba(126,184,255,0.5); }
.m.put { color: #ffd166; border-color: rgba(255,209,102,0.5); }
.m.delete { color: #ff6b6b; border-color: rgba(255,107,107,0.5); }
.m.ws { color: #c792ff; border-color: rgba(199,146,255,0.5); }
.try { color: #ffd166; text-decoration: none; border-bottom: 1px dotted rgba(255,209,102,0.6); font-size: 0.7rem; letter-spacing: 1px; }
.try:hover { color: #fff0c2; }
#tester { margin: 24px 0 8px; border: 1px solid rgba(0,255,204,0.25); border-radius: 4px; padding: 14px; background: rgba(0,255,204,0.04); }
#tester .line { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
#tester input, #tester select, #tester textarea { background: #001a1a; border: 1px solid rgba(0,255,204,0.3); color: #00ffcc; font-family: inherit; font-size: 0.8rem; padding: 5px 8px; border-radius: 3px; }
#tester select#tMethod { width: 104px; text-align: center; letter-spacing: 1px; }
#tester .hint { margin: 6px 0 0; font-size: 0.7rem; line-height: 1.5; color: rgba(205,255,245,0.6); }
#tester input#tPath { flex: 1; min-width: 240px; }
#tester textarea { width: 100%; margin-top: 8px; resize: vertical; }
#tester button { background: transparent; border: 1px solid #00ffcc; color: #00ffcc; font-family: inherit; font-size: 0.75rem; letter-spacing: 2px; padding: 6px 14px; border-radius: 3px; cursor: pointer; }
#tester button:hover { background: #00ffcc; color: #001010; }
#tOut { margin: 10px 0 0; padding: 10px; background: rgba(0,0,0,0.5); border: 1px solid rgba(0,255,204,0.12); border-radius: 3px; font-size: 0.75rem; line-height: 1.55; max-height: 320px; overflow: auto; white-space: pre-wrap; word-break: break-word; color: rgba(205,255,245,0.9); }
#live { margin: 24px 0 8px; border: 1px solid rgba(0,255,204,0.25); border-radius: 4px; padding: 14px; background: rgba(0,255,204,0.04); }
#live .line { display: flex; gap: 14px; flex-wrap: wrap; align-items: center; }
#live button { background: transparent; border: 1px solid #00ffcc; color: #00ffcc; font-family: inherit; font-size: 0.72rem; letter-spacing: 2px; padding: 4px 12px; border-radius: 3px; cursor: pointer; }
#live button:hover { background: #00ffcc; color: #001010; }
#lState { font-size: 0.68rem; letter-spacing: 2px; padding: 2px 8px; border-radius: 3px; border: 1px solid rgba(255,107,107,0.5); color: #ff6b6b; }
#lState.on { border-color: rgba(0,255,204,0.6); color: #00ffcc; box-shadow: 0 0 8px rgba(0,255,204,0.35); }
.meta { color: rgba(205,255,245,0.6); font-size: 0.7rem; letter-spacing: 1px; }
.events { margin-top: 10px; max-height: 280px; overflow: auto; display: flex; flex-direction: column; gap: 6px; }
.ev { border-left: 2px solid rgba(0,255,204,0.35); padding: 4px 10px; font-size: 0.74rem; line-height: 1.5; background: rgba(0,0,0,0.35); }
.ev.fresh { animation: flash 1.2s ease-out; }
@keyframes flash { from { background: rgba(0,255,204,0.22); } to { background: rgba(0,0,0,0.35); } }
.ev .toks { color: #ffd166; }
.ev .prompt { color: rgba(205,255,245,0.65); font-size: 0.7rem; }
#glance { display: grid; grid-template-columns: repeat(auto-fit, minmax(232px, 1fr)); gap: 10px; margin: 22px 0 4px; }
.card { border: 1px solid rgba(0,255,204,0.22); border-radius: 4px; padding: 10px 12px; background: rgba(0,255,204,0.04); }
.card .label { display: block; font-size: 0.62rem; letter-spacing: 2px; text-transform: uppercase; color: rgba(0,255,204,0.6); }
.card .value { display: block; margin-top: 4px; font-size: 1.05rem; letter-spacing: 1px; color: #00ffcc; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.card .sub { display: block; margin-top: 3px; font-size: 0.68rem; line-height: 1.5; color: rgba(205,255,245,0.62); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.card .sub.wrap { white-space: normal; }
.card button { margin-top: 8px; background: transparent; border: 1px solid #00ffcc; color: #00ffcc; font-family: inherit; font-size: 0.66rem; letter-spacing: 2px; padding: 3px 10px; border-radius: 3px; cursor: pointer; }
.card button:hover { background: #00ffcc; color: #001010; }
#drill { display: flex; gap: 8px; flex-wrap: wrap; margin-top: 8px; }
#drill .chip { border: 1px solid rgba(0,255,204,0.22); border-radius: 3px; padding: 3px 8px; font-size: 0.68rem; line-height: 1.4; color: rgba(205,255,245,0.75); }
#drill .chip b { color: #00ffcc; letter-spacing: 1px; }
#drill .chip .toks { color: #ffd166; }
.dot { display: inline-block; width: 8px; height: 8px; border-radius: 50%; margin-right: 5px; background: #ff6b6b; box-shadow: 0 0 6px rgba(255,107,107,0.6); }
.dot.up { background: #00ffcc; box-shadow: 0 0 6px rgba(0,255,204,0.6); }
</style>
""";

    /** The tester: a TEST link loads a row, SEND posts it and prints the answer. */
    private static final String SCRIPT = """
<script>
function pick(method, path) {
  document.getElementById('tMethod').value = method;
  document.getElementById('tPath').value = path;
  document.getElementById('tOut').textContent = method + ' ' + path + ' loaded - edit the body, then SEND.';
  document.getElementById('tester').scrollIntoView({ behavior: 'smooth', block: 'center' });
  return false;
}
// The arguments box: a JSON object when it parses as one, otherwise the text as a query string.
function readArgs() {
  var raw = document.getElementById('tBody').value.trim();
  if (!raw) { return null; }
  try {
    return JSON.parse(raw);
  } catch (ignore) {
    return raw;
  }
}
// The address a GET, DELETE or WS call uses: the object's own fields, or the query string typed in.
function withQuery(path, parsed) {
  var pairs = [];
  if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
    for (var key in parsed) {
      if (!Object.prototype.hasOwnProperty.call(parsed, key)) { continue; }
      var value = parsed[key];
      if (value === null || value === undefined) { continue; }
      if (Array.isArray(value)) {
        for (var i = 0; i < value.length; i += 1) {
          pairs.push(encodeURIComponent(key) + '=' + encodeURIComponent(value[i]));
        }
      } else if (typeof value === 'object') {
        pairs.push(encodeURIComponent(key) + '=' + encodeURIComponent(JSON.stringify(value)));
      } else {
        pairs.push(encodeURIComponent(key) + '=' + encodeURIComponent(value));
      }
    }
  } else if (typeof parsed === 'string' && parsed) {
    pairs.push(parsed.replace(/^[?&]/, ''));
  }
  if (!pairs.length) { return path; }
  return path + (path.indexOf('?') < 0 ? '?' : '&') + pairs.join('&');
}
async function send() {
  var method = document.getElementById('tMethod').value.trim().toUpperCase();
  var path = document.getElementById('tPath').value.trim();
  var parsed = readArgs();
  var out = document.getElementById('tOut');
  if (method === 'WS') {
    out.textContent = 'WebSocket: websocat ws://localhost:8080' + withQuery(path, parsed)
      + '   (or: wscat -c ws://localhost:8080' + withQuery(path, parsed) + ')';
    return;
  }
  var target = path;
  var options = { method: method, headers: { 'Accept': 'application/json' } };
  var sendsBody = method === 'POST' || method === 'PUT' || method === 'PATCH';
  if (sendsBody && parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(parsed);
  } else if (parsed) {
    // everything else travels in the address: a GET has no body, and a typed query string is one
    target = withQuery(path, parsed);
  }
  out.textContent = 'Sending ' + method + ' ' + target + ' ...';
  try {
    var response = await fetch(target, options);
    var text = await response.text();
    try {
      text = JSON.stringify(JSON.parse(text), null, 2);
    } catch (ignore) {
      // not JSON: the streamed and file endpoints answer in frames or plain text
    }
    out.textContent = 'HTTP ' + response.status + ' ' + response.statusText
      + String.fromCharCode(10) + method + ' ' + target
      + String.fromCharCode(10, 10) + text;
  } catch (error) {
    out.textContent = 'Request failed: ' + error;
  }
}

// The telemetry panel: the newest records are read once from /api/telemetry, then every completed
// model call arrives on /ws/telemetry and is put on top of the list, so the totals move as tokens
// are spent instead of after a reload.
var socket = null;
var live = false;
var calls = 0;
var tin = 0;
var tout = 0;

function esc(text) {
  var holder = document.createElement('div');
  holder.textContent = text === null || text === undefined ? '' : String(text);
  return holder.innerHTML;
}
function fmt(number) { return Number(number || 0).toLocaleString(); }
function paintLive() {
  var state = document.getElementById('lState');
  state.textContent = live ? 'LIVE' : 'OFFLINE';
  state.className = live ? 'on' : '';
  document.getElementById('lButton').textContent = live ? 'DISCONNECT' : 'CONNECT';
}
function paintTotals() {
  document.getElementById('lTotals').textContent =
    fmt(calls) + ' calls / ' + fmt(tin) + ' in / ' + fmt(tout) + ' out tokens';
}
function setSubs(count) {
  document.getElementById('lSubs').textContent = fmt(count) + ' subscriber' + (count === 1 ? '' : 's');
}
// The day's budget of the active endpoint: how much of the cap is spent and whether it is blocking
function paintBudget(budget) {
  var line = document.getElementById('lBudget');
  if (!budget) { line.textContent = 'budget: none'; return; }
  var cap = Number(budget.dailyTokens || 0);
  if (cap <= 0) {
    line.textContent = 'budget: no cap on ' + (budget.endpoint || 'the active host');
    return;
  }
  line.textContent = 'budget ' + fmt(budget.used) + ' / ' + fmt(cap) + ' tokens today'
    + (budget.blocked ? ' - BLOCKED' : budget.exceeded ? ' - SPENT (warn mode)' : '');
}
function addRow(record, fresh) {
  var empty = document.getElementById('lEmpty');
  if (empty) { empty.parentNode.removeChild(empty); }
  var list = document.getElementById('lList');
  var usage = record.usage || {};
  var when = record.created ? new Date(record.created * 1000).toLocaleTimeString() : '';
  var row = document.createElement('div');
  row.className = fresh ? 'ev fresh' : 'ev';
  row.innerHTML = '<span class="meta">' + esc(when) + '</span> <b>' + esc(record.operation || 'call')
    + '</b> <span class="meta">' + esc(record.connection || '') + '</span> <code>' + esc(record.model || '')
    + '</code> <span class="toks">' + fmt(usage.prompt_tokens) + ' in / ' + fmt(usage.completion_tokens)
    + ' out</span><div class="prompt">' + esc(record.prompt || '') + '</div>';
  list.insertBefore(row, list.firstChild);
  while (list.children.length > 40) { list.removeChild(list.lastChild); }
}
function onEvent(record) {
  addRow(record, true);
  var usage = record.usage || {};
  calls += 1;
  tin += Number(usage.prompt_tokens || 0);
  tout += Number(usage.completion_tokens || 0);
  paintTotals();
}
async function loadHistory() {
  try {
    var response = await fetch('/api/telemetry?limit=10');
    var body = await response.json();
    var data = body.data || [];
    for (var i = data.length - 1; i >= 0; i--) { addRow(data[i], false); }
    var totals = body.totals || {};
    calls = Number(totals.calls || 0);
    tin = Number(totals.prompt_tokens || 0);
    tout = Number(totals.completion_tokens || 0);
    paintTotals();
    paintBudget(body.budget);
    setSubs(Number(body.subscribers || 0));
  } catch (error) {
    var empty = document.getElementById('lEmpty');
    if (empty) { empty.textContent = 'The history could not be read; live events still arrive below.'; }
  }
}
function toggleLive() {
  if (live && socket) { socket.close(); return; }
  var proto = location.protocol === 'https:' ? 'wss://' : 'ws://';
  try {
    socket = new WebSocket(proto + location.host + '/ws/telemetry');
  } catch (error) {
    document.getElementById('lState').textContent = 'UNAVAILABLE';
    return;
  }
  socket.onopen = function () { live = true; paintLive(); };
  socket.onmessage = function (event) {
    var frame;
    try { frame = JSON.parse(event.data); } catch (ignore) { return; }
    if (frame.object === 'telemetry.subscribed') { setSubs(Number(frame.subscribers || 0)); return; }
    if (frame.object === 'telemetry.event' && frame.data) { onEvent(frame.data); }
  };
  socket.onclose = function () { live = false; paintLive(); };
  socket.onerror = function () { /* onclose follows, so the panel reports itself */ };
}

// The at-a-glance strip: the host every model call goes to and whether it answers, the network's
// own trail and the conversations stored, so the page reports the service before a call is made.
// Every card is read on load and again every twenty seconds; a card that cannot be read says so
// instead of showing a zero that looks like an idle service.
function dot(up) { return '<span class="dot' + (up ? ' up' : '') + '"></span>'; }
// A glance value is painted only when its card is on the page, so one missing element can never
// stop the cards after it from being read and the strip never stays half empty.
function paint(id, text) {
  var node = document.getElementById(id);
  if (node) { node.textContent = text; }
}
var activeEndpoint = '';
var autoTested = false;
async function loadGlance() {
  try {
    var health = await (await fetch('/api/health')).json();
    paint('gHealth', health.ollama && health.elasticsearch
      ? 'both up' : health.ollama || health.elasticsearch ? 'degraded' : 'both down');
    var healthSub = document.getElementById('gHealthSub');
    if (healthSub) {
      healthSub.innerHTML = dot(health.ollama) + 'OLLAMA ' + fmt(health.models) + ' models<br>'
        + dot(health.elasticsearch) + 'ELASTIC ' + fmt(health.cores) + ' cores · '
        + fmt(health.personas) + ' personas';
    }
  } catch (error) {
    paint('gHealth', 'unreadable');
    paint('gHealthSub', 'health could not be read');
  }
  try {
    var endpoints = await (await fetch('/api/llm/endpoints')).json();
    var active = endpoints.active || 'none';
    activeEndpoint = active === 'none' ? '' : active;
    var row = (endpoints.endpoints || []).filter(function (item) { return item.id === active; })[0] || {};
    paint('gEndpoint', active);
    paint('gEndpointSub', (row.baseUrl || '')
      + (row.chatModel ? ' · ' + row.chatModel : '')
      + ' · ' + fmt(endpoints.count) + ' hosts in the index');
  } catch (error) {
    paint('gEndpoint', 'unknown');
    paint('gEndpointSub', 'the endpoint index could not be read');
  }
  try {
    var log = await (await fetch('/api/network/log?limit=1')).json();
    var newest = (log.events || [])[0] || {};
    paint('gNetwork', fmt(log.total) + ' events');
    paint('gNetworkSub', newest.kind
      ? (newest.kind + ' · ' + (newest.conversation || '') + ' · ' + (newest.created_at || ''))
      : 'no turn run yet - POST /api/network/chat');
  } catch (error) {
    paint('gNetwork', 'unknown');
    paint('gNetworkSub', 'the network trail could not be read');
  }
  try {
    var talks = await (await fetch('/api/chat/conversation?limit=100')).json();
    var data = talks.data || [];
    paint('gConversations', fmt(data.length) + ' stored');
    paint('gConversationsSub', data.length
      ? ('newest ' + (data[0].id || '') + ' · ' + (data[0].created_at || data[0].created || ''))
      : 'no conversation yet');
  } catch (error) {
    paint('gConversations', 'unknown');
    paint('gConversationsSub', 'the conversations could not be read');
  }
  try {
    var rank = await (await fetch('/api/llm/fastest')).json();
    var order = rank.ranking || [];
    // With no test behind it the card names the host the service uses now, so it is never a dash
    paint('gFastest', rank.fastest || activeEndpoint || 'not tested yet');
    paint('gFastestSub', order.length
      ? (order.join(' > ') + (rank.testedAt ? ' · ' + rank.testedAt : ''))
      : 'no speed test yet - ranking the hosts of the index...');
    if (!order.length && !autoTested) { autoTested = true; autoRank(); }
  } catch (error) {
    paint('gFastest', activeEndpoint || 'unknown');
    paint('gFastestSub', 'ranking the hosts of the index...');
    if (!autoTested) { autoTested = true; autoRank(); }
  }
  try {
    var usage = await (await fetch('/api/llm/usage?limit=1')).json();
    var rows = usage.operations || [];
    var drill = document.getElementById('drill');
    if (drill) {
      drill.innerHTML = rows.length ? rows.map(function (row) {
        return '<span class="chip"><b>' + esc(row.operation || 'call') + '</b> '
          + fmt(row.calls) + ' calls <span class="toks">' + fmt(row.prompt_tokens) + ' in / '
          + fmt(row.completion_tokens) + ' out</span></span>';
      }).join('') : '<span class="chip">no call yet</span>';
    }
  } catch (error) {
    var drillFallback = document.getElementById('drill');
    if (drillFallback) {
      drillFallback.innerHTML = '<span class="chip">the drilldown could not be read</span>';
    }
  }
}
// One speed test on load, so a service nobody has ranked yet still fills the card in. The ranking
// is kept server-side, so this is one short ping per host and nothing at all after that.
async function autoRank() {
  try {
    await fetch('/api/llm/speed-test', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ runs: 1 })
    });
  } catch (error) {
    paint('gFastestSub', 'the hosts could not be pinged');
  }
  loadGlance();
}
// TEST NOW runs one speed test and repaints the ranking, so the card is never a stale guess.
async function runSpeedTest() {
  var button = document.getElementById('gTest');
  button.textContent = 'TESTING...';
  button.disabled = true;
  try {
    await fetch('/api/llm/speed-test', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ runs: 1 })
    });
  } finally {
    button.textContent = 'TEST NOW';
    button.disabled = false;
    loadGlance();
  }
}

paintLive();
paintTotals();
loadGlance();
setInterval(loadGlance, 20000);
loadHistory();
toggleLive();
</script>
""";

    /** The page itself: the tester, then one table per section, built from the catalog per request. */
    @GetMapping(value = {"/", "/index.html"}, produces = MediaType.TEXT_HTML_VALUE)
    public String page() {
        StringBuilder html = new StringBuilder(16384);
        html.append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<link rel=\"icon\" href=\"/favicon.ico\">")
                .append("<title>tactical-core API</title>")
                .append(STYLE)
                .append("</head><body><main><h1>tactical-core API</h1>")
                .append("<p class=\"lede\">Every endpoint of the service, one row each. ")
                .append("A GET path opens its answer directly; every row carries a ")
                .append("<span class=\"try\">TEST</span> link that loads the request into the tester ")
                .append("below, so a call can be sent from this page. ")
                .append("<a href=\"/api/help\">/api/help</a> answers the same calls as JSON, and ")
                .append("<a href=\"/api/help?format=text\">format=text</a> prints them as copy-paste ")
                .append("curl commands, <a href=\"/api/health\">/api/health</a> reports both dependencies, ")
                .append("and <a href=\"/api/telemetry\">/api/telemetry</a> reads the usage records the ")
                .append("<code>ws://localhost:8080/ws/telemetry</code> socket streams live. The ")
                .append("Live telemetry panel under the tester puts every completed model call on top ")
                .append("of its list as it happens, with the running token totals beside it. ")
                .append("<a href=\"/chat\">/chat</a> is the chat page: pick a host, then talk to it.</p>")
                .append("<section id=\"glance\">")
                .append("<div class=\"card\"><span class=\"label\">Active endpoint</span>")
                .append("<span class=\"value\" id=\"gEndpoint\">-</span>")
                .append("<span class=\"sub\" id=\"gEndpointSub\">reading the endpoint index...</span></div>")
                .append("<div class=\"card\"><span class=\"label\">Fastest endpoint</span>")
                .append("<span class=\"value\" id=\"gFastest\">-</span>")
                .append("<span class=\"sub wrap\" id=\"gFastestSub\">reading the last speed test...</span>")
                .append("<button id=\"gTest\" onclick=\"runSpeedTest()\">TEST NOW</button></div>")
                .append("<div class=\"card\"><span class=\"label\">Network</span>")
                .append("<span class=\"value\" id=\"gNetwork\">-</span>")
                .append("<span class=\"sub\" id=\"gNetworkSub\">reading the network trail...</span></div>")
                .append("<div class=\"card\"><span class=\"label\">Conversations</span>")
                .append("<span class=\"value\" id=\"gConversations\">-</span>")
                .append("<span class=\"sub\" id=\"gConversationsSub\">reading the conversations...</span></div>")
                .append("<div class=\"card\"><span class=\"label\">Dependencies</span>")
                .append("<span class=\"value\" id=\"gHealth\">-</span>")
                .append("<span class=\"sub wrap\" id=\"gHealthSub\">reading health...</span></div>")
                .append("</section>")
                .append("<section id=\"tester\"><h2>Try a request</h2>")
                .append("<div class=\"line\"><select id=\"tMethod\"><option>GET</option><option>POST</option>")
                .append("<option>PUT</option><option>DELETE</option><option>WS</option></select>")
                .append("<input id=\"tPath\" value=\"/api/health\">")
                .append("<button onclick=\"send()\">SEND</button></div>")
                .append("<textarea id=\"tBody\" rows=\"4\" spellcheck=\"false\">{}</textarea>")
                .append("<p class=\"hint\">Arguments: a JSON object such as {\"limit\": 5}, or a plain ")
                .append("query string such as limit=5. A GET, DELETE or WS call puts them in the address ")
                .append("as query parameters; a POST or PUT sends the object as the JSON body.</p>")
                .append("<pre id=\"tOut\">Pick TEST on any row, edit the body, then SEND.</pre>")
                .append("</section>")
                .append("<section id=\"live\"><h2>Live telemetry</h2>")
                .append("<div class=\"line\"><span id=\"lState\">OFFLINE</span>")
                .append("<span id=\"lSubs\" class=\"meta\">0 subscribers</span>")
                .append("<span id=\"lTotals\" class=\"meta\">0 calls / 0 in / 0 out tokens</span>")
                .append("<span id=\"lBudget\" class=\"meta\">budget: none</span>")
                .append("<button id=\"lButton\" onclick=\"toggleLive()\">CONNECT</button></div>")
                .append("<div id=\"drill\"><span class=\"chip\">no call yet</span></div>")
                .append("<div id=\"lList\" class=\"events\"><div id=\"lEmpty\" class=\"meta\">")
                .append("No model call recorded yet.</div></div>")
                .append("</section>");

        boolean open = false;
        for (String raw : CATALOG.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("## ")) {
                if (open) {
                    html.append("</tbody></table>");
                }
                html.append("<h2>").append(escape(line.substring(3))).append("</h2>")
                        .append("<table><thead><tr><th>Method</th><th>Path</th><th>What it does</th>")
                        .append("<th>Test</th></tr></thead><tbody>");
                open = true;
                continue;
            }
            int first = line.indexOf('|');
            int second = line.indexOf('|', first + 1);
            if (first < 0 || second < 0) {
                continue;
            }
            String method = line.substring(0, first).trim();
            String path = line.substring(first + 1, second).trim();
            String what = line.substring(second + 1).trim();
            String safePath = escape(path);
            String test = "<a class=\"try\" href=\"#\" onclick=\"return pick('" + method + "','" + safePath
                    + "')\">TEST</a>";

            html.append("<tr><td><span class=\"m ").append(method.toLowerCase()).append("\">")
                    .append(escape(method)).append("</span></td><td>");
            if ("GET".equalsIgnoreCase(method)) {
                // a GET is a real link: the browser opens the answer in a new tab
                html.append("<a href=\"").append(safePath).append("\" target=\"_blank\" rel=\"noreferrer\"><code>")
                        .append(safePath).append("</code></a>");
            } else {
                html.append("<code>").append(safePath).append("</code>");
            }
            html.append("</td><td>").append(escape(what)).append("</td><td>").append(test)
                    .append("</td></tr>");
        }
        if (open) {
            html.append("</tbody></table>");
        }
        html.append(SCRIPT).append("</main></body></html>");
        return html.toString();
    }

    /** Text as HTML: the three characters that would otherwise be read as markup. */
    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
