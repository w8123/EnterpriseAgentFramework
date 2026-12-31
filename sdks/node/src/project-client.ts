import { withoutTrailingSlashes } from './url';

const PROJECT_CODE_RE = /^[a-z0-9][a-z0-9_-]{0,95}$/;

export interface WorkflowClientOptions {
  registryUrl: string;
  projectCode: string;
  appKey: string;
  appSecret: string;
  fetch?: typeof fetch;
}

export function validateProjectOptions(options: WorkflowClientOptions): string {
  const u = new URL(options.registryUrl);
  if (!['http:', 'https:'].includes(u.protocol) || u.username || u.password) {
    throw new Error('registryUrl must be a valid HTTP(S) URL without credentials');
  }
  if (!PROJECT_CODE_RE.test(options.projectCode)) {
    throw new Error('projectCode must be lowercase alphanumeric with _ or -');
  }
  if (!options.appKey || !options.appSecret) {
    throw new Error('appKey and appSecret are required');
  }
  return withoutTrailingSlashes(options.registryUrl);
}

export async function* readEvents<T>(
  body: NonNullable<Response['body']>,
  parseEvent: (name: string, data: string) => T,
): AsyncGenerator<T> {
  const reader = body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let eventName = 'message';
  let dataLines: string[] = [];

  let finished = false;
  try {
    while (!finished) {
      const { value, done } = await reader.read();
      finished = done;
      buffer += done ? decoder.decode() + '\n' : decoder.decode(value, { stream: true });
      // Hold a trailing CR until the next chunk can complete a CRLF pair.
      const lines = buffer.split(/\r\n|\r(?!$)|\n/);
      buffer = lines.pop() ?? '';
      for (const line of lines) {
        if (line === '') {
          if (dataLines.length > 0) {
            yield parseEvent(eventName, dataLines.join('\n'));
            dataLines = [];
          }
          eventName = 'message';
        } else if (line.startsWith(':')) {
          continue;
        } else if (line.startsWith('event:')) {
          eventName = line.slice(6).trim() || 'message';
        } else if (line.startsWith('data:')) {
          const piece = line.slice(5);
          dataLines.push(piece.startsWith(' ') ? piece.slice(1) : piece);
        }
      }
    }
    if (dataLines.length > 0) {
      yield parseEvent(eventName, dataLines.join('\n'));
    }
  } finally {
    if (!finished) await reader.cancel().catch(() => undefined);
    reader.releaseLock();
  }
}
