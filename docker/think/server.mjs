// The thinking CLI behind a small HTTP endpoint, because the API's custom tool registry can only
// make HTTP requests and a shell command is not one. The app container reaches it as
// http://think-http:8091 on the stack network; nginx does not route to it at all.
//
//   GET  /health   the wrapper itself, its limits and what it accepts
//   POST /run      {"command":"--think --prompt \"what is 2 * 3\""} or {"args":["--think","--prompt","..."]}
//
// Three flags are refused: --interactive, --load and --save belong to a person at a terminal, since
// one waits for input and the other two resume and write a conversation in the cluster. --es-url and
// --ollama-url are refused too, so a run stays pinned to the addresses this container was started
// with (OLLAMA_URL and ES_URL) instead of being pointed at another host by the caller. Nothing is
// run through a shell - the arguments are handed to the CLI as
// an array - so a value can never turn into a second command. A run that exits non-zero answers
// ok:false with its exit code and its own output, so a failure is readable rather than silent.
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';

const PORT = Number(process.env.THINK_HTTP_PORT || 8091);
const TIMEOUT_MS = Number(process.env.THINK_TIMEOUT_MS || 900000);
const MAX_OUTPUT = Number(process.env.THINK_MAX_OUTPUT || 20000);
const MAX_ARGS = 40;
const MAX_ARG_CHARS = 4000;
const CWD = process.env.THINK_CWD || '/app';
const BIN = process.env.THINK_BIN || '/usr/local/bin/think';

// Refused on purpose: a session flag needs a person, and the two addresses would take the run off
// this stack.
const REFUSED = ['--interactive', '-l', '--load', '-s', '--save', '--es-url', '-o', '--ollama-url'];

// A command string is split on whitespace, and a quoted group stays one argument, so
// --prompt "what is 2 * 3" arrives as the single value the CLI expects.
function split(command) {
  const out = [];
  let current = null;
  let quote = '';
  for (const char of command) {
    if (quote) {
      if (char === quote) {
        quote = '';
      } else {
        current += char;
      }
    } else if (char === '"' || char === "'") {
      quote = char;
      if (current === null) current = '';
    } else if (/\s/.test(char)) {
      if (current !== null) {
        out.push(current);
        current = null;
      }
    } else {
      current = current === null ? char : current + char;
    }
  }
  if (quote) throw new Error('The command has an unbalanced quote');
  if (current !== null) out.push(current);
  return out;
}

// A run is refused before anything is started: too many arguments, one that is too long, or a flag
// this endpoint does not offer.
function checkArgs(args) {
  if (!Array.isArray(args) || args.length === 0) {
    throw new Error('Pass the CLI arguments: {"args":["--think","--prompt","what is 2 * 3"]} or '
      + '{"command":"--think --prompt \"what is 2 * 3\""}');
  }
  if (args.length > MAX_ARGS) {
    throw new Error('At most ' + MAX_ARGS + ' arguments per run');
  }
  for (const value of args) {
    if (typeof value !== 'string') throw new Error('Every argument has to be a string');
    if (value.length > MAX_ARG_CHARS) {
      throw new Error('An argument is longer than ' + MAX_ARG_CHARS + ' characters');
    }
    const flag = value.split('=')[0];
    if (REFUSED.indexOf(flag) !== -1) {
      throw new Error('The flag ' + flag + ' is not offered here: it needs a person at a terminal, '
        + 'or it would take the run off this stack');
    }
  }
  return args;
}

function stop(child) {
  // The CLI runs through npx, so the whole process group is killed rather than its first process
  try {
    process.kill(-child.pid, 'SIGKILL');
  } catch (error) {
    try {
      child.kill('SIGKILL');
    } catch (ignored) {
      // already gone
    }
  }
}

function run(args) {
  return new Promise((resolve) => {
    const started = Date.now();
    const child = spawn(BIN, args, {
      cwd: CWD,
      env: process.env,
      detached: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    let truncated = false;
    let timedOut = false;
    const collect = (chunk) => {
      if (truncated) return;
      output += chunk.toString();
      if (output.length > MAX_OUTPUT) {
        output = output.slice(0, MAX_OUTPUT);
        truncated = true;
      }
    };
    child.stdout.on('data', collect);
    child.stderr.on('data', collect);
    const timer = setTimeout(() => {
      timedOut = true;
      stop(child);
    }, TIMEOUT_MS);
    child.on('error', (error) => {
      clearTimeout(timer);
      resolve({ ok: false, exitCode: -1, ms: Date.now() - started, args: args, timedOut: false,
        error: 'The CLI could not start: ' + error.message, output: output });
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      if (timedOut) {
        resolve({ ok: false, exitCode: -1, ms: Date.now() - started, args: args, timedOut: true,
          error: 'The run took longer than ' + TIMEOUT_MS + ' ms and was stopped', output: output });
        return;
      }
      resolve({ ok: code === 0, exitCode: code, ms: Date.now() - started, args: args,
        timedOut: false, output: output, truncated: truncated });
    });
  });
}

const server = createServer(async (request, response) => {
  const send = (status, body) => {
    const payload = JSON.stringify(body);
    response.writeHead(status, { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(payload) });
    response.end(payload);
  };

  if (request.method === 'GET' && (request.url === '/health' || request.url === '/')) {
    send(200, {
      ok: true,
      service: 'think-http',
      timeoutMs: TIMEOUT_MS,
      maxOutput: MAX_OUTPUT,
      file: process.env.THINK_FILE || '/app/prompts.json',
      es: process.env.ES_URL || '',
      ollama: process.env.OLLAMA_URL || '',
      refused: REFUSED,
    });
    return;
  }
  if (request.method !== 'POST' || request.url.indexOf('/run') !== 0) {
    send(404, { ok: false, error: 'Use POST /run with {"command":...} or {"args":[...]}' });
    return;
  }

  let raw = '';
  for await (const chunk of request) {
    raw += chunk;
    if (raw.length > 64 * 1024) {
      send(413, { ok: false, error: 'The request body is too large' });
      return;
    }
  }

  let body;
  try {
    body = raw.trim() ? JSON.parse(raw) : {};
  } catch (error) {
    send(400, { ok: false, error: 'The body has to be JSON: {"command":"--think --prompt \"hello\""}' });
    return;
  }

  let args;
  try {
    args = checkArgs(Array.isArray(body.args) ? body.args : split(String(body.command || '')));
  } catch (error) {
    send(400, { ok: false, error: error.message });
    return;
  }

  const result = await run(args);
  send(result.timedOut ? 504 : 200, result);
});

server.listen(PORT, '0.0.0.0', () => {
  console.log('think-http listening on :' + PORT + ' (timeout ' + TIMEOUT_MS + ' ms, output '
    + MAX_OUTPUT + ' chars)');
});
