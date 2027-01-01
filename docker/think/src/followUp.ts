// Answering the question a reply ends on.
//
// A model very often closes with a question it asks the user - "Can you help me with the following
// task?" - and a conversation has nobody to answer it: the CLI prints the reply, the turn is over,
// and the task the model offered to take on never starts. This module lifts that question out of the
// reply, sends the confirmation back as the user's message and appends the answer, so one prompt
// carries through instead of stopping at the question.
//
// It is called from the conversational methods of ThinkingChat only. A batch run walks a prompt file
// and writes what came back, so nothing here is reached from it and its output stays what it was.
//
//   THINK_FOLLOWUP=0        turn the pass off
//   THINK_FOLLOWUP_ROUNDS=1 how many questions of one reply are answered (0 is off as well)

export interface FollowUpOptions {
  /** false turns the pass off; THINK_FOLLOWUP=0 does the same for the whole container */
  enabled: boolean;
  /** how many questions of one reply are answered; 1 answers the last one only */
  rounds: number;
  /** the user's confirmation, built from the question the model asked */
  confirm: (question: string) => string;
  /** called once per round, so a caller can log or stream the exchange */
  onRound?: (round: number, question: string, answer: string) => void;
}

export interface FollowUpResult {
  /** the reply with every follow-up answer appended */
  reply: string;
  /** the questions that were answered, in the order they were asked */
  questions: string[];
}

// A question the model asked as a request - "Can you help me with the following task?" - becomes the
// user's own instruction, "Yes, help me with the following task.", which is the sentence the model
// needs to start on it. A question of another shape is answered as it stands.
const REQUEST = /^(do\s+you\s+want|would\s+you\s+like)\s+me\s+to\s+|^(shall|should)\s+i\s+|^(can|could|would|will)\s+you\s+/i;

function asConfirmation(question: string): string {
  const text = question.trim().replace(/\?+$/, '');
  if (REQUEST.test(text)) {
    const rest = text.replace(REQUEST, '');
    return 'Yes, ' + rest.charAt(0).toLowerCase() + rest.slice(1) + '.';
  }
  return 'Yes, please go ahead. ' + question.trim();
}

export const FOLLOW_UP_DEFAULTS: FollowUpOptions = {
  enabled: (process.env.THINK_FOLLOWUP ?? '1') !== '0',
  rounds: Math.max(0, Number(process.env.THINK_FOLLOWUP_ROUNDS ?? 1) || 0),
  confirm: asConfirmation,
};

// The last sentence of the prose in a reply: the text after the final line break, or after the last
// sentence terminator that is followed by whitespace. Scanning forward keeps it to one pass and
// makes no assumption about how the model formats its answer.
function lastSentence(prose: string): string {
  const text = prose.replace(/\s+$/, '');
  let boundary = 0;
  for (let i = 0; i < text.length; i += 1) {
    const char = text[i];
    if (char === '\n') {
      boundary = i + 1;
    } else if ((char === '.' || char === '!' || char === '?')
      && i + 1 < text.length && /\s/.test(text[i + 1])) {
      boundary = i + 1;
    }
  }
  return text.slice(boundary).trim();
}

/**
 * The question a reply ends on, or null when it ends on a statement.
 *
 * A fenced code block is not the model asking anything, so it is dropped before the last sentence is
 * read; a reply whose last fence is still open ends in code, not prose, and yields nothing. A
 * sentence with no question mark at its end is a statement, however it starts.
 */
export function trailingQuestion(reply: string): string | null {
  const text = String(reply ?? '');
  if (!text.trim()) return null;
  if ((text.match(/```/g) ?? []).length % 2 === 1) return null;
  const prose = text.replace(/```[\s\S]*?```/g, ' ');
  const sentence = lastSentence(prose);
  if (!sentence.endsWith('?')) return null;
  // A bare "?" is noise, and half a page ending in one is not a question to answer here
  if (sentence.length < 8 || sentence.length > 400) return null;
  return sentence;
}

/**
 * Answers the question a reply ends on and appends the answer to it.
 *
 * ask is the one round trip the caller already has - the method that sends a user message and returns
 * the reply. It must be the raw send, not the conversational method this is called from: passing the
 * conversational method back in would send this pass through itself.
 */
export async function answerTrailingQuestions(
  reply: string,
  ask: (message: string) => Promise<string>,
  options: Partial<FollowUpOptions> = {},
): Promise<FollowUpResult> {
  const settings: FollowUpOptions = { ...FOLLOW_UP_DEFAULTS, ...options };
  const questions: string[] = [];
  let current = String(reply ?? '');
  for (let round = 0; round < settings.rounds; round += 1) {
    if (!settings.enabled) break;
    const question = trailingQuestion(current);
    if (!question) break;
    const answer = String((await ask(settings.confirm(question))) ?? '').trim();
    if (!answer) break;
    questions.push(question);
    current = current + '\n\n' + answer;
    settings.onRound?.(round + 1, question, answer);
  }
  return { reply: current, questions };
}
