import { withoutTrailingSlashes } from './url';
import { createHash, randomUUID } from 'node:crypto';
import Ajv from 'ajv';
import addFormats from 'ajv-formats';
import { ReachAgent, ReachAgentDefinition } from './agent';
import { bodySignature } from './protocol';
import {
  ReachGraph,
  ReachWorkflowClient,
  SignalOptions,
  WorkflowClientOptions,
  WorkflowExecutionResult,
  WorkflowRunOptions,
  WorkflowStreamEvent,
} from './workflow';

const PROJECT_CODE_RE = /^[a-z0-9][a-z0-9_-]{0,95}$/;
const ALIAS_RE = /^[a-z][a-z0-9_-]{0,63}$/;
const STORE_SEGMENT_RE = /^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$/;
const STORE_KEY_RE = /^[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}$/;

function normalizeStoreNamespace(namespace: string[] | string | undefined, allowEmpty = false): string[] {
  if (namespace === undefined || namespace === null) {
    if (allowEmpty) return [];
    throw new Error('Store namespace is required');
  }
  const rawParts =
    typeof namespace === 'string'
      ? namespace
          .trim()
          .split('/')
          .filter((p) => p.length > 0)
      : Array.isArray(namespace)
        ? [...namespace]
        : (() => {
            throw new Error('Store namespace must be string[] or "/" path');
          })();
  if (rawParts.length === 0) {
    if (allowEmpty) return [];
    throw new Error('Store namespace must not be empty');
  }
  if (rawParts.length > 6) {
    throw new Error('Store namespace depth cannot exceed 6');
  }
  return rawParts.map((part) => {
    const seg = String(part).trim();
    if (!STORE_SEGMENT_RE.test(seg) || seg.includes('..')) {
      throw new Error(`Invalid store namespace segment: ${String(part)}`);
    }
    return seg;
  });
}

function requireStoreKey(key: string): string {
  if (typeof key !== 'string' || !STORE_KEY_RE.test(key.trim())) {
    throw new Error(`Invalid store key: ${String(key)}`);
  }
  return key.trim();
}

const ajv = new Ajv({ allErrors: true, strict: false });
addFormats(ajv);

function requireAlias(alias: string): string {
  if (typeof alias !== 'string' || !ALIAS_RE.test(alias.trim())) {
    throw new Error(`Invalid ReachAI resource alias: ${String(alias)}`);
  }
  return alias.trim();
}

export interface ToolCall {
  id?: string;
  type?: string;
  name: string;
  arguments: string;
}

export function parseToolCallArguments<T = Record<string, unknown>>(call: ToolCall): T {
  const parsed = JSON.parse(call.arguments || '{}');
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error('ToolCall arguments must be a JSON object');
  }
  return parsed as T;
}

export interface ToolDefinition {
  name: string;
  description?: string;
  parameters?: Record<string, unknown>;
}

export interface ChatMessage {
  role: 'system' | 'user' | 'assistant' | 'tool';
  content?: string;
  reasoningContent?: string;
  toolCalls?: ToolCall[];
  toolCallId?: string;
  name?: string;
  imageUrls?: string[];
}

export const ChatMessages = {
  system(content: string): ChatMessage {
    return { role: 'system', content };
  },
  user(content: string, imageUrls?: string[]): ChatMessage {
    return imageUrls?.length ? { role: 'user', content, imageUrls: [...imageUrls] } : { role: 'user', content };
  },
  userWithImages(content: string, imageUrls: string[]): ChatMessage {
    return { role: 'user', content, imageUrls: [...imageUrls] };
  },
  assistant(content = '', toolCalls?: ToolCall[], reasoningContent?: string): ChatMessage {
    return {
      role: 'assistant',
      content,
      ...(toolCalls?.length ? { toolCalls: [...toolCalls] } : {}),
      ...(reasoningContent !== undefined ? { reasoningContent } : {}),
    };
  },
  toolResult(toolCallId: string, name: string | undefined, content: string | Record<string, unknown>): ChatMessage {
    return {
      role: 'tool',
      toolCallId,
      ...(name ? { name } : {}),
      content: typeof content === 'string' ? content : JSON.stringify(content),
    };
  },
};

export interface TokenUsage {
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
  reasoningTokens?: number;
}

export interface ChatOptions {
  temperature?: number;
  topP?: number;
  maxTokens?: number;
  seed?: number;
  stop?: string[];
  tools?: ToolDefinition[];
  toolChoice?: unknown;
  responseFormat?: string;
  jsonSchema?: Record<string, unknown>;
  strictJsonSchema?: boolean;
  schemaRepairRetries?: number;
  fallbackAliases?: string[];
}

export interface ChatCompletion {
  content: string;
  structuredOutput?: unknown;
  reasoningContent?: string;
  finishReason?: string;
  model?: string;
  provider?: string;
  usage?: TokenUsage;
  toolCalls: ToolCall[];
  schemaRepairAttempts: number;
}

export interface ChatStreamEvent {
  type: 'content.delta' | 'reasoning.delta' | 'tool_call.delta' | 'usage' | 'completed' | 'error' | string;
  text?: string;
  toolCall?: {
    index?: number;
    id?: string;
    type?: string;
    name?: string;
    arguments?: string;
  };
  usage?: TokenUsage;
  finishReason?: string;
  errorCode?: string;
  errorMessage?: string;
  raw: Record<string, unknown>;
}

export interface EmbeddingResult {
  model?: string;
  provider?: string;
  dimension: number;
  embeddings: number[][];
}

export interface RerankItem {
  index: number;
  score: number;
  document?: string;
}

export interface KnowledgeEvidence {
  chunkId?: string;
  fileId?: string;
  title?: string;
  score?: number;
  content?: string;
  sectionPath?: string;
  parentContext?: string;
}

export interface KnowledgeSearchOptions {
  queries?: string[];
  contextWindowChunks?: number;
}

export interface StorePutOptions {
  indexText?: string;
  embeddingAlias?: string;
  ttlSeconds?: number;
}

export interface StoreSearchOptions {
  namespacePrefix?: string[] | string;
  query?: string;
  filter?: Record<string, unknown>;
  embeddingAlias?: string;
  limit?: number;
}

export interface StoreItem {
  projectCode: string;
  namespace: string[];
  namespacePath: string;
  key: string;
  value: Record<string, unknown>;
  contentDigest?: string;
  embeddingModel?: string;
  expiresAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface StoreSearchHit {
  namespace: string[];
  namespacePath: string;
  key: string;
  value: Record<string, unknown>;
  score: number;
  matchType?: string;
  contentDigest?: string;
  expiresAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface StoreNamespaceSummary {
  namespace: string[];
  namespacePath: string;
  itemCount: number;
  latestUpdatedAt?: string;
}

export interface PromptMessageItem {
  role: string;
  content?: string;
}

export interface PromptTemplateView {
  id?: string;
  projectCode?: string;
  promptKey: string;
  name?: string;
  description?: string;
  version?: number;
  versionNo?: number;
  resolvedLabel?: string;
  label?: string;
  labels?: Record<string, number>;
  modelAlias?: string;
  modelOptions?: Record<string, unknown>;
  systemTemplate?: string;
  systemPrompt?: string;
  userTemplate?: string;
  userPrompt?: string;
  messagesTemplate?: PromptMessageItem[];
  variablesSchema?: Record<string, unknown>;
  outputSchema?: Record<string, unknown>;
  commitMessage?: string;
  contentDigest?: string;
  digest?: string;
  createdBy?: string;
  createdAt?: string;
}

export interface RenderedPrompt {
  projectCode?: string;
  promptKey: string;
  version?: number;
  versionNo?: number;
  resolvedLabel?: string;
  label?: string;
  modelAlias?: string;
  modelOptions?: Record<string, unknown>;
  systemPrompt?: string;
  userPrompt?: string;
  messages?: PromptMessageItem[];
  resolvedVariables?: Record<string, unknown>;
  outputSchema?: Record<string, unknown>;
  contentDigest?: string;
  digest?: string;
  toChatMessages(): ChatMessage[];
}

export function promptToChatMessages(
  rendered: Pick<RenderedPrompt, 'messages' | 'systemPrompt' | 'userPrompt'>,
): ChatMessage[] {
  if (Array.isArray(rendered.messages) && rendered.messages.length > 0) {
    const multi: ChatMessage[] = [];
    for (const item of rendered.messages) {
      const role = typeof item?.role === 'string' ? item.role.trim() : '';
      if (role) {
        multi.push({
          role: role as ChatMessage['role'],
          content: item.content === undefined || item.content === null ? '' : String(item.content),
        });
      }
    }
    if (multi.length > 0) {
      return multi;
    }
  }
  const msgs: ChatMessage[] = [];
  if (rendered.systemPrompt && rendered.systemPrompt.trim()) {
    msgs.push(ChatMessages.system(rendered.systemPrompt));
  }
  if (rendered.userPrompt && rendered.userPrompt.trim()) {
    msgs.push(ChatMessages.user(rendered.userPrompt));
  }
  return msgs;
}

export type ReachClientOptions = WorkflowClientOptions;

function serializeWireMessage(msg: ChatMessage): Record<string, unknown> {
  const out: Record<string, unknown> = { role: msg.role };
  if (msg.content !== undefined) out.content = msg.content;
  if (msg.reasoningContent !== undefined) out.reasoningContent = msg.reasoningContent;
  if (msg.toolCalls?.length) {
    out.toolCalls = msg.toolCalls.map((tc) => ({
      ...(tc.id ? { id: tc.id } : {}),
      type: tc.type || 'function',
      function: { name: tc.name, arguments: tc.arguments || '{}' },
    }));
  }
  if (msg.toolCallId !== undefined) out.toolCallId = msg.toolCallId;
  if (msg.name !== undefined) out.name = msg.name;
  if (msg.imageUrls?.length) out.imageUrls = [...msg.imageUrls];
  return out;
}

function serializeOpenAiTool(tool: ToolDefinition): Record<string, unknown> {
  if (!tool.name || !tool.name.trim()) throw new Error('ToolDefinition name is required');
  return {
    type: 'function',
    function: {
      name: tool.name.trim(),
      ...(tool.description ? { description: tool.description } : {}),
      parameters: tool.parameters ? { ...tool.parameters } : { type: 'object', properties: {} },
    },
  };
}

export class ReachAiResources {
  readonly registryUrl: string;
  readonly projectCode: string;
  private readonly appKey: string;
  private readonly appSecret: string;
  private readonly fetcher: typeof fetch;

  constructor(options: ReachClientOptions) {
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
    this.registryUrl = withoutTrailingSlashes(options.registryUrl);
    this.projectCode = options.projectCode;
    this.appKey = options.appKey;
    this.appSecret = options.appSecret;
    this.fetcher = options.fetch || fetch;
  }

  private resourcePath(operation: string): string {
    return `/api/project-resources/${encodeURIComponent(this.projectCode)}/${operation}`;
  }

  /** @internal */
  signHeaders(method: string, path: string, body: Buffer): Record<string, string> {
    const timestamp = String(Date.now());
    const nonce = randomUUID();
    const digest = createHash('sha256').update(body).digest('hex');
    const sig = bodySignature(method, path, this.projectCode, this.appKey, timestamp, nonce, body, this.appSecret);
    return {
      'Content-Type': 'application/json',
      'X-ReachAI-App-Key': this.appKey,
      'X-ReachAI-Timestamp': timestamp,
      'X-ReachAI-Nonce': nonce,
      'X-ReachAI-Body-SHA256': digest,
      'X-ReachAI-Signature': sig,
    };
  }

  private async invoke<T>(operation: string, payload: Record<string, unknown>): Promise<T> {
    const path = this.resourcePath(operation);
    const raw = Buffer.from(JSON.stringify(payload), 'utf8');
    const headers = this.signHeaders('POST', path, raw);
    const response = await this.fetcher(this.registryUrl + path, {
      method: 'POST',
      headers,
      body: raw,
      redirect: 'error',
    });
    if (!response.ok) {
      throw new Error(`ReachAI resource request returned HTTP ${response.status}`);
    }
    const envelope = (await response.json()) as { code?: number; message?: string; data?: T };
    if (!envelope || envelope.code !== 200 || envelope.data === undefined || envelope.data === null) {
      throw new Error(`ReachAI resource request failed: ${envelope?.message || 'empty data'}`);
    }
    return envelope.data;
  }

  listAvailableModels(alias?: string) {
    return this.invoke<Array<{ alias: string; modelType: string; capabilities: string[] }>>('model/capabilities', alias ? {alias: requireAlias(alias)} : {});
  }

  async uploadModelFile(alias: string, bytes: Uint8Array, mimeType: string) {
    const result = await this.invoke<{fileRef: string}>('model/files', {alias: requireAlias(alias), mimeType, data: Buffer.from(bytes).toString('base64')});
    return result.fileRef;
  }

  media(alias: string, operation: 'ASR'|'TTS'|'OCR', options: Record<string, unknown>) {
    return this.invoke<{ text?: string; data?: string; mimeType?: string; blocks?: unknown[]; segments?: unknown[] }>('model/media', {...options, alias: requireAlias(alias), operation});
  }

  ocr(alias: string, fileRef: string) { return this.media(alias, 'OCR', {fileRef}); }
  transcribe(alias: string, fileRef: string) { return this.media(alias, 'ASR', {fileRef}); }
  async synthesizeSpeech(alias: string, text: string, voice?: string) {
    const result = await this.media(alias, 'TTS', {text, voice});
    if (!result.data) throw new Error('Missing speech data');
    return Buffer.from(result.data, 'base64');
  }

  async generate(modelAlias: string, prompt: string): Promise<string> {
    const data = await this.invoke<unknown>('model/generate', {
      alias: requireAlias(modelAlias),
      prompt,
      format: 'text',
    });
    if (typeof data !== 'string') throw new Error('Expected text response from model/generate');
    return data;
  }

  async generateJson<T = Record<string, unknown>>(modelAlias: string, prompt: string): Promise<T> {
    const data = await this.invoke<unknown>('model/generate', {
      alias: requireAlias(modelAlias),
      prompt,
      format: 'json',
    });
    if (!data || typeof data !== 'object' || Array.isArray(data)) {
      throw new Error('Expected JSON object response from model/generate');
    }
    return data as T;
  }

  private buildChatPayload(modelAlias: string, messages: ChatMessage[], options?: ChatOptions): Record<string, unknown> {
    if (!Array.isArray(messages) || messages.length === 0) {
      throw new Error('messages must not be empty');
    }
    const body: Record<string, unknown> = {
      alias: requireAlias(modelAlias),
      messages: messages.map(serializeWireMessage),
    };
    if (!options) return body;
    if (options.temperature !== undefined) body.temperature = options.temperature;
    if (options.topP !== undefined) body.topP = options.topP;
    if (options.maxTokens !== undefined) body.maxTokens = options.maxTokens;
    if (options.seed !== undefined) body.seed = options.seed;
    if (options.stop?.length) body.stop = [...options.stop];
    if (options.tools?.length) body.tools = options.tools.map(serializeOpenAiTool);
    if (options.toolChoice !== undefined) body.toolChoice = options.toolChoice;
    if (options.responseFormat) body.responseFormat = options.responseFormat;
    if (options.jsonSchema) {
      body.jsonSchema = { ...options.jsonSchema };
      if (!body.responseFormat) body.responseFormat = 'json_schema';
    }
    if (options.strictJsonSchema !== undefined) body.strictJsonSchema = options.strictJsonSchema;
    if (options.schemaRepairRetries !== undefined) body.schemaRepairRetries = options.schemaRepairRetries;
    if (options.fallbackAliases?.length) {
      body.fallbackAliases = options.fallbackAliases.filter(Boolean).map(requireAlias);
    }
    return body;
  }

  async chat(modelAlias: string, messages: ChatMessage[], options?: ChatOptions): Promise<ChatCompletion> {
    const raw = await this.invoke<Record<string, unknown>>(
      'model/chat',
      this.buildChatPayload(modelAlias, messages, options),
    );
    const rawCalls = Array.isArray(raw.toolCalls) ? raw.toolCalls : [];
    const toolCalls: ToolCall[] = rawCalls
      .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object'))
      .map((item) => {
        const fn = (item.function as Record<string, unknown>) || {};
        return {
          id: typeof item.id === 'string' ? item.id : undefined,
          type: typeof item.type === 'string' ? item.type : 'function',
          name: String(fn.name ?? item.name ?? ''),
          arguments: String(fn.arguments ?? item.arguments ?? '{}'),
        };
      });
    const rawUsage = raw.usage as Record<string, unknown> | undefined;
    const usage: TokenUsage | undefined =
      rawUsage && typeof rawUsage === 'object'
        ? {
            promptTokens: Number(rawUsage.promptTokens ?? 0),
            completionTokens: Number(rawUsage.completionTokens ?? 0),
            totalTokens: Number(rawUsage.totalTokens ?? 0),
            ...(rawUsage.reasoningTokens !== undefined && rawUsage.reasoningTokens !== null
              ? { reasoningTokens: Number(rawUsage.reasoningTokens) }
              : {}),
          }
        : undefined;
    return {
      content: typeof raw.content === 'string' ? raw.content : '',
      structuredOutput: raw.structuredOutput,
      reasoningContent: typeof raw.reasoningContent === 'string' ? raw.reasoningContent : undefined,
      finishReason: typeof raw.finishReason === 'string' ? raw.finishReason : undefined,
      model: typeof raw.model === 'string' ? raw.model : undefined,
      provider: typeof raw.provider === 'string' ? raw.provider : undefined,
      usage,
      toolCalls,
      schemaRepairAttempts: Number(raw.schemaRepairAttempts ?? 0),
    };
  }

  async chatStructured<T = Record<string, unknown>>(
    modelAlias: string,
    messages: ChatMessage[],
    jsonSchema: Record<string, unknown>,
    options?: ChatOptions,
  ): Promise<T> {
    const effective: ChatOptions = {
      ...options,
      responseFormat: 'json_schema',
      jsonSchema,
      strictJsonSchema: options?.strictJsonSchema ?? true,
      schemaRepairRetries: options?.schemaRepairRetries ?? 1,
    };
    const completion = await this.chat(modelAlias, messages, effective);
    const candidate =
      completion.structuredOutput !== undefined && completion.structuredOutput !== null
        ? completion.structuredOutput
        : JSON.parse(completion.content);
    const validate = ajv.compile(jsonSchema);
    if (!validate(candidate)) {
      const details = (validate.errors || []).map((e) => `${e.instancePath || '/'} ${e.message}`).join('; ');
      throw new Error(`Structured chat output failed JSON Schema validation: ${details}`);
    }
    return candidate as T;
  }

  async *streamChat(
    modelAlias: string,
    messages: ChatMessage[],
    options?: ChatOptions,
  ): AsyncGenerator<ChatStreamEvent> {
    const path = this.resourcePath('model/chat/stream');
    const raw = Buffer.from(JSON.stringify(this.buildChatPayload(modelAlias, messages, options)), 'utf8');
    const headers = { ...this.signHeaders('POST', path, raw), Accept: 'text/event-stream' };
    const response = await this.fetcher(this.registryUrl + path, {
      method: 'POST',
      headers,
      body: raw,
      redirect: 'error',
    });
    if (!response.ok || !response.body) {
      throw new Error(`ReachAI chat stream returned HTTP ${response.status}`);
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder('utf-8');
    let buffer = '';
    let eventName = 'message';
    let dataLines: string[] = [];

    const parseChatEvent = (name: string, joined: string): ChatStreamEvent => {
      const parsed = joined.trim() ? (JSON.parse(joined) as Record<string, unknown>) : {};
      const type = typeof parsed.type === 'string' ? parsed.type : name;
      const rawUsage = parsed.usage as Record<string, unknown> | undefined;
      const usage: TokenUsage | undefined =
        type === 'usage' && rawUsage && typeof rawUsage === 'object'
          ? {
              promptTokens: Number(rawUsage.promptTokens ?? 0),
              completionTokens: Number(rawUsage.completionTokens ?? 0),
              totalTokens: Number(rawUsage.totalTokens ?? 0),
              ...(rawUsage.reasoningTokens !== undefined && rawUsage.reasoningTokens !== null
                ? { reasoningTokens: Number(rawUsage.reasoningTokens) }
                : {}),
            }
          : undefined;
      return {
        type,
        text:
          (type === 'content.delta' || type === 'reasoning.delta') && typeof parsed.text === 'string'
            ? parsed.text
            : undefined,
        toolCall:
          type === 'tool_call.delta' && parsed.toolCall && typeof parsed.toolCall === 'object'
            ? (parsed.toolCall as ChatStreamEvent['toolCall'])
            : undefined,
        usage,
        finishReason: type === 'completed' && typeof parsed.finishReason === 'string' ? parsed.finishReason : undefined,
        errorCode: type === 'error' && typeof parsed.code === 'string' ? parsed.code : undefined,
        errorMessage: type === 'error' && typeof parsed.message === 'string' ? parsed.message : undefined,
        raw: parsed,
      };
    };

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const lines = buffer.split(/\r?\n/);
      buffer = lines.pop() ?? '';
      for (const line of lines) {
        if (line === '') {
          if (dataLines.length > 0) {
            yield parseChatEvent(eventName, dataLines.join('\n'));
            dataLines = [];
          }
          eventName = 'message';
        } else if (line.startsWith(':')) {
          continue;
        } else if (line.startsWith('event:')) {
          eventName = line.slice(6).trim();
        } else if (line.startsWith('data:')) {
          const piece = line.slice(5);
          dataLines.push(piece.startsWith(' ') ? piece.slice(1) : piece);
        }
      }
    }
    if (buffer.startsWith('data:')) {
      const piece = buffer.slice(5);
      dataLines.push(piece.startsWith(' ') ? piece.slice(1) : piece);
    }
    if (dataLines.length > 0) {
      yield parseChatEvent(eventName, dataLines.join('\n'));
    }
  }

  async embed(modelAlias: string, texts: string[], fallbackAliases?: string[]): Promise<EmbeddingResult> {
    if (!Array.isArray(texts) || texts.length === 0) throw new Error('texts must not be empty');
    const payload: Record<string, unknown> = {
      alias: requireAlias(modelAlias),
      texts: [...texts],
    };
    if (fallbackAliases?.length) {
      payload.fallbackAliases = fallbackAliases.filter(Boolean).map(requireAlias);
    }
    const data = await this.invoke<{
      model?: string;
      provider?: string;
      dimension?: number;
      embeddings?: number[][];
    }>('model/embed', payload);
    if (!Array.isArray(data.embeddings)) throw new Error('Invalid embedding response');
    return {
      model: data.model,
      provider: data.provider,
      dimension: Number(data.dimension ?? (data.embeddings[0]?.length || 0)),
      embeddings: data.embeddings,
    };
  }

  async embedOne(modelAlias: string, text: string): Promise<number[]> {
    const res = await this.embed(modelAlias, [text]);
    if (!res.embeddings.length) throw new Error('Embedding response contained no vectors');
    return res.embeddings[0];
  }

  async rerank(
    modelAlias: string,
    query: string,
    documents: string[],
    topN?: number,
    fallbackAliases?: string[],
  ): Promise<RerankItem[]> {
    if (!query || !query.trim()) throw new Error('query is required');
    if (!Array.isArray(documents) || documents.length === 0) throw new Error('documents must not be empty');
    const payload: Record<string, unknown> = {
      alias: requireAlias(modelAlias),
      query,
      documents: [...documents],
    };
    if (topN !== undefined) payload.topN = topN;
    if (fallbackAliases?.length) {
      payload.fallbackAliases = fallbackAliases.filter(Boolean).map(requireAlias);
    }
    const data = await this.invoke<{ results?: RerankItem[] }>('model/rerank', payload);
    if (!Array.isArray(data.results)) throw new Error('Expected rerank results array');
    return data.results;
  }

  async getPrompt(promptKey: string, options: { version?: number; label?: string } = {}): Promise<PromptTemplateView> {
    if (!promptKey || !promptKey.trim()) throw new Error('promptKey is required');
    const payload: Record<string, unknown> = { promptKey: promptKey.trim() };
    if (options.version !== undefined) payload.version = options.version;
    if (options.label?.trim()) payload.label = options.label.trim();
    const raw = await this.invoke<PromptTemplateView>('prompts/get', payload);
    const version = raw.version ?? raw.versionNo;
    const resolvedLabel = raw.resolvedLabel ?? raw.label;
    const systemTemplate = raw.systemTemplate ?? raw.systemPrompt;
    const userTemplate = raw.userTemplate ?? raw.userPrompt;
    const contentDigest = raw.contentDigest ?? raw.digest;
    return {
      ...raw,
      ...(version !== undefined ? { version, versionNo: version } : {}),
      ...(resolvedLabel !== undefined ? { resolvedLabel, label: resolvedLabel } : {}),
      ...(systemTemplate !== undefined ? { systemTemplate, systemPrompt: systemTemplate } : {}),
      ...(userTemplate !== undefined ? { userTemplate, userPrompt: userTemplate } : {}),
      ...(contentDigest !== undefined ? { contentDigest, digest: contentDigest } : {}),
    };
  }

  async renderPrompt(
    promptKey: string,
    variables: Record<string, unknown> = {},
    options: { version?: number; label?: string } = {},
  ): Promise<RenderedPrompt> {
    if (!promptKey || !promptKey.trim()) throw new Error('promptKey is required');
    const payload: Record<string, unknown> = { promptKey: promptKey.trim(), variables };
    if (options.version !== undefined) payload.version = options.version;
    if (options.label?.trim()) payload.label = options.label.trim();
    const raw = await this.invoke<Omit<RenderedPrompt, 'toChatMessages'>>('prompts/render', payload);
    const version = raw.version ?? raw.versionNo;
    const resolvedLabel = raw.resolvedLabel ?? raw.label;
    const contentDigest = raw.contentDigest ?? raw.digest;
    const normalized: Omit<RenderedPrompt, 'toChatMessages'> = {
      ...raw,
      ...(version !== undefined ? { version, versionNo: version } : {}),
      ...(resolvedLabel !== undefined ? { resolvedLabel, label: resolvedLabel } : {}),
      ...(contentDigest !== undefined ? { contentDigest, digest: contentDigest } : {}),
    };
    return {
      ...normalized,
      toChatMessages(): ChatMessage[] {
        return promptToChatMessages(normalized);
      },
    };
  }

  async searchKnowledge(
    knowledgeAlias: string,
    query: string,
    topK = 5,
    options?: KnowledgeSearchOptions,
  ): Promise<KnowledgeEvidence[]> {
    const payload: Record<string, unknown> = {
      alias: requireAlias(knowledgeAlias),
      query,
      topK,
    };
    if (options?.queries?.length) {
      payload.queries = options.queries.filter((q) => q && q.trim());
    }
    if (options?.contextWindowChunks !== undefined) {
      payload.contextWindowChunks = options.contextWindowChunks;
    }
    const data = await this.invoke<KnowledgeEvidence[]>('knowledge/search', payload);
    if (!Array.isArray(data)) throw new Error('Expected knowledge evidence list');
    return data;
  }

  async search(knowledgeAlias: string, query: string, topK = 5): Promise<KnowledgeEvidence[]> {
    return this.searchKnowledge(knowledgeAlias, query, topK);
  }

  async storePut(
    namespace: string[] | string,
    key: string,
    value: Record<string, unknown>,
    options?: StorePutOptions,
  ): Promise<StoreItem> {
    if (!value || typeof value !== 'object' || Array.isArray(value)) {
      throw new Error('Store value must be a JSON object');
    }
    const payload: Record<string, unknown> = {
      namespace: normalizeStoreNamespace(namespace, false),
      key: requireStoreKey(key),
      value: { ...value },
    };
    if (options?.indexText !== undefined) payload.indexText = options.indexText;
    if (options?.embeddingAlias) payload.embeddingAlias = requireAlias(options.embeddingAlias);
    if (options?.ttlSeconds !== undefined) payload.ttlSeconds = options.ttlSeconds;
    return this.invoke<StoreItem>('store/put', payload);
  }

  async storeGet(namespace: string[] | string, key: string): Promise<StoreItem | null> {
    const data = await this.invoke<{ found?: boolean; item?: StoreItem | null }>('store/get', {
      namespace: normalizeStoreNamespace(namespace, false),
      key: requireStoreKey(key),
    });
    if (!data?.found || !data.item) return null;
    return data.item;
  }

  async storeDelete(namespace: string[] | string, key: string): Promise<boolean> {
    const data = await this.invoke<{ deleted?: boolean }>('store/delete', {
      namespace: normalizeStoreNamespace(namespace, false),
      key: requireStoreKey(key),
    });
    return Boolean(data?.deleted);
  }

  async storeSearch(options: StoreSearchOptions = {}): Promise<StoreSearchHit[]> {
    const payload: Record<string, unknown> = {};
    const prefix = normalizeStoreNamespace(options.namespacePrefix, true);
    if (prefix.length > 0) payload.namespacePrefix = prefix;
    if (options.query?.trim()) payload.query = options.query.trim();
    if (options.filter && Object.keys(options.filter).length > 0) payload.filter = { ...options.filter };
    if (options.embeddingAlias) payload.embeddingAlias = requireAlias(options.embeddingAlias);
    if (options.limit !== undefined) payload.limit = options.limit;
    const data = await this.invoke<StoreSearchHit[]>('store/search', payload);
    if (!Array.isArray(data)) throw new Error('Expected store search hit list');
    return data;
  }

  async storeNamespaces(
    options: { prefix?: string[] | string; maxDepth?: number; limit?: number } = {},
  ): Promise<StoreNamespaceSummary[]> {
    const payload: Record<string, unknown> = {};
    const prefix = normalizeStoreNamespace(options.prefix, true);
    if (prefix.length > 0) payload.prefix = prefix;
    if (options.maxDepth !== undefined) payload.maxDepth = options.maxDepth;
    if (options.limit !== undefined) payload.limit = options.limit;
    const data = await this.invoke<StoreNamespaceSummary[]>('store/namespaces', payload);
    if (!Array.isArray(data)) throw new Error('Expected store namespace summary list');
    return data;
  }
}

export class ReachAiClient {
  readonly resources: ReachAiResources;
  readonly workflows: ReachWorkflowClient;
  private readonly fetcher: typeof fetch;

  constructor(options: ReachClientOptions) {
    this.resources = new ReachAiResources(options);
    this.workflows = new ReachWorkflowClient(options);
    this.fetcher = options.fetch || fetch;
  }

  listAvailableModels(alias?: string) { return this.resources.listAvailableModels(alias); }
  uploadModelFile(alias: string, bytes: Uint8Array, mimeType: string) { return this.resources.uploadModelFile(alias, bytes, mimeType); }
  ocr(alias: string, fileRef: string) { return this.resources.ocr(alias, fileRef); }
  transcribe(alias: string, fileRef: string) { return this.resources.transcribe(alias, fileRef); }
  synthesizeSpeech(alias: string, text: string, voice?: string) { return this.resources.synthesizeSpeech(alias, text, voice); }

  generate(modelAlias: string, prompt: string): Promise<string> {
    return this.resources.generate(modelAlias, prompt);
  }

  generateJson<T = Record<string, unknown>>(modelAlias: string, prompt: string): Promise<T> {
    return this.resources.generateJson<T>(modelAlias, prompt);
  }

  chat(modelAlias: string, messages: ChatMessage[], options?: ChatOptions): Promise<ChatCompletion> {
    return this.resources.chat(modelAlias, messages, options);
  }

  chatStructured<T = Record<string, unknown>>(
    modelAlias: string,
    messages: ChatMessage[],
    jsonSchema: Record<string, unknown>,
    options?: ChatOptions,
  ): Promise<T> {
    return this.resources.chatStructured<T>(modelAlias, messages, jsonSchema, options);
  }

  streamChat(modelAlias: string, messages: ChatMessage[], options?: ChatOptions): AsyncGenerator<ChatStreamEvent> {
    return this.resources.streamChat(modelAlias, messages, options);
  }

  embed(modelAlias: string, texts: string[], fallbackAliases?: string[]): Promise<EmbeddingResult> {
    return this.resources.embed(modelAlias, texts, fallbackAliases);
  }

  embedOne(modelAlias: string, text: string): Promise<number[]> {
    return this.resources.embedOne(modelAlias, text);
  }

  rerank(
    modelAlias: string,
    query: string,
    documents: string[],
    topN?: number,
    fallbackAliases?: string[],
  ): Promise<RerankItem[]> {
    return this.resources.rerank(modelAlias, query, documents, topN, fallbackAliases);
  }

  getPrompt(promptKey: string, options?: { version?: number; label?: string }): Promise<PromptTemplateView> {
    return this.resources.getPrompt(promptKey, options);
  }

  renderPrompt(
    promptKey: string,
    variables?: Record<string, unknown>,
    options?: { version?: number; label?: string },
  ): Promise<RenderedPrompt> {
    return this.resources.renderPrompt(promptKey, variables, options);
  }

  searchKnowledge(
    knowledgeAlias: string,
    query: string,
    topK = 5,
    options?: KnowledgeSearchOptions,
  ): Promise<KnowledgeEvidence[]> {
    return this.resources.searchKnowledge(knowledgeAlias, query, topK, options);
  }

  storePut(
    namespace: string[] | string,
    key: string,
    value: Record<string, unknown>,
    options?: StorePutOptions,
  ): Promise<StoreItem> {
    return this.resources.storePut(namespace, key, value, options);
  }

  storeGet(namespace: string[] | string, key: string): Promise<StoreItem | null> {
    return this.resources.storeGet(namespace, key);
  }

  storeDelete(namespace: string[] | string, key: string): Promise<boolean> {
    return this.resources.storeDelete(namespace, key);
  }

  storeSearch(options?: StoreSearchOptions): Promise<StoreSearchHit[]> {
    return this.resources.storeSearch(options);
  }

  storeNamespaces(
    options?: { prefix?: string[] | string; maxDepth?: number; limit?: number },
  ): Promise<StoreNamespaceSummary[]> {
    return this.resources.storeNamespaces(options);
  }

  runWorkflow(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): Promise<WorkflowExecutionResult> {
    return this.workflows.run(workflowCode, inputs, options);
  }

  startWorkflow(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): Promise<WorkflowExecutionResult> {
    return this.workflows.start(workflowCode, inputs, options);
  }

  streamWorkflow(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): AsyncGenerator<WorkflowStreamEvent> {
    return this.workflows.stream(workflowCode, inputs, options);
  }

  signalWorkflow(executionId: string, options?: SignalOptions): Promise<WorkflowExecutionResult> {
    return this.workflows.signal(executionId, options);
  }

  async syncWorkflows(
    graphs: Array<ReachGraph | Record<string, unknown>>,
    apply = true,
  ): Promise<Record<string, unknown>> {
    const items = graphs.map((g) => (g instanceof ReachGraph ? g.toDefinition() : { ...g }));
    return this.syncRegistryDefinitions('agent-graphs', 'graphs', items, apply);
  }

  async syncAgents(
    agents: Array<ReachAgent | ReachAgentDefinition>,
    apply = true,
  ): Promise<Record<string, unknown>> {
    const items = agents.map((a) => (a instanceof ReachAgent ? a.toJSON() : { ...a }));
    return this.syncRegistryDefinitions('agents', 'agents', items, apply);
  }

  private async syncRegistryDefinitions(
    resource: string,
    collectionKey: string,
    items: unknown[],
    apply: boolean,
  ): Promise<Record<string, unknown>> {
    const path = `/api/registry/projects/${encodeURIComponent(this.resources.projectCode)}/${resource}/sync`;
    const body = {
      syncId: randomUUID(),
      source: 'SDK',
      apply: Boolean(apply),
      [collectionKey]: items,
    };
    const raw = Buffer.from(JSON.stringify(body), 'utf8');
    const headers = this.resources.signHeaders('POST', path, raw);
    const response = await this.fetcher(this.resources.registryUrl + path, {
      method: 'POST',
      headers,
      body: raw,
      redirect: 'error',
    });
    if (!response.ok) {
      throw new Error(`ReachAI ${resource}/sync returned HTTP ${response.status}`);
    }
    const envelope = (await response.json()) as { code?: number; data?: Record<string, unknown> };
    if (envelope && envelope.code !== undefined && envelope.code !== 200) {
      throw new Error(`ReachAI ${resource}/sync failed`);
    }
    return envelope?.data && typeof envelope.data === 'object' ? envelope.data : (envelope as Record<string, unknown>);
  }
}
