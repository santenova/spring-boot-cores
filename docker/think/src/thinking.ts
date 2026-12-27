import * as fs from 'node:fs/promises';
import * as path from 'node:path';
import { parseArgs } from 'node:util';

import { Ollama, Message } from 'ollama';
import { Client } from '@elastic/elasticsearch';
import * as readline from 'node:readline/promises';
import { stdin as input, stdout as output, argv } from 'node:process';
import { config, client, createClient, modelRouter , TelemetryEvents, telemetry } from '@santex/ollama-spaceship-sdk';




interface ChatMessage extends Message {
  thinking?: string;
  keywords?: string[];
  keywords_embedding?: number[];
}

interface ChatDocument {
  role: string;
  content: string;
  thinking?: string;
  keywords?: string[];
  keywords_embedding?: number[];
  model: string;
  timestamp: string;
}




interface ChatRunOptions {
  batch?: boolean;
  stream?: boolean;
  think?: boolean;
}



let prompts: string[] = [];

const SESSIONS_INDEX = 'chat_conversations';

interface SavedConversation {
  name: string;
  model: string;
  savedAt: string;
  messageCount: number;
  messages: ChatMessage[];
  
}

function sanitizeSessionName(name: string): string {
  return name.trim().replace(/[^a-zA-Z0-9_-]/g, '_');
}
  
class ThinkingChat {
  private model: string;
  private embedModel: string;
  private indexName: string;
  private persona: string;
  private maxKeywords: number;
  private ollama: Ollama;
  private es: Client;
  private messages: ChatMessage[];

  constructor(
    model = 'qwen3:0.6b',
    embedModel = 'all-minilm:latest',
    ollamaUrl = 'http://127.0.0.1:11434/v1',
    esUrl = 'http://localhost:9200',
    persona = 'You are a helpful assistant that thinks through answers.',
    indexName = 'mywords',
    maxKeywords = 5
  ) {
    this.model = model;
    this.embedModel = embedModel;
    this.indexName = indexName;
    this.maxKeywords = maxKeywords;
    this.ollama = new Ollama({ host: ollamaUrl });
    this.es = new Client({ node: esUrl });
    this.messages = [
      { role: 'system', content: persona },
    ];
  }


  async performVectorSearch(
      queryText: string,
      ollamaUrl: string,
      embedModel: string,
      esUrl: string,
      indexName: string,
      fieldName: string,
   ): Promise<void> {
      // 1. Generate query embedding via Ollama
      const embedRes = await fetch(`${ollamaUrl}/api/embeddings`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          model: embedModel,
          prompt: queryText,
        }),
      });

      if (!embedRes.ok) {
        throw new Error(`Ollama embedding failed: ${embedRes.statusText}`);
      }

      const { embedding } = (await embedRes.json()) as { embedding: number[] };

      // 2. Query Elasticsearch using kNN
      const esClient = new Client({ node: esUrl });

      try {
        // Refresh index so newly indexed documents are immediately searchable
        await esClient.indices.refresh({ index: "_all" });

        const searchResult = await esClient.search({
          index: indexName,
          knn: {
            field: fieldName, // Change this if your mapping uses a different vector field name
            query_vector: embedding,
            k: 5,
            num_candidates: 50,
          },
          _source: {
            excludes: ['embedding'], // Exclude large vector arrays from console output
          },
        });

        console.log(`\nTop Vector Search Results for: "${queryText}"`);
        for (const hit of searchResult.hits.hits) {
          console.log(`Index:: ${hit._index} ,Score: ${hit._score} | ID: ${hit._id}`);
          //console.log(hit._source);
        }

        console.log('---');
      } finally {
        await esClient.close();
      }
    }
  /**
   * Ensures the Elasticsearch index exists with a dense_vector mapping (768 dims for nomic-embed-text).
   */
  async ensureIndex(): Promise<void> {
    const exists = await this.es.indices.exists({ index: this.indexName });
    if (!exists) {
      await this.es.indices.create({
        index: this.indexName,
        mappings: {
          properties: {
            role: { type: 'keyword' },
            content: { type: 'text' },
            thinking: { type: 'text' },
            keywords: { type: 'keyword' },
            keywords_embedding: {
              type: 'dense_vector',
              dims: 768,
              index: true,
              similarity: 'cosine',
            },
            model: { type: 'keyword' },
            timestamp: { type: 'date' },
          },
        },
      });
      console.log(`📦 Created index '${this.indexName}' with dense_vector mapping.`);
    }
 }


  private async extractKeywords(answer: string, thinking?: string, maxKeywords = 8): Promise<string[]> {
    const combinedText = [
      thinking ? `Thinking Process:\n${thinking}` : '',
      `Final Response:\n${answer}`,
    ]
      .filter(Boolean)
      .join('\n\n');

    try {
      const response = await this.ollama.chat({
        model: this.model,
        think: false,
        messages: [
          {
            role: 'system',
            content: `Extract ${maxKeywords} the most relevant, keywords or keyphrases from the text. Return lowercase strings.`,
          },
          {
            role: 'user',
            content: combinedText,
          },
        ],
        format: {
          type: 'object',
          properties: {
            keywords: {
              type: 'array',
              items: { type: 'string' },
            },
          },
          required: ['keywords'],
        },
      });
      const parsed = JSON.parse(response.message.content) as { keywords?: string[] };
      return Array.isArray(parsed.keywords)
        ? [...new Set(parsed.keywords.map((k) => k.trim().toLowerCase()).filter(Boolean))]
        : [];
    } catch (error) {
      console.error('⚠️ Keyword extraction failed:', error);
      return [];
    }
  }


  /**
   * Generates a dense vector embedding for the extracted keywords using nomic-embed-text:latest.
   */
  private async embedKeywords(keywords: string[]): Promise<number[] | undefined> {
    if (keywords.length === 0) return undefined;

    try {
      // nomic-embed-text performs best with a task prefix like 'search_document: '
      const input = `search_document: ${keywords.join(', ')}`;
      const response = await this.ollama.embed({
        model: this.embedModel,
        input,
      });

      return response.embeddings?.[0];
    } catch (error) {
      console.error('⚠️ Keyword embedding failed:', error);
      return undefined;
    }
  }


  public async improveAndExpand(userPrompt: string): Promise<string> {
    try {
      const enhanced = await client.promptRouter.enhance(userPrompt, {
        TaskType: 'chat',
        Speed: 100,
        defaultModel: 'qwen3:0.6b',
        persona: {
          name: 'Marine Biologist',
          description: 'Expert in ocean ecosystems',
          instructions: 'Use scientific terminology',
        },
        temperature: 0.7,
        maxTokens: 4096,
      });

      console.log(`\x1b[34menhanced prompt:\x1b[0m ${enhanced}\n`);
      return enhanced;
    } catch (error) {
      console.error('An error occurred:', error);
      return userPrompt; // Fallback so all code paths return a string
    }
  }

  public async improve(originalMessage: string): Promise<Record<string, unknown>> {

    const  system = `
            You rewrite prompts; you never answer them. Answer with one JSON object and nothing else:
            {"prompt":"the rewritten prompt","improvements":["what you added, one line each"]}
            Keep every fact the original carries, invent no names, numbers or sources, and never add
            an instruction about the subject the prompt is about.`;
            
    const fullPrompt = originalMessage;

    try {
      const response = await this.ollama.chat({
        model: "qwen3:latest",
        think: false,
        messages: [ {
            role: 'system',
            content: system,
          },
          {
            role: 'user',
            content: fullPrompt,
          },
        ],
        options: {
          num_predict: 4096, // Equivalent to max_tokens: 4096
        },
        format: 'json', // Enforces valid JSON output natively in Ollama
      });

      return JSON.parse(response.message.content) as Record<string, unknown>;
    } catch (error) {
      console.error('⚠️ Failed to improve and expand text:', error);
      return {};
    }
  }

  
  async indexAllMessages(): Promise<void> {
    if (this.messages.length === 0) return;

    await this.ensureIndex();

    const operations = this.messages.flatMap((msg) => [
      { index: { _index: this.indexName } },
      {
        role: msg.role,
        content: msg.content,
        ...(msg.thinking ? { thinking: msg.thinking } : {}),
        ...(msg.keywords?.length ? { keywords: msg.keywords } : {}),
        ...(msg.keywords_embedding ? { keywords_embedding: msg.keywords_embedding } : {}),
        model: this.model,
        timestamp: new Date().toISOString(),
      } satisfies ChatDocument,
    ]);

    const bulkResponse = await this.es.bulk({ refresh: true, operations });

    if (bulkResponse.errors) {
      console.error('❌ Bulk indexing encountered errors:', bulkResponse);
    } else {
      console.log(`✅ Indexed ${this.messages.length} messages to Elasticsearch.`);
    }
  }

  // ... existing properties & constructor ...


  async ask(question: string | string[], options: ChatRunOptions = {}): Promise<void> {
    const incoming = Array.isArray(question) ? question : [question];
    const useStream = options.stream ?? true;

    for (const q of incoming) {
      if (q.trim()) {
        this.messages.push({ role: 'user', content: q });
      }
    }

    let isThinking = false;
    let isAnswering = false;
    let thinking = '';
    let answer = '';

    const handleChunk = (chunk): void => {
      const msg = chunk.message as ChatMessage;

      if (msg.thinking) {
        if (!isThinking) {
          process.stdout.write('\x1b[2m🤔 Thinking:\n\n');
          isThinking = true;
        }
        thinking += msg.thinking;
        process.stdout.write(msg.thinking);
      }

      if (msg.content) {
        if (!isAnswering) {
          if (isThinking) process.stdout.write('\x1b[0m\n\n');
          isAnswering = true;
        }
        answer += msg.content;
        process.stdout.write(msg.content);
      }
    };

    if (useStream) {
      const response = await this.ollama.chat({
        model: this.model,
        messages: this.messages,
        stream: true,
        think: options.think,
      });

      for await (const chunk of response) {
        handleChunk(chunk);
      }
    } else {
      const response = await this.ollama.chat({
        model: this.model,
        messages: this.messages,
        stream: false,
        think: options.think,
      });

      handleChunk(response);
    }

    process.stdout.write('\x1b[0m\n');

    if (answer) {
      process.stdout.write('\x1b[2m🏷️  Extracting & embedding keywords...\x1b[0m');
      const keywords = await this.extractKeywords(answer, thinking, this.maxKeywords);
      const keywords_embedding = await this.embedKeywords(keywords);

      process.stdout.write(
        `\r\x1b[36m🏷️  Keywords:\x1b[0m ${keywords.join(', ') || 'none'}` +
          (keywords_embedding ? ` \x1b[2m(vector: ${keywords_embedding.length}d)\x1b[0m\n` : '\n')
      );

      this.messages.push({
        role: 'assistant',
        content: answer,
        ...(thinking ? { thinking } : {}),
        ...(keywords.length > 0 ? { keywords } : {}),
        ...(keywords_embedding ? { keywords_embedding } : {}),
      });
    }
  }

  /**
   * Runs interactive chat, message-by-message prompts (default),
   * or sends all prompts as user messages in one go when `options.batch` is true.
   */
  async chat(prompts?: string[], options: ChatRunOptions = {}): Promise<void> {
    if (prompts) {
      const validPrompts: string[] = [];

      for (const q of prompts) {
        if (['quit', 'exit'].includes(q.trim().toLowerCase())) break;
        if (q.trim()) validPrompts.push(q);
      }

      if (validPrompts.length === 0) return;

      if (options.batch) {
        // Send all prompts as consecutive user messages in one LLM call
        for (const q of validPrompts) {
          console.log(`\x1b[34mQuestion:\x1b[0m ${q}`);
        }
        console.log();
        await this.ask(validPrompts,options);
        console.log();
      } else {
        // Send message-by-message (default)
        for (const q of validPrompts) {
          console.log(`\x1b[34mQuestion:\x1b[0m ${q}\n`);
          await this.ask(q,options);
          console.log();
        }
      }

      if (prompts.some((q) => ['quit', 'exit'].includes(q.trim().toLowerCase()))) {
        console.log('Goodbye! 👋');
      }
      return;
    }

    // Interactive mode only opens readline when no prompts array is provided
    const rl = readline.createInterface({ input, output });
    try {
      while (true) {
        const question = (await rl.question('Question: ')).trim();
        if (['quit', 'exit'].includes(question.toLowerCase())) {
          console.log('Goodbye! 👋');
          break;
        }
        if (question) {
          await this.ask(question);
          console.log();
        }
      }
    } finally {
      rl.close();
    }
  }
  loadMessages(messages: ChatMessage[], replay = true): void {
    this.messages = [...messages];

    if (replay && this.messages.length > 0) {
      console.log(`\x1b[2m--- Restored ${this.messages.length} messages ---\x1b[0m`);
      for (const msg of this.messages) {
        const label = msg.role === 'user' ? '\x1b[34mQuestion:\x1b[0m' : '\x1b[32mAssistant:\x1b[0m';
        const snippet = msg.content.length > 120 ? `${msg.content.slice(0, 117)}...` : msg.content;
        console.log(`${label} ${snippet}`);
      }
      console.log(`\x1b[2m------------------------------------\x1b[0m\n`);
    }
  }

  getMessages(): ChatMessage[] {
    return this.messages;
  }

  async close(): Promise<void> {
    await this.es.close();
  }
}

function normalizeLoadArg(rawArgs: string[]): string[] {
  const normalized: string[] = [];
  for (let i = 0; i < rawArgs.length; i++) {
    const arg = rawArgs[i];
    if (arg === '--load' || arg === '-l') {
      const next = rawArgs[i + 1];
      if (!next || next.startsWith('-')) {
        normalized.push('--load=__MENU__');
        continue;
      }
    }
    normalized.push(arg);
  }
  return normalized;
}
    
async function saveConversationToES(
  es: Client,
  name: string,
  model: string,
  messages: ChatMessage[],
  index = SESSIONS_INDEX
): Promise<string> {
  await ensureSessionsIndex(es, index);
  const safeName = sanitizeSessionName(name) || `session_${Date.now()}`;

  const doc: SavedConversation = {
    name: safeName,
    model,
    savedAt: new Date().toISOString(),
    messageCount: messages.length,
    messages,
  };

  await es.index({
    index,
    id: safeName,
    document: doc,
    refresh: 'wait_for', // Ensures immediate visibility when listing via --load
  });

  return `${index}/${safeName}`;
}

async function listConversationsFromES(
  es: Client,
  index = SESSIONS_INDEX
): Promise<SavedConversation[]> {
  const exists = await es.indices.exists({ index });
  if (!exists) return [];

  const result = await es.search<SavedConversation>({
    index,
    size: 100,
    sort: [{ savedAt: { order: 'desc' } }],
    query: { match_all: {} },
  });

  return result.hits.hits
    .map((hit) => hit._source)
    .filter((src): src is SavedConversation => Boolean(src));
}

async function loadConversationFromES(
  es: Client,
  name: string,
  index = SESSIONS_INDEX
): Promise<SavedConversation | null> {
  const safeName = sanitizeSessionName(name);
  try {
    const result = await es.get<SavedConversation>({
      index,
      id: safeName,
    });
    return result._source ?? null;
  } catch (err: any) {
    if (err?.meta?.statusCode === 404) {
      console.log(`\x1b[31m❌ Conversation "${safeName}" not found in "${index}".\x1b[0m`);
      return null;
    }
    throw err;
  }
}

async function selectConversationMenuES(
  es: Client,
  index = SESSIONS_INDEX
): Promise<SavedConversation | null> {
  const sessions = await listConversationsFromES(es, index);

  if (sessions.length === 0) {
    console.log(`\x1b[33m⚠️  No saved conversations found in "${index}".\x1b[0m\n`);
    return null;
  }

  console.log(`\n\x1b[1m\x1b[36m📂 Available Saved Conversations (${index}):\x1b[0m`);
  sessions.forEach((s, idx) => {
    const date = new Date(s.savedAt).toLocaleString();
    const preview =
      s.messages?.find((m) => m.role === 'user')?.content.slice(0, 50).replace(/\n/g, ' ') ?? '';
    console.log(
      `  \x1b[33m[${idx + 1}]\x1b[0m \x1b[1m${s.name}\x1b[0m ` +
        `\x1b[2m(${s.messageCount ?? s.messages.length} msgs | ${s.model} | ${date})\x1b[0m` +
        (preview ? `\n      "${preview}..."` : '')
    );
  });
  console.log(`  \x1b[33m[0]\x1b[0m Start a new conversation\n`);

  const rl = readline.createInterface({ input, output });
  try {
    const choice = (await rl.question('Select a conversation number: ')).trim();
    const indexNum = Number.parseInt(choice, 10);

    if (Number.isNaN(indexNum) || indexNum <= 0 || indexNum > sessions.length) {
      return null;
    }
    return sessions[indexNum - 1];
  } finally {
    rl.close();
  }
} 

async function ensureSessionsIndex(es: Client, index = SESSIONS_INDEX): Promise<void> {
  const exists = await es.indices.exists({ index });
  if (!exists) {
    await es.indices.create({
      index,
      mappings: {
        properties: {
          name: { type: 'keyword' },
          model: { type: 'keyword' },
          savedAt: { type: 'date' },
          messageCount: { type: 'integer' },
          messages: { type: 'object', enabled: false }, // Stores full message/embedding payload without mapping explosion
        },
      },
    });
  }
}

/**
 * Loads prompt sequences (`string[][]`) from:
 * - `.json`  -> expects `string[][]` (multiple conversations) or `string[]` (single conversation)
 * - `.jsonl` -> each line is a JSON array `["step 1", "step 2"]` or JSON string `"single prompt"`
 * - `.txt` / `.md` -> blank lines separate conversations; each non-empty line is a turn
 */
async function loadPromptsFromFile(filePath: string): Promise<string[][]> {
  const resolved = path.resolve(process.cwd(), filePath);
  const raw = await fs.readFile(resolved, 'utf-8');
  const ext = path.extname(resolved).toLowerCase();

  // 1. Standard JSON file
  if (ext === '.json') {
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      throw new Error(`Expected a JSON array in ${filePath}`);
    }
    // Single conversation array: ["msg 1", "msg 2"] -> [["msg 1", "msg 2", "quit"]]
    if (parsed.every((item) => typeof item === 'string')) {
      return [[...parsed, 'quit']];
    }
    // Multiple conversation sequences: [["msg 1"], ["msg 2"]]
    if (parsed.every((item) => Array.isArray(item))) {
      return parsed.map((seq: string[]) =>
        seq[seq.length - 1]?.toLowerCase() === 'quit' ? seq : [...seq, 'quit']
      );
    }
    throw new Error(`Unsupported JSON structure in ${filePath}`);
  }

  // 2. JSON Lines (.jsonl)
  if (ext === '.jsonl') {
    return raw
      .split(/\r?\n/)
      .map((line) => line.trim())
      .filter(Boolean)
      .map((line) => {
        const parsed = JSON.parse(line);
        const seq = Array.isArray(parsed) ? parsed.map(String) : [String(parsed)];
        return seq[seq.length - 1]?.toLowerCase() === 'quit' ? seq : [...seq, 'quit'];
      });
  }

  // 3. Plain text / Markdown (blocks separated by blank lines = separate conversations)
  return raw
    .split(/\r?\n\s*\r?\n/)
    .map((block) =>
      block
        .split(/\r?\n/)
        .map((line) => line.trim())
        .filter((line) => line && !line.startsWith('#')) // Ignore empty lines & # comments
    )
    .filter((seq) => seq.length > 0)
    .map((seq) => (seq[seq.length - 1]?.toLowerCase() === 'quit' ? seq : [...seq, 'quit']));
}


async function addToPrompts(message: string) {
  
  prompts.push(message); // Fast, direct mutation
}

function printHelp(): void {
  const scriptName = path.basename(argv[1] || 'index.ts');
  const cmd = `\x1b[32mnpx tsx ${scriptName}\x1b[0m`; // Bright green command prefix
  const cmt = (text: string) => `\x1b[2m${text}\x1b[0m`; // Dimmed comments

  console.log(`
\x1b[1m\x1b[36mThinkingChat CLI — Ollama Streaming/Batch + Elasticsearch Keyword & Session Store\x1b[0m

\x1b[1mUSAGE:\x1b[0m
  ${cmd} [options]

\x1b[1mMODEL & ENDPOINT OPTIONS:\x1b[0m
  -m, --model <name>          Ollama chat model (default: "qwen3:latest")
  -e, --embed-model <name>    Ollama embedding model (default: "nomic-embed-text:latest")
  -o, --ollama-url <url>      Ollama server base URL (default: "http://127.0.0.1:11434")
      --es-url <url>          Elasticsearch base URL (default: "http://localhost:9200")
  -a, --persona <text>        System persona prompt (default: "You are a helpful assistant that thinks through answers.")

\x1b[1mEXECUTION & OUTPUT OPTIONS:\x1b[0m
  -p, --prompt <text>         Run a single prompt (default: "quit")
  -F, --file <path>           Load prompt sequences from a .json, .jsonl, .txt, or .md file
      --interactive           Start an interactive terminal chat session (default: false)
  -b, --batch                 Send all messages in a sequence in one go (default: true)
      --no-batch              Send prompts message-by-message sequentially
      --stream                Stream tokens live as they are generated (default: false)
      --no-stream             Wait for the complete response before printing
      --think                 Enable model reasoning/thinking output (default: false)
      --no-think              Disable model reasoning/thinking output

\x1b[1mELASTICSEARCH & PERSISTENCE OPTIONS:\x1b[0m
  -i, --index <name>          Elasticsearch index for message & keyword vectors (default: "mywords")
      --session-index <name>  Elasticsearch index for saved conversations (default: "chat_conversations")
  -f, --field-name <name>     Vector embedding field name (default: "keywords_embedding")
  -k, --max-keywords <num>    Max keywords extracted per reply (default: "25")
  -s, --save <name>           Save conversation to Elasticsearch under <name>
  -l, --load [name]           Load a saved conversation from Elasticsearch (omit <name> for selection menu)
  -h, --help                  Show this help message and exit

\x1b[1mCOMMAND EXAMPLES:\x1b[0m

  \x1b[33m1. Basic & Single-Prompt Runs\x1b[0m
     ${cmt('# Run a single prompt (non-streaming by default)')}
     ${cmd} -p "Explain quantum entanglement in 5 bullet points"  
     ${cmt("# Stream tokens live and show the model's thinking process")}
     ${cmd} -p "Solve: if 3x + 7 = 22, what is x?" --stream --think
     ${cmt('# Set a custom system persona')}
     ${cmd} -a "You are a senior Rust systems architect." -p "Explain Pin and Unpin"

  \x1b[33m2. Switching Models & Endpoints\x1b[0m
     ${cmt('# Use DeepSeek-R1 with thinking enabled and mxbai-embed-large for embeddings')}
     ${cmd} -m deepseek-r1:8b -e mxbai-embed-large --think --stream -p "Design a Raft consensus node"
     ${cmt('# Use a lightweight model with a smaller keyword budget')}
     ${cmd} -m phi4-mini -e all-minilm -i quick_test -k 5 -p "List 3 sorting algorithms"
     ${cmt('# Connect to remote Ollama and Elasticsearch instances')}
     ${cmd} -o http://192.168.1.50:11434 --es-url http://192.168.1.60:9200 -p "Hello"

  \x1b[33m3. Custom Elasticsearch Indexing\x1b[0m
     ${cmt('# Store embedded messages in a custom index and vector field')}
     ${cmd} -i research_notes -f topic_vector -k 30 -F ./research_prompts.json
     ${cmt('# Benchmark Qwen3 on a dedicated index with high keyword density')}
     ${cmd} -m qwen3:14b -i qwen3_benchmarks -k 50 -F ./benchmarks.json

  \x1b[33m4. Interactive Mode, Save & Load Conversations (Elasticsearch)\x1b[0m
     ${cmt('# Start an interactive streamed chat and save it to Elasticsearch as "sherlock_case"')}
     ${cmd} --interactive --stream --save sherlock_case
     ${cmt('# Open the interactive menu of saved conversations in Elasticsearch and continue chatting')}
     ${cmd} --load --interactive
     ${cmt('# Load a specific conversation by name and auto-save updates back to it')}
     ${cmd} --load sherlock_case --stream
     ${cmt('# Load a saved conversation and save the extended session under a new name')}
     ${cmd} -l sherlock_case -s sherlock_case_v2
     ${cmt('# Store saved conversations in a custom Elasticsearch session index')}
     ${cmd} --session-index team_sessions --load

  \x1b[33m5. Running Prompt Sequences from Files\x1b[0m
     ${cmt('# Run all sequences from a JSON or TXT file in batch mode and save to Elasticsearch')}
     ${cmd} --file ./prompts.json --save file_run
     ${cmt('# Run a plain-text prompt file turn-by-turn (--no-batch) with live streaming')}
     ${cmd} -F ./prompts.txt --no-batch --strea
     ${cmt('# Load an existing session from Elasticsearch, append prompts from a file, then continue interactively')}
     ${cmd} --load sherlock_case --file ./extra_chapters.txt --stream
`);
}



async function run(): Promise<void> {
  const defaultPrompts: string[][] = [
  ];

  const { values } = parseArgs({
    args: normalizeLoadArg(argv.slice(2)),
    allowNegative: true,
    options: {
      model: { type: 'string', short: 'm', default: 'qwen3:latest' },
      'embed-model': { type: 'string', short: 'e', default: 'nomic-embed-text:latest' },
      'ollama-url': { type: 'string', short: 'o', default: 'http://127.0.0.1:11434' },
      'es-url': { type: 'string', default: 'http://localhost:9200' },
      prompt: { type: 'string', short: 'p', default: 'quit' },
      file: { type: 'string', short: 'F' },
      persona: { type: 'string', short: 'a', default: 'You are a helpful assistant that thinks through answers.' },
      index: { type: 'string', short: 'i', default: 'mywords' },
      'session-index': { type: 'string', default: 'chat_conversations' },
      'max-keywords': { type: 'string', short: 'k', default: '25' },
      'field-name': { type: 'string', short: 'f', default: 'keywords_embedding' },
      batch: { type: 'boolean', short: 'b', default: true },
      save: { type: 'string', short: 's' },
      load: { type: 'string', short: 'l' },
      interactive: { type: 'boolean', default: false },
      help: { type: 'boolean', short: 'h', default: false },
      stream: { type: 'boolean', default: false },
      think: { type: 'boolean', default: false },
    },
  }); 

  if (values.help) {
    printHelp();
    return;
  }

  // Decide prompt source: --file > --prompt > built-in defaults
  let prompts: string[][] = [];
  if (values.file) {
    prompts = await loadPromptsFromFile(values.file);
    console.log(`\x1b[36m📄 Loaded ${prompts.length} prompt sequence(s) from ${values.file}\x1b[0m`);
  } else if (values.prompt && values.prompt.toLowerCase() !== 'quit') {
    prompts = [[values.prompt, 'quit']];
  } else {
    prompts = defaultPrompts;
  }

  const maxKeywords = Number.parseInt(values['max-keywords'], 10) || 5;
  const esClient = new Client({ node: values['es-url'] });

  try {
    // 1. Load conversation from Elasticsearch if --load / -l was passed
    let loadedSession: SavedConversation | null = null;
    if (values.load) {
      loadedSession =
        values.load === '__MENU__'
          ? await selectConversationMenuES(esClient, values['session-index'])
          : await loadConversationFromES(esClient, values.load, values['session-index']);
    }

    // 2. Interactive / Resumed Session Mode
    if (loadedSession || values.interactive) {
      const chat = new ThinkingChat(
        loadedSession?.model ?? values.model,
        values['embed-model'],
        values['ollama-url'],
        values['es-url'],
        values.persona,
        values.index,
        maxKeywords
      );

      try {
        if (loadedSession) {
          chat.loadMessages(loadedSession.messages);
        }

        // If --file was also supplied alongside --load, feed file prompts into the resumed session first
        if (values.file && prompts.length > 0) {
          for (const seq of prompts) {
            await chat.chat(seq, { batch: values.batch,  think:values.think, stream:values.stream });
          }
        }


        await chat.chat ();
        await chat.indexAllMessages();

        const saveName = values.save ?? loadedSession?.name;
        if (saveName) {
          const docRef = await saveConversationToES(
            esClient,
            saveName,
            loadedSession?.model ?? values.model,
            chat.getMessages(),
            values['session-index']
          );
          console.log(`\x1b[32m💾 Saved conversation to Elasticsearch:\x1b[0m ${docRef}`);
        }
      } finally {
        await chat.close();
      }
      return;
    }

    // 3. Batch / Predefined Prompts Mode
    for (let i = 0; i < prompts.length; i++) {
      const questionSequence = prompts[i];
      const chat = new ThinkingChat(
        values.model,
        values['embed-model'],
        values['ollama-url'],
        values['es-url'],
        values.persona,
        values.index,
        maxKeywords
      );

      try {
        await chat.chat(questionSequence, { batch: values.batch,  think:values.think, stream:values.stream });
        await chat.indexAllMessages();

        if (values.save) {
          const seqName = prompts.length > 1 ? `${values.save}_${i + 1}` : values.save;
          const docRef = await saveConversationToES(
            esClient,
            seqName,
            values.model,
            chat.getMessages(),
            values['session-index']
          );
          console.log(`\x1b[32m💾 Saved conversation to Elasticsearch:\x1b[0m ${docRef}`);
        }
      } finally {
        await chat.close();
      }
    }
  } finally {
    await esClient.close();
  }
}



run().catch(console.error);

  
