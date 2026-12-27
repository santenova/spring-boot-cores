package com.tactical.core.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /chat - the chat page. It carries the four things a browser needs to talk to the service: a
 * selector for the LLM endpoint index (changing it activates that host), a voice selector over the
 * persona registry read from GET /api/personas, a picker over the stored conversations read from
 * GET /api/chat/conversation, and a new button that starts a thread which is not stored yet. Every
 * turn streams from POST /api/chat/stream and is then stored by POST /api/chat/conversation with
 * reply=false, so the thread lives in the cluster and a follow-up continues it.
 */
@RestController
public class ChatPage {

    private static final String PAGE = """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<link rel="icon" href="/favicon.ico">
<title>tactical-core chat</title>
<style>
* { box-sizing: border-box; }
html, body { height: 100%; }
body {
  margin: 0; background: #000a0a; color: #d6fffa;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 15px; line-height: 1.55; display: flex; flex-direction: column;
}
header {
  display: flex; flex-wrap: wrap; gap: 14px; align-items: center; justify-content: space-between;
  padding: 14px 20px; border-bottom: 1px solid rgba(0,255,204,0.2);
  background: rgba(0,20,20,0.92); position: sticky; top: 0; z-index: 2;
}
.brand { color: #00ffcc; letter-spacing: 3px; font-size: 13px; text-transform: uppercase; text-shadow: 0 0 10px rgba(0,255,204,0.45); }
.brand span { color: #7eb8ff; }
.host { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; font-size: 11px; letter-spacing: 2px; text-transform: uppercase; color: rgba(0,255,204,0.75); }
select {
  background: rgba(0,20,20,0.9); color: #00ffcc; border: 1px solid rgba(0,255,204,0.35);
  padding: 6px 10px; font-family: inherit; font-size: 13px; letter-spacing: 1px; outline: none;
}
select:focus { border-color: #00ffcc; box-shadow: 0 0 8px rgba(0,255,204,0.25); }
#hostnote { color: rgba(214,255,250,0.55); letter-spacing: 1px; text-transform: none; }
main { flex: 1; overflow-y: auto; padding: 22px 20px 10px; display: flex; flex-direction: column; gap: 14px; }
.turn { max-width: 880px; width: 100%; }
.turn .who { font-size: 11px; letter-spacing: 2px; color: rgba(0,255,204,0.65); margin-bottom: 5px; }
.turn .body { white-space: pre-wrap; overflow-wrap: anywhere; padding: 11px 14px; border: 1px solid rgba(0,255,204,0.18); background: rgba(0,20,20,0.55); }
.turn.user { align-self: flex-end; }
.turn.user .who { text-align: right; color: #7eb8ff; }
.turn.user .body { border-color: rgba(126,184,255,0.35); background: rgba(10,25,40,0.6); }
.turn.assistant .body { border-left: 2px solid #00ffcc; }
.empty { color: rgba(214,255,250,0.45); font-size: 13px; padding-top: 8px; }
form { border-top: 1px solid rgba(0,255,204,0.2); background: rgba(0,15,15,0.95); padding: 14px 20px 18px; }
textarea {
  width: 100%; resize: vertical; min-height: 64px; background: rgba(0,20,20,0.85);
  border: 1px solid rgba(0,255,204,0.3); color: #d6fffa; font-family: inherit; font-size: 15px;
  padding: 11px 13px; outline: none;
}
textarea:focus { border-color: #00ffcc; box-shadow: 0 0 10px rgba(0,255,204,0.18); }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; margin-top: 10px; }
button {
  font-family: inherit; font-size: 12px; letter-spacing: 2px; text-transform: uppercase;
  background: transparent; color: #00ffcc; border: 1px solid #00ffcc;
  padding: 9px 18px; cursor: pointer; transition: all 0.18s;
}
button:hover:not(:disabled) { background: #00ffcc; color: #000; box-shadow: 0 0 16px rgba(0,255,204,0.5); }
button:disabled { opacity: 0.4; cursor: not-allowed; }
#new { padding: 6px 14px; font-size: 11px; }
#conversation { max-width: 300px; }
#persona { max-width: 240px; }
#model { max-width: 260px; }
#status { font-size: 12px; letter-spacing: 1px; color: rgba(0,255,204,0.65); }
#network { accent-color: #00ffcc; width: 15px; height: 15px; margin: 0; cursor: pointer; }
#networknote { color: rgba(214,255,250,0.55); letter-spacing: 1px; text-transform: none; }
@media (max-width: 620px) {
  body { font-size: 14px; }
  header, main, form { padding-left: 12px; padding-right: 12px; }
}
</style>
</head>
<body>
<header>
  <div class="brand">tactical <span>core</span> / chat</div>
  <div class="host">
    <label for="endpoint">host</label>
    <select id="endpoint"></select>
    <span id="hostnote">loading the endpoint index ...</span>
  </div>
  <div class="host">
    <label for="model">model</label>
    <select id="model"></select>
  </div>
  <div class="host">
    <label for="persona">voice</label>
    <select id="persona"></select>
  </div>
  <div class="host">
    <label for="network">network</label>
    <input id="network" type="checkbox">
    <span id="networknote">personas plan, hand off, merge</span>
  </div>
  <div class="host">
    <label for="conversation">thread</label>
    <select id="conversation"></select>
    <button id="new" type="button" title="Start a new conversation">new</button>
  </div>
</header>
<main id="thread">
  <div class="empty" id="empty">No turns yet. Pick a host, then ask it anything.</div>
</main>
<form id="composer">
  <textarea id="prompt" rows="2" placeholder="Ask the active host ... (Enter sends, Shift+Enter adds a line)"></textarea>
  <div class="actions">
    <button id="send" type="submit">send</button>
    <span id="status"></span>
  </div>
</form>
<script>
var conversationId = null;
var busy = false;
var thread = document.getElementById('thread');
var prompt = document.getElementById('prompt');
var select = document.getElementById('endpoint');
var statusLine = document.getElementById('status');
var sendButton = document.getElementById('send');
var hostNote = document.getElementById('hostnote');
var conversationSelect = document.getElementById('conversation');
var personaSelect = document.getElementById('persona');
/* the chat model of this thread: the first option leaves the host's own configured model in place */
var modelSelect = document.getElementById('model');
/* on: the turn is planned into subtasks and answered by several personas, off: one voice streams */
var networkToggle = document.getElementById('network');
/* the turns of the open thread; not named "history", which a browser already owns */
var threadTurns = [];

/* The voice picker: every imported persona, and the default voice as the first option */
async function loadPersonas() {
  try {
    var response = await fetch('/api/personas');
    if (!response.ok) throw new Error('HTTP ' + response.status);
    var rows = await response.json();
    personaSelect.innerHTML = '';
    var fallback = document.createElement('option');
    fallback.value = '';
    fallback.textContent = 'auto (default voice)';
    personaSelect.appendChild(fallback);
    (rows || []).forEach(function (row) {
      var option = document.createElement('option');
      option.value = row.id;
      option.textContent = row.name || row.id;
      personaSelect.appendChild(option);
    });
  } catch (error) {
    personaSelect.innerHTML = '';
    var only = document.createElement('option');
    only.value = '';
    only.textContent = 'auto (default voice)';
    personaSelect.appendChild(only);
  }
}

/* The endpoint index: one option per host, the active one selected, its base URL underneath */
async function loadHosts() {
  try {
    var response = await fetch('/api/llm/endpoints');
    if (!response.ok) throw new Error('HTTP ' + response.status);
    var body = await response.json();
    var rows = body.endpoints || [];
    select.innerHTML = '';
    rows.forEach(function (row) {
      var option = document.createElement('option');
      option.value = row.id;
      option.textContent = row.label + ' - ' + row.chatModel;
      if (row.id === body.active) option.selected = true;
      select.appendChild(option);
    });
    var active = rows.filter(function (row) { return row.id === body.active; })[0];
    hostNote.textContent = active ? active.baseUrl + ' / token ' + active.apiKey : 'no host in the index';
  } catch (error) {
    hostNote.textContent = 'endpoint index unavailable: ' + error.message;
  }
}

/* The model picker: every id the active host serves, with the host's own model as the default */
async function loadModels(keep) {
  var wanted = keep || modelSelect.value;
  try {
    var response = await fetch('/api/models');
    if (!response.ok) throw new Error('HTTP ' + response.status);
    var rows = await response.json();
    modelSelect.innerHTML = '';
    var own = document.createElement('option');
    own.value = '';
    own.textContent = 'host default';
    modelSelect.appendChild(own);
    (rows || []).forEach(function (id) {
      var option = document.createElement('option');
      option.value = id;
      option.textContent = id;
      modelSelect.appendChild(option);
    });
    /* a model the host still serves stays picked across a reload or a host switch */
    if (wanted && (rows || []).indexOf(wanted) >= 0) modelSelect.value = wanted;
  } catch (error) {
    modelSelect.innerHTML = '';
    var only = document.createElement('option');
    only.value = '';
    only.textContent = 'host default';
    modelSelect.appendChild(only);
  }
}

/* A stored thread keeps the model it was answered with, when the host still serves it */
function selectModel(id) {
  var found = Array.prototype.some.call(modelSelect.options, function (option) { return option.value === id; });
  if (found) modelSelect.value = id;
}

/* Changing the selector makes that host the one every model call goes to */
select.addEventListener('change', async function () {
  statusLine.textContent = 'switching to ' + select.value + ' ...';
  try {
    var response = await fetch('/api/llm/endpoints/' + encodeURIComponent(select.value) + '/activate', { method: 'POST' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    statusLine.textContent = '';
    loadHosts();
    /* the new host serves its own models, so the picker is filled again */
    loadModels();
  } catch (error) {
    statusLine.textContent = 'could not switch: ' + error.message;
  }
});

/* One turn on the thread: who said it, and the text as it arrives */
function bubble(role, text) {
  var node = document.createElement('div');
  node.className = 'turn ' + role;
  var who = document.createElement('div');
  who.className = 'who';
  who.textContent = role === 'user' ? 'you' : 'host';
  var body = document.createElement('div');
  body.className = 'body';
  body.textContent = text || '';
  node.appendChild(who);
  node.appendChild(body);
  thread.appendChild(node);
  thread.scrollTop = thread.scrollHeight;
  return body;
}

/* The stored threads: one option each, with a first option for a conversation not yet stored */
function threadLabel(conversation) {
  var messages = conversation.messages || [];
  var first = '';
  for (var index = 0; index < messages.length; index += 1) {
    if (messages[index].role === 'user') { first = messages[index].content || ''; break; }
  }
  if (!first) first = conversation.id || 'conversation';
  if (first.length > 52) first = first.slice(0, 52) + '...';
  return first;
}

async function loadConversations(keep) {
  try {
    var response = await fetch('/api/chat/conversation?limit=40');
    if (!response.ok) throw new Error('HTTP ' + response.status);
    var body = await response.json();
    var rows = body.data || [];
    conversationSelect.innerHTML = '';
    var fresh = document.createElement('option');
    fresh.value = '';
    fresh.textContent = 'new conversation';
    conversationSelect.appendChild(fresh);
    rows.forEach(function (row) {
      var option = document.createElement('option');
      option.value = row.id;
      option.textContent = threadLabel(row);
      conversationSelect.appendChild(option);
    });
    conversationSelect.value = keep || '';
    return rows;
  } catch (error) {
    conversationSelect.innerHTML = '';
    var fallback = document.createElement('option');
    fallback.value = '';
    fallback.textContent = 'new conversation';
    conversationSelect.appendChild(fallback);
    return [];
  }
}

/* The thread area: the stored turns of one conversation, or the note a fresh one starts with */
function showEmpty() {
  var note = document.createElement('div');
  note.className = 'empty';
  note.id = 'empty';
  note.textContent = 'No turns yet. Pick a host, then ask it anything.';
  thread.appendChild(note);
}

function renderThread(messages) {
  thread.innerHTML = '';
  threadTurns = messages.map(function (message) {
    return { role: message.role === 'user' ? 'user' : 'assistant', content: message.content || '' };
  });
  if (!messages.length) {
    showEmpty();
    return;
  }
  messages.forEach(function (message) {
    bubble(message.role === 'user' ? 'user' : 'assistant', message.content || '');
  });
  thread.scrollTop = thread.scrollHeight;
}

/* Opening a stored thread reads it back; the next turn appends to the same id */
async function openConversation(id) {
  if (!id) {
    startNew();
    return;
  }
  statusLine.textContent = 'opening ' + id + ' ...';
  try {
    var response = await fetch('/api/chat/conversation/' + encodeURIComponent(id));
    var conversation = await response.json();
    if (!response.ok) {
      throw new Error((conversation && conversation.error && conversation.error.message) || 'HTTP ' + response.status);
    }
    conversationId = conversation.id || id;
    conversationSelect.value = conversationId;
    if (conversation.persona) personaSelect.value = conversation.persona;
    if (conversation.model) selectModel(conversation.model);
    renderThread(conversation.messages || []);
    statusLine.textContent = (conversation.persona || 'default voice') + ' / ' + (conversation.model || modelSelect.value || 'host default');
  } catch (error) {
    statusLine.textContent = 'could not open: ' + error.message;
    conversationSelect.value = conversationId || '';
  }
}

/* A new conversation: nothing is stored until its first turn is sent */
function startNew() {
  conversationId = null;
  renderThread([]);
  statusLine.textContent = '';
  conversationSelect.value = '';
  prompt.focus();
}

/* The finished pair is stored with reply=false: the turns are kept and no second model call is made */
async function store(turns, answer) {
  var created = !conversationId;
  var url = conversationId
    ? '/api/chat/conversation/' + encodeURIComponent(conversationId)
    : '/api/chat/conversation';
  var messages = [{ role: 'user', content: turns[turns.length - 1].content }];
  if (answer) messages.push({ role: 'assistant', content: answer });
  var response = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ reply: false, messages: messages })
  });
  var conversation = await response.json();
  if (!response.ok) {
    throw new Error((conversation && conversation.error && conversation.error.message) || 'HTTP ' + response.status);
  }
  conversationId = conversation.id || conversationId;
  if (created) loadConversations(conversationId);
}

/* The answer streams in from /api/chat/stream, one delta at a time, and the stored thread is
   written afterwards, so the page shows the words as the host produces them */
async function send() {
  var text = prompt.value.trim();
  if (!text || busy) return;
  busy = true;
  sendButton.disabled = true;
  prompt.value = '';
  var empty = document.getElementById('empty');
  if (empty) empty.remove();
  bubble('user', text);
  var box = bubble('assistant', '');
  var turns = threadTurns.concat([{ role: 'user', content: text }]);
  var answer = '';
  statusLine.textContent = 'streaming from ' + select.value + ' ...';
  try {
    var request = { messages: turns };
    if (personaSelect.value) request.persona = personaSelect.value;
    /* the model the picker names; left empty, the host answers with the model it is configured for */
    if (modelSelect.value) request.model = modelSelect.value;
    /* the network answers in one piece: a plan, the persona calls behind it, then the merged answer */
    if (networkToggle.checked) {
      request.network = true;
      statusLine.textContent = 'the persona network is planning on ' + select.value + ' ...';
      var answered = await fetch('/api/chat', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(request)
      });
      var payload = await answered.json();
      if (!answered.ok) throw new Error(payload.error || 'HTTP ' + answered.status);
      answer = payload.answer || '';
      box.textContent = answer || '(the network returned no answer)';
      var trace = payload.network || {};
      statusLine.textContent = (trace.personas || []).join(' + ')
        + ' / ' + ((trace.plan || []).length) + ' subtasks / '
        + (trace.contextChars || 0) + ' chars of context';
      threadTurns = answer ? turns.concat([{ role: 'assistant', content: answer }]) : turns;
      await store(turns, answer);
      return;
    }
    var response = await fetch('/api/chat/stream', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(request)
    });
    if (!response.ok || !response.body) throw new Error('HTTP ' + response.status);
    var reader = response.body.getReader();
    var decoder = new TextDecoder();
    var buffer = '';
    while (true) {
      var chunk = await reader.read();
      if (chunk.done) break;
      buffer += decoder.decode(chunk.value, { stream: true });
      var cut = buffer.indexOf(String.fromCharCode(10, 10));
      while (cut >= 0) {
        var frame = buffer.slice(0, cut).trim();
        buffer = buffer.slice(cut + 2);
        cut = buffer.indexOf(String.fromCharCode(10, 10));
        if (frame.indexOf('data:') !== 0) continue;
        var payload = JSON.parse(frame.slice(5).trim());
        if (payload.error) throw new Error(payload.error);
        if (payload.delta) {
          answer += payload.delta;
          box.textContent = answer;
          thread.scrollTop = thread.scrollHeight;
        }
        if (payload.done) {
          statusLine.textContent = (payload.persona || personaSelect.value || 'default voice')
            + ' / ' + (payload.tokens || 0) + ' tokens';
        }
      }
    }
    if (!answer) box.textContent = '(the host returned no answer)';
    threadTurns = answer ? turns.concat([{ role: 'assistant', content: answer }]) : turns;
    await store(turns, answer);
  } catch (error) {
    if (!answer) box.textContent = 'Request failed: ' + error.message;
    statusLine.textContent = 'failed: ' + error.message;
  } finally {
    thread.scrollTop = thread.scrollHeight;
    busy = false;
    sendButton.disabled = false;
    prompt.focus();
  }
}

/* Enter sends, Shift+Enter adds a line */
prompt.addEventListener('keydown', function (event) {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault();
    send();
  }
});

document.getElementById('composer').addEventListener('submit', function (event) {
  event.preventDefault();
  send();
});

/* The thread picker opens a stored conversation; new starts one that is not stored yet */
conversationSelect.addEventListener('change', function () {
  openConversation(conversationSelect.value);
});

document.getElementById('new').addEventListener('click', function () {
  startNew();
});

/* On load the newest stored conversation is opened again, so a reload continues where it left off;
   a service with no stored thread yet starts on a new one */
async function boot() {
  await loadHosts();
  await loadModels();
  await loadPersonas();
  var rows = await loadConversations();
  if (rows.length) openConversation(rows[0].id);
  prompt.focus();
}

boot();
</script>
</body>
</html>
""";

    /** The page as one HTML document; every call it makes goes to the API it is served from. */
    @GetMapping(value = "/chat", produces = MediaType.TEXT_HTML_VALUE)
    public String page() {
        return PAGE;
    }
}
