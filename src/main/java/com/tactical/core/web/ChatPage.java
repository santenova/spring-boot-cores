package com.tactical.core.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /chat - the chat page. It carries the two things a browser needs to talk to the service: a
 * selector for the LLM endpoint index (changing it activates that host) and a conversation whose
 * every turn is stored by POST /api/chat/conversation, so the thread lives in the cluster and a
 * follow-up continues it. Nothing else is on the page - no persona picker, no settings - so it
 * stays a thin front end over the two endpoints it names.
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
#clear { border-color: rgba(255,51,51,0.6); color: #ff6b6b; }
#clear:hover { background: #ff3333; color: #fff; box-shadow: 0 0 16px rgba(255,51,51,0.45); }
#status { font-size: 12px; letter-spacing: 1px; color: rgba(0,255,204,0.65); }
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
</header>
<main id="thread">
  <div class="empty" id="empty">No turns yet. Pick a host, then ask it anything.</div>
</main>
<form id="composer">
  <textarea id="prompt" rows="2" placeholder="Ask the active host ... (Enter sends, Shift+Enter adds a line)"></textarea>
  <div class="actions">
    <button id="send" type="submit">send</button>
    <button id="clear" type="button">clear</button>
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

/* Changing the selector makes that host the one every model call goes to */
select.addEventListener('change', async function () {
  statusLine.textContent = 'switching to ' + select.value + ' ...';
  try {
    var response = await fetch('/api/llm/endpoints/' + encodeURIComponent(select.value) + '/activate', { method: 'POST' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    statusLine.textContent = '';
    loadHosts();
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

/* The stored thread's last answer: the reply the service appended to the turn just sent */
function lastAnswer(conversation) {
  var messages = conversation && conversation.messages ? conversation.messages : [];
  for (var index = messages.length - 1; index >= 0; index -= 1) {
    if (messages[index].role === 'assistant') return messages[index].content || '';
  }
  return '';
}

/* Every turn is stored by POST /api/chat/conversation, which answers it and appends the reply */
async function send() {
  var text = prompt.value.trim();
  if (!text || busy) return;
  busy = true;
  sendButton.disabled = true;
  prompt.value = '';
  var empty = document.getElementById('empty');
  if (empty) empty.remove();
  bubble('user', text);
  var box = bubble('assistant', 'thinking ...');
  statusLine.textContent = conversationId ? 'appending to ' + conversationId : 'new conversation';
  try {
    var url = conversationId
      ? '/api/chat/conversation/' + encodeURIComponent(conversationId)
      : '/api/chat/conversation';
    var response = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ messages: [{ role: 'user', content: text }] })
    });
    var conversation = await response.json();
    if (!response.ok) {
      throw new Error((conversation && conversation.error && conversation.error.message) || 'HTTP ' + response.status);
    }
    conversationId = conversation.id || conversationId;
    box.textContent = lastAnswer(conversation) || '(the host returned no answer)';
    statusLine.textContent = (conversation.persona || 'no persona') + ' / ' + (conversation.model || 'default model');
  } catch (error) {
    box.textContent = 'Request failed: ' + error.message;
    statusLine.textContent = 'failed';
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

/* Clear forgets the thread, so the next turn starts a fresh conversation */
document.getElementById('clear').addEventListener('click', function () {
  conversationId = null;
  thread.innerHTML = '';
  var note = document.createElement('div');
  note.className = 'empty';
  note.id = 'empty';
  note.textContent = 'No turns yet. Pick a host, then ask it anything.';
  thread.appendChild(note);
  statusLine.textContent = '';
  prompt.focus();
});

loadHosts();
prompt.focus();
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
