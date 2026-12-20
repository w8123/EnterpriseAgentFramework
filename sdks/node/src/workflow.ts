import { withoutTrailingSlashes } from './url';
import { createHash, createHmac, randomUUID } from 'node:crypto';
import { bodySignature, secureEqual } from './protocol';

const PROJECT_CODE_RE = /^[a-z0-9][a-z0-9_-]{0,95}$/;
const EXECUTION_ID_RE = /^[A-Za-z0-9_-]{4,96}$/;

export interface WorkflowClientOptions {
  registryUrl: string;
  projectCode: string;
  appKey: string;
  appSecret: string;
  fetch?: typeof fetch;
}

export interface WorkflowRunOptions {
  versionId?: number;
  message?: string;
  timeoutMs?: number;
  actorId?: string;
  idempotencyKey?: string;
  businessKey?: string;
  callbackUrl?: string;
  callbackSecret?: string;
  webhookFormat?: 'standard' | 'feishu' | 'dingtalk' | 'wecom';
  conversationId?: string;
  interruptBefore?: string[];
  interruptAfter?: string[];
}

export interface StateUpdateOptions {
  checkpointId?: string;
  asNode?: string;
  resumeNodeId?: string;
  actorId?: string;
  values?: Record<string, unknown>;
  conversationVariables?: Record<string, unknown>;
  nodeOutputs?: Record<string, unknown>;
  forkAndRun?: boolean;
  allowSideEffectReplay?: boolean;
  interruptBefore?: string[];
  interruptAfter?: string[];
}

export interface RecoverOptions {
  checkpointId?: string;
  actorId?: string;
  allowSideEffectReplay?: boolean;
  interruptBefore?: string[];
  interruptAfter?: string[];
}

export interface FeedbackSubmission {
  key: string;
  score?: number;
  value?: string;
  comment?: string;
  source?: string;
  actorId?: string;
  correction?: Record<string, unknown>;
}

export interface SignalOptions {
  action?: string;
  values?: Record<string, unknown>;
  message?: string;
  idempotencyKey?: string;
  actorId?: string;
}

export interface WorkflowExecutionResult {
  executionId: string;
  traceId?: string;
  projectCode?: string;
  workflowId?: string;
  workflowCode?: string;
  versionId?: number;
  status: string;
  success: boolean;
  waiting: boolean;
  code?: string;
  answer?: string;
  structuredOutput?: unknown;
  nodeId?: string;
  nodeType?: string;
  interactionId?: string;
  uiRequest?: unknown;
  errorMessage?: string;
  idempotencyKey?: string;
  businessKey?: string;
  conversationId?: string;
  conversationVariables?: Record<string, unknown>;
}

export interface WorkflowStreamEvent {
  event: string;
  data: Record<string, unknown>;
  text?: string;
  reasoning?: string;
  progress?: Record<string, unknown>;
  result?: WorkflowExecutionResult;
}

export interface BatchItemResult {
  index: number;
  success: boolean;
  result?: WorkflowExecutionResult;
  errorMessage?: string;
}

export function isTerminalStatus(status: string | undefined): boolean {
  return status === 'COMPLETED' || status === 'FAILED' || status === 'CANCELLED';
}

export function verifyWebhookSignature(
  secret: string,
  timestamp: string,
  rawBody: string | Buffer,
  signatureHeader: string,
): boolean {
  if (!secret || !timestamp || !signatureHeader) return false;
  const trimmed = signatureHeader.trim();
  if (!trimmed.startsWith('sha256=')) return false;
  const provided = trimmed.slice(7).toLowerCase();
  const bodyStr = Buffer.isBuffer(rawBody) ? rawBody.toString('utf8') : rawBody;
  const expected = createHmac('sha256', secret).update(`${timestamp}\n${bodyStr}`, 'utf8').digest('hex');
  return secureEqual(expected, provided);
}

export class ReachWorkflowClient {
  private readonly registryUrl: string;
  private readonly projectCode: string;
  private readonly appKey: string;
  private readonly appSecret: string;
  private readonly fetcher: typeof fetch;

  constructor(options: WorkflowClientOptions) {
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

  private basePath(): string {
    return `/api/project-workflows/${encodeURIComponent(this.projectCode)}`;
  }

  private signHeaders(method: string, path: string, body: Buffer): Record<string, string> {
    const timestamp = String(Date.now());
    const nonce = randomUUID();
    const digest = createHash('sha256').update(body).digest('hex');
    const sig = bodySignature(method, path, this.projectCode, this.appKey, timestamp, nonce, body, this.appSecret);
    const headers: Record<string, string> = {
      'X-ReachAI-App-Key': this.appKey,
      'X-ReachAI-Timestamp': timestamp,
      'X-ReachAI-Nonce': nonce,
      'X-ReachAI-Body-SHA256': digest,
      'X-ReachAI-Signature': sig,
    };
    if (method !== 'GET') {
      headers['Content-Type'] = 'application/json';
    }
    return headers;
  }

  private buildRunBody(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): Record<string, unknown> {
    if (!workflowCode || !workflowCode.trim()) throw new Error('workflowCode is required');
    const body: Record<string, unknown> = { workflowCode: workflowCode.trim() };
    if (options?.versionId !== undefined) body.versionId = options.versionId;
    if (options?.message?.trim()) body.message = options.message.trim();
    if (inputs !== undefined) body.inputs = inputs;
    if (options?.timeoutMs !== undefined) body.timeoutMs = options.timeoutMs;
    if (options?.actorId?.trim()) body.actorId = options.actorId.trim();
    if (options?.idempotencyKey?.trim()) body.idempotencyKey = options.idempotencyKey.trim();
    if (options?.businessKey?.trim()) body.businessKey = options.businessKey.trim();
    if (options?.callbackUrl?.trim()) body.callbackUrl = options.callbackUrl.trim();
    if (options?.callbackSecret?.trim()) body.callbackSecret = options.callbackSecret.trim();
    if (options?.webhookFormat?.trim()) body.webhookFormat = options.webhookFormat.trim();
    if (options?.conversationId?.trim()) body.conversationId = options.conversationId.trim();
    if (options?.interruptBefore?.length) body.interruptBefore = options.interruptBefore.filter(Boolean);
    if (options?.interruptAfter?.length) body.interruptAfter = options.interruptAfter.filter(Boolean);
    return body;
  }

  private async requestJson<T>(method: 'GET' | 'POST', suffix: string, payload?: Record<string, unknown>): Promise<T> {
    const path = this.basePath() + suffix;
    const raw = method === 'GET' ? Buffer.alloc(0) : Buffer.from(JSON.stringify(payload || {}), 'utf8');
    const headers = this.signHeaders(method, path, raw);
    const response = await this.fetcher(this.registryUrl + path, {
      method,
      headers,
      body: method === 'GET' ? undefined : raw,
      redirect: 'error',
    });
    if (!response.ok) {
      throw new Error(`ReachAI workflow request returned HTTP ${response.status}`);
    }
    const envelope = (await response.json()) as { code?: number; message?: string; data?: T };
    if (!envelope || envelope.code !== 200 || envelope.data === undefined) {
      throw new Error(`ReachAI workflow request failed: ${envelope?.message || 'empty data'}`);
    }
    return envelope.data;
  }

  async run(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): Promise<WorkflowExecutionResult> {
    return this.requestJson<WorkflowExecutionResult>('POST', '/run', this.buildRunBody(workflowCode, inputs, options));
  }

  async start(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): Promise<WorkflowExecutionResult> {
    return this.requestJson<WorkflowExecutionResult>('POST', '/start', this.buildRunBody(workflowCode, inputs, options));
  }

  async *stream(
    workflowCode: string,
    inputs?: Record<string, unknown>,
    options?: WorkflowRunOptions,
  ): AsyncGenerator<WorkflowStreamEvent> {
    const path = this.basePath() + '/stream';
    const raw = Buffer.from(JSON.stringify(this.buildRunBody(workflowCode, inputs, options)), 'utf8');
    const headers = { ...this.signHeaders('POST', path, raw), Accept: 'text/event-stream' };
    const response = await this.fetcher(this.registryUrl + path, {
      method: 'POST',
      headers,
      body: raw,
      redirect: 'error',
    });
    if (!response.ok || !response.body) {
      throw new Error(`ReachAI workflow stream returned HTTP ${response.status}`);
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder('utf-8');
    let buffer = '';
    let eventName = 'message';
    let dataLines: string[] = [];

    const parseEvent = (name: string, joined: string): WorkflowStreamEvent => {
      const parsed = joined.trim() ? (JSON.parse(joined) as Record<string, unknown>) : {};
      const text =
        (name === 'message.delta' || name === 'node.output.delta') && typeof parsed.text === 'string'
          ? parsed.text
          : undefined;
      const reasoning =
        name === 'node.reasoning.delta' && typeof parsed.text === 'string' ? parsed.text : undefined;
      const progress = name === 'node.progress' ? { ...parsed } : undefined;
      const result = ['execution.completed', 'execution.waiting', 'execution.cancelled', 'execution.failed'].includes(name)
        ? (parsed as unknown as WorkflowExecutionResult)
        : undefined;
      return { event: name, data: parsed, text, reasoning, progress, result };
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
            yield parseEvent(eventName, dataLines.join('\n'));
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
      yield parseEvent(eventName, dataLines.join('\n'));
    }
  }

  async get(executionId: string): Promise<WorkflowExecutionResult> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    return this.requestJson<WorkflowExecutionResult>('GET', `/executions/${executionId}`);
  }

  async listByBusinessKey(businessKey: string, limit = 20): Promise<WorkflowExecutionResult[]> {
    if (!businessKey || !businessKey.trim()) throw new Error('businessKey is required');
    const data = await this.requestJson<{ items?: WorkflowExecutionResult[] }>('POST', '/executions/query', {
      businessKey: businessKey.trim(),
      limit: Math.max(1, Math.min(100, limit)),
    });
    return Array.isArray(data?.items) ? data.items : [];
  }

  async getTrace(executionId: string): Promise<Record<string, unknown>> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    return this.requestJson<Record<string, unknown>>('GET', `/executions/${executionId}/trace`);
  }

  async listCheckpoints(executionId: string): Promise<Array<Record<string, unknown>>> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    const data = await this.requestJson<Array<Record<string, unknown>> | { items?: Array<Record<string, unknown>> }>(
      'GET',
      `/executions/${executionId}/checkpoints`,
    );
    if (Array.isArray(data)) return data;
    return Array.isArray(data?.items) ? data.items : [];
  }

  async getCheckpoint(executionId: string, checkpointId: string): Promise<Record<string, unknown>> {
    if (!EXECUTION_ID_RE.test(executionId) || !EXECUTION_ID_RE.test(checkpointId)) {
      throw new Error('Invalid executionId or checkpointId');
    }
    return this.requestJson<Record<string, unknown>>('GET', `/executions/${executionId}/checkpoints/${checkpointId}`);
  }

  async updateState(
    executionId: string,
    options: StateUpdateOptions = {},
  ): Promise<{ checkpoint?: Record<string, unknown>; forkedExecution?: WorkflowExecutionResult }> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    const body: Record<string, unknown> = {
      forkAndRun: Boolean(options.forkAndRun),
      allowSideEffectReplay: Boolean(options.allowSideEffectReplay),
    };
    if (options.checkpointId) body.checkpointId = options.checkpointId;
    if (options.asNode) body.asNode = options.asNode;
    if (options.resumeNodeId) body.resumeNodeId = options.resumeNodeId;
    if (options.actorId) body.actorId = options.actorId;
    if (options.values !== undefined) body.values = { ...options.values };
    if (options.conversationVariables !== undefined) body.conversationVariables = { ...options.conversationVariables };
    if (options.nodeOutputs !== undefined) body.nodeOutputs = { ...options.nodeOutputs };
    if (options.interruptBefore?.length) body.interruptBefore = [...options.interruptBefore];
    if (options.interruptAfter?.length) body.interruptAfter = [...options.interruptAfter];
    return this.requestJson<{ checkpoint?: Record<string, unknown>; forkedExecution?: WorkflowExecutionResult }>(
      'POST',
      `/executions/${executionId}/state`,
      body,
    );
  }

  async recover(executionId: string, options: RecoverOptions = {}): Promise<WorkflowExecutionResult> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    const body: Record<string, unknown> = { allowSideEffectReplay: Boolean(options.allowSideEffectReplay) };
    if (options.checkpointId) body.checkpointId = options.checkpointId;
    if (options.actorId) body.actorId = options.actorId;
    if (options.interruptBefore?.length) body.interruptBefore = [...options.interruptBefore];
    if (options.interruptAfter?.length) body.interruptAfter = [...options.interruptAfter];
    return this.requestJson<WorkflowExecutionResult>('POST', `/executions/${executionId}/recover`, body);
  }

  async submitFeedback(executionId: string, submission: FeedbackSubmission): Promise<Record<string, unknown>> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    if (!submission?.key || !submission.key.trim()) throw new Error('feedback key is required');
    const body: Record<string, unknown> = { key: submission.key.trim() };
    if (submission.score !== undefined) body.score = submission.score;
    if (submission.value !== undefined) body.value = submission.value;
    if (submission.comment !== undefined) body.comment = submission.comment;
    if (submission.source !== undefined) body.source = submission.source;
    if (submission.actorId !== undefined) body.actorId = submission.actorId;
    if (submission.correction !== undefined) body.correction = { ...submission.correction };
    return this.requestJson<Record<string, unknown>>('POST', `/executions/${executionId}/feedback`, body);
  }

  async listFeedback(executionId: string): Promise<Array<Record<string, unknown>>> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    const data = await this.requestJson<Array<Record<string, unknown>> | { items?: Array<Record<string, unknown>> }>(
      'GET',
      `/executions/${executionId}/feedback`,
    );
    if (Array.isArray(data)) return data;
    return Array.isArray(data?.items) ? data.items : [];
  }

  async appendClientSpans(
    executionId: string,
    spans: Array<Record<string, unknown>>,
  ): Promise<Record<string, unknown>> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    if (!Array.isArray(spans) || !spans.length || spans.length > 64) {
      throw new Error('spans must contain 1..64 items');
    }
    return this.requestJson<Record<string, unknown>>('POST', `/executions/${executionId}/spans`, { spans });
  }

  async signal(executionId: string, options: SignalOptions = {}): Promise<WorkflowExecutionResult> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    const body: Record<string, unknown> = { action: options.action || 'submit' };
    if (options.values !== undefined) body.values = options.values;
    if (options.message) body.message = options.message;
    if (options.idempotencyKey) body.idempotencyKey = options.idempotencyKey;
    if (options.actorId) body.actorId = options.actorId;
    return this.requestJson<WorkflowExecutionResult>('POST', `/executions/${executionId}/signal`, body);
  }

  async approve(executionId: string, options: Omit<SignalOptions, 'action'> = {}): Promise<WorkflowExecutionResult> {
    return this.signal(executionId, { ...options, action: 'approved' });
  }

  async reject(executionId: string, options: Omit<SignalOptions, 'action'> = {}): Promise<WorkflowExecutionResult> {
    return this.signal(executionId, { ...options, action: 'rejected' });
  }

  async cancel(executionId: string): Promise<WorkflowExecutionResult> {
    if (!EXECUTION_ID_RE.test(executionId)) throw new Error('Invalid executionId');
    return this.requestJson<WorkflowExecutionResult>('POST', `/executions/${executionId}/cancel`, {});
  }

  async awaitCompletion(
    executionId: string,
    pollIntervalMs = 500,
    timeoutMs = 120_000,
  ): Promise<WorkflowExecutionResult> {
    const deadline = Date.now() + Math.max(50, timeoutMs);
    const interval = Math.max(20, pollIntervalMs);
    while (true) {
      const current = await this.get(executionId);
      if (isTerminalStatus(current.status) || current.waiting) {
        return current;
      }
      if (Date.now() >= deadline) {
        throw new Error(`Workflow execution ${executionId} timed out after ${timeoutMs}ms`);
      }
      await new Promise((resolve) => setTimeout(resolve, interval));
    }
  }

  async runBatch(
    workflowCode: string,
    batchInputs: Array<Record<string, unknown>>,
    maxConcurrency = 4,
    baseOptions?: WorkflowRunOptions,
  ): Promise<BatchItemResult[]> {
    if (!batchInputs.length) return [];
    const concurrency = Math.max(1, Math.min(16, Math.min(maxConcurrency, batchInputs.length)));
    const results: BatchItemResult[] = new Array(batchInputs.length);
    let cursor = 0;

    const worker = async (): Promise<void> => {
      while (true) {
        const index = cursor++;
        if (index >= batchInputs.length) return;
        const itemOpts: WorkflowRunOptions = {
          ...baseOptions,
          idempotencyKey: baseOptions?.idempotencyKey ? `${baseOptions.idempotencyKey}#${index}` : undefined,
          businessKey: baseOptions?.businessKey ? `${baseOptions.businessKey}#${index}` : undefined,
        };
        try {
          const res = await this.run(workflowCode, batchInputs[index], itemOpts);
          results[index] = { index, success: Boolean(res.success), result: res, errorMessage: res.errorMessage };
        } catch (err) {
          results[index] = {
            index,
            success: false,
            errorMessage: err instanceof Error ? err.message : String(err),
          };
        }
      }
    };

    await Promise.all(Array.from({ length: concurrency }, () => worker()));
    return results;
  }
}

export interface GraphRetryPolicy {
  enabled?: boolean;
  maxAttempts?: number;
  backoffMs?: number;
}

export interface GraphErrorPolicy {
  strategy?: 'TERMINATE' | 'CONTINUE' | 'FALLBACK' | string;
  fallbackNodeId?: string;
  defaultOutput?: Record<string, unknown>;
  timeoutMs?: number;
}

export interface GraphCommonNodeOptions {
  outputAlias?: string;
  name?: string;
  description?: string;
  retry?: GraphRetryPolicy;
  errorPolicy?: GraphErrorPolicy;
}

export interface GraphUserInputOptions extends GraphCommonNodeOptions {}

export interface GraphFileInputOptions extends GraphCommonNodeOptions {
  sourceExpression?: string;
  [key: string]: unknown;
}

export interface GraphFileOutputOptions extends GraphCommonNodeOptions {
  fileName?: string;
  sourceExpression?: string;
  [key: string]: unknown;
}

export interface GraphLlmOptions extends GraphCommonNodeOptions {
  systemPrompt?: string;
  modelInstanceId?: string;
  visionInputs?: string[];
  outputSchema?: Array<Record<string, unknown>>;
  structuredOutput?: boolean;
  strictJsonSchema?: boolean;
  schemaRepairRetries?: number;
  streamReasoning?: boolean;
  memoryEnabled?: boolean;
  memoryWindowSize?: number;
  promptTemplateMode?: 'simple' | 'messages' | string;
  messages?: Array<Record<string, unknown>>;
  contextVariables?: string[];
  agentTools?: Array<string | Record<string, unknown>>;
  maxToolIterations?: number;
  modelParams?: Record<string, unknown>;
}

export interface GraphRetrieveOptions extends GraphCommonNodeOptions {
  knowledgeBaseCodes?: string[];
  topK?: number;
  similarityThreshold?: number;
  searchMode?: string;
  rerankEnabled?: boolean;
  evidencePolicy?: string;
  metadataFilters?: Array<Record<string, unknown>>;
  metadataFilterLogic?: string;
  contextWindowChunks?: number;
  queryRewriteEnabled?: boolean;
  maxRewriteQueries?: number;
  queryRewriteModelInstanceId?: string;
}

export interface GraphKnowledgeWriteOptions extends GraphCommonNodeOptions {
  mode?: string;
  tags?: string[];
}

export interface GraphToolOptions extends GraphCommonNodeOptions {
  credentialRef?: string;
  arguments?: Record<string, unknown>;
}

export interface GraphHttpRequestOptions extends GraphCommonNodeOptions {
  queryParams?: Record<string, string>;
  headers?: Record<string, string>;
  bodyType?: string;
  body?: unknown;
  timeoutMs?: number;
  credentialRef?: string;
  retryAllowNonIdempotent?: boolean;
}

export interface GraphMcpCallOptions extends GraphCommonNodeOptions {
  serverRef?: string;
  headers?: Record<string, string>;
  timeoutMs?: number;
  credentialRef?: string;
  retryAllowNonIdempotent?: boolean;
  arguments?: Record<string, unknown>;
}

export interface GraphDocumentExtractOptions extends GraphCommonNodeOptions {
  maxChars?: number;
}

export interface GraphParameterExtractOptions extends GraphCommonNodeOptions {
  extractMode?: string;
  inputExpression?: string;
  modelInstanceId?: string;
  systemPrompt?: string;
  userPrompt?: string;
  modelParams?: Record<string, unknown>;
}

export interface GraphIntentClassifierOptions extends GraphCommonNodeOptions {
  strategy?: string;
  inputExpression?: string;
  defaultRoute?: string;
  modelInstanceId?: string;
  confidenceThreshold?: number;
  llmPrompt?: string;
}

export interface GraphVariableAggregatorOptions extends GraphCommonNodeOptions {
  aggregateMode?: string;
  mode?: string;
  template?: string;
}

export interface GraphCodeOptions extends GraphCommonNodeOptions {
  inputs?: Record<string, string>;
  outputs?: Record<string, unknown>;
  timeoutMs?: number;
}

export interface GraphLoopOptions extends GraphCommonNodeOptions {
  mode?: 'FOREACH' | 'WHILE' | string;
  collection?: string;
  bodyEntry: string;
  bodyExit?: string;
  bodyNodeIds?: string[];
  itemAlias?: string;
  indexAlias?: string;
  bodyOutput?: string;
  parallelism?: number;
  errorMode?: string;
  breakConditions?: Array<Record<string, unknown>>;
  breakLogic?: string;
  loopVariables?: Array<Record<string, unknown>> | Record<string, unknown>;
  maxIterations?: number;
}

export interface GraphParallelOptions extends GraphCommonNodeOptions {
  maxConcurrency?: number;
  failureMode?: string;
}

export interface GraphDynamicParallelOptions extends GraphCommonNodeOptions {
  itemAlias?: string;
  indexAlias?: string;
  maxItems?: number;
  maxConcurrency?: number;
  failureMode?: string;
  joinNodeId?: string;
}

export interface GraphSubWorkflowOptions extends GraphCommonNodeOptions {
  versionId?: number;
  allowPause?: boolean;
}

export interface GraphHumanApprovalOptions extends GraphCommonNodeOptions {
  approverMode?: string;
  approverUsers?: Array<string | Record<string, unknown>>;
  approverRoles?: string[];
  allowRunnerApprove?: boolean;
  timeoutSeconds?: number;
  onTimeout?: string;
  defaultRoute?: string;
  notifyWebhookFormat?: string;
  notifyWebhookUrl?: string;
  notifyWebhookSecret?: string;
}

export interface GraphInteractionOptions extends GraphCommonNodeOptions {
  message?: string;
  component?: string;
  fields?: Array<Record<string, unknown>>;
  options?: unknown[];
  actions?: unknown[];
  protectedAction?: string;
  dataExpression?: string;
  binding?: Record<string, unknown>;
  dataSources?: Record<string, unknown>;
  renderSchema?: Record<string, unknown>;
  blocking?: boolean;
  presentationMode?: string;
}

export interface GraphPageActionOptions extends GraphCommonNodeOptions {
  pageKey?: string;
  projectCode?: string;
  routePattern?: string;
  title?: string;
  confirm?: boolean;
  args?: Record<string, unknown>;
}

export interface GraphAnswerOptions extends GraphCommonNodeOptions {
  continueAfterAnswer?: boolean;
  directAnswer?: boolean;
}

const HTTP_OPTION_KEYS = new Set([
  'queryParams',
  'headers',
  'bodyType',
  'body',
  'timeoutMs',
  'credentialRef',
  'retryAllowNonIdempotent',
  'outputAlias',
  'name',
  'description',
  'retry',
  'errorPolicy',
]);

const COMMON_NODE_OPTION_KEYS = new Set([
  'outputAlias',
  'name',
  'description',
  'retry',
  'errorPolicy',
]);

function normalizeCommonOptions(optionsOrName?: GraphCommonNodeOptions | string): GraphCommonNodeOptions {
  if (typeof optionsOrName === 'string') return { name: optionsOrName };
  return optionsOrName || {};
}

function normalizeConditionGroups(rawItems: Array<Record<string, unknown>> | undefined): Array<Record<string, unknown>> {
  if (!Array.isArray(rawItems) || !rawItems.length) return [];
  const groups: Array<Record<string, unknown>> = [];
  for (let i = 0; i < rawItems.length; i++) {
    const item = rawItems[i];
    if (!item || typeof item !== 'object') continue;
    if (Array.isArray(item.conditions)) {
      const gid = String(item.id || `branch_${i + 1}`).trim();
      groups.push({
        id: gid,
        label: String(item.label || gid).trim(),
        logic: String(item.logic || 'AND').trim().toUpperCase(),
        conditions: [...item.conditions],
      });
    } else {
      const route = String(item.route || item.id || (i === 0 ? 'true' : `branch_${i + 1}`)).trim();
      const cond: Record<string, unknown> = {
        left: item.left ?? item.variable ?? item.field ?? '',
        operator: item.operator ?? 'equals',
      };
      const right = item.right !== undefined ? item.right : item.value;
      if (right !== undefined && right !== null) {
        cond.right = right;
      }
      groups.push({
        id: route,
        label: route,
        logic: 'AND',
        conditions: [cond],
      });
    }
  }
  return groups;
}

export class ReachGraph {
  readonly workflowCode: string;
  readonly name: string;
  readonly description: string;
  private entryNodeId?: string;
  private exitNodeIds: string[] = [];
  private readonly inputFields: Array<{
    name: string;
    type: string;
    required: boolean;
    description?: string;
    defaultValue?: unknown;
  }> = [];
  private explicitInputSchema?: Record<string, unknown>;
  private readonly envMap: Record<string, unknown> = {};
  private readonly conversationVariables: Array<Record<string, unknown>> = [];
  private readonly stateReducers: Record<string, string> = {};
  private readonly nodes: Array<Record<string, unknown>> = [];
  private readonly edges: Array<Record<string, unknown>> = [];

  private constructor(code: string, name?: string, description?: string) {
    this.workflowCode = code;
    this.name = name || code;
    this.description = description || '';
  }

  static workflow(code: string, name?: string, description?: string): ReachGraph {
    return new ReachGraph(code, name, description);
  }

  entry(nodeId: string): this {
    this.entryNodeId = nodeId;
    return this;
  }

  exits(...nodeIds: string[]): this {
    this.exitNodeIds = nodeIds.filter(Boolean);
    return this;
  }

  env(key: string, value: unknown): this {
    this.envMap[key] = value;
    return this;
  }

  setInputSchema(schema: Record<string, unknown>): this {
    this.explicitInputSchema = { ...schema };
    return this;
  }

  inputField(name: string, type = 'string', required = true, description?: string, defaultValue?: unknown): this {
    this.inputFields.push({
      name,
      type,
      required,
      ...(description ? { description } : {}),
      ...(defaultValue !== undefined ? { defaultValue } : {}),
    });
    return this;
  }

  conversationVar(name: string, type = 'string', defaultValue?: unknown, description?: string): this {
    const varName = name.trim();
    if (!varName) throw new Error('conversation variable name is required');
    const item: Record<string, unknown> = { name: varName, type: type || 'string' };
    if (defaultValue !== undefined && defaultValue !== null) {
      item.defaultValue = defaultValue;
    }
    if (description && description.trim()) {
      item.description = description.trim();
    }
    const existingIdx = this.conversationVariables.findIndex((v) => v.name === varName);
    if (existingIdx >= 0) {
      this.conversationVariables[existingIdx] = item;
    } else {
      this.conversationVariables.push(item);
    }
    return this;
  }

  node(
    id: string,
    type: string,
    config: Record<string, unknown> = {},
    nameOrOptions?: string | GraphCommonNodeOptions,
    ref?: Record<string, unknown>,
  ): this {
    const common = normalizeCommonOptions(nameOrOptions);
    return this.addNode(id, type.trim().toUpperCase(), { ...config }, common.name, ref, common);
  }

  private addNode(
    id: string,
    type: string,
    config: Record<string, unknown>,
    name?: string,
    ref?: Record<string, unknown>,
    common?: GraphCommonNodeOptions,
  ): this {
    if (!this.entryNodeId) this.entryNodeId = id;
    const node: Record<string, unknown> = { id, type, name: name || common?.name || id, config };
    if (common?.description && common.description.trim()) {
      node.description = common.description.trim();
    }
    if (ref) node.ref = ref;
    if (common?.retry) {
      node.retry = {
        enabled: common.retry.enabled ?? true,
        maxAttempts: Math.trunc(common.retry.maxAttempts ?? 2),
        backoffMs: Math.trunc(common.retry.backoffMs ?? 500),
      };
    }
    if (common?.errorPolicy) {
      const ep: Record<string, unknown> = {};
      if (common.errorPolicy.strategy) ep.strategy = String(common.errorPolicy.strategy).trim().toUpperCase();
      if (common.errorPolicy.fallbackNodeId) ep.fallbackNodeId = common.errorPolicy.fallbackNodeId.trim();
      if (common.errorPolicy.defaultOutput !== undefined) ep.defaultOutput = { ...common.errorPolicy.defaultOutput };
      if (common.errorPolicy.timeoutMs !== undefined) ep.timeoutMs = Math.trunc(common.errorPolicy.timeoutMs);
      if (Object.keys(ep).length) node.errorPolicy = ep;
    }
    this.nodes.push(node);
    return this;
  }

  private requireCurrentNode(): Record<string, unknown> {
    if (!this.nodes.length) {
      throw new Error('No current node. Call a node builder method first.');
    }
    return this.nodes[this.nodes.length - 1];
  }

  nodeName(name: string): this {
    const node = this.requireCurrentNode();
    if (name && name.trim()) node.name = name.trim();
    return this;
  }

  nodeDescription(description: string): this {
    const node = this.requireCurrentNode();
    if (description && description.trim()) node.description = description.trim();
    return this;
  }

  outputAlias(alias: string): this {
    const node = this.requireCurrentNode();
    if (alias && alias.trim()) {
      const cfg = (node.config as Record<string, unknown>) || {};
      cfg.outputAlias = alias.trim();
      node.config = cfg;
    }
    return this;
  }

  config(key: string, value: unknown): this {
    if (!key || !key.trim()) throw new Error('config key is required');
    const node = this.requireCurrentNode();
    const cfg = (node.config as Record<string, unknown>) || {};
    cfg[key.trim()] = value;
    node.config = cfg;
    return this;
  }

  retry(maxAttempts = 2, backoffMs = 500): this {
    const node = this.requireCurrentNode();
    node.retry = {
      enabled: true,
      maxAttempts: Math.trunc(maxAttempts),
      backoffMs: Math.trunc(backoffMs),
    };
    return this;
  }

  timeoutMs(timeoutMs: number): this {
    const node = this.requireCurrentNode();
    const policy: Record<string, unknown> = { ...((node.errorPolicy as Record<string, unknown>) || {}) };
    policy.timeoutMs = Math.trunc(timeoutMs);
    node.errorPolicy = policy;
    return this;
  }

  errorPolicy(strategy: string, fallbackNodeId?: string, defaultOutput?: Record<string, unknown>): this {
    if (!strategy || !strategy.trim()) throw new Error('errorPolicy strategy is required');
    const node = this.requireCurrentNode();
    const policy: Record<string, unknown> = { ...((node.errorPolicy as Record<string, unknown>) || {}) };
    policy.strategy = strategy.trim().toUpperCase();
    if (fallbackNodeId && fallbackNodeId.trim()) policy.fallbackNodeId = fallbackNodeId.trim();
    if (defaultOutput !== undefined) policy.defaultOutput = { ...defaultOutput };
    node.errorPolicy = policy;
    return this;
  }

  errorContinue(defaultOutput: Record<string, unknown> = {}): this {
    return this.errorPolicy('CONTINUE', undefined, defaultOutput);
  }

  errorFallback(fallbackNodeId: string): this {
    if (!fallbackNodeId || !fallbackNodeId.trim()) throw new Error('fallbackNodeId is required');
    return this.errorPolicy('FALLBACK', fallbackNodeId.trim());
  }

  fileInput(
    id: string,
    sourceExpression = 'params.file',
    options: GraphFileInputOptions = {},
  ): this {
    const cfg: Record<string, unknown> = {
      sourceExpression: options.sourceExpression || sourceExpression || 'params.file',
    };
    for (const [k, v] of Object.entries(options)) {
      if (!COMMON_NODE_OPTION_KEYS.has(k) && k !== 'sourceExpression' && v !== undefined) {
        cfg[k] = v;
      }
    }
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'FILE_INPUT', cfg, options.name, undefined, options);
  }

  fileOutput(
    id: string,
    fileName = 'report.txt',
    sourceExpression = 'lastOutput',
    options: GraphFileOutputOptions = {},
  ): this {
    const cfg: Record<string, unknown> = {
      fileName: options.fileName || fileName || 'report.txt',
      sourceExpression: options.sourceExpression || sourceExpression || 'lastOutput',
    };
    for (const [k, v] of Object.entries(options)) {
      if (!COMMON_NODE_OPTION_KEYS.has(k) && k !== 'fileName' && k !== 'sourceExpression' && v !== undefined) {
        cfg[k] = v;
      }
    }
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'FILE_OUTPUT', cfg, options.name, undefined, options);
  }

  userInput(
    id: string,
    fields: Array<Record<string, unknown>> = [],
    options: GraphUserInputOptions = {},
  ): this {
    const cfg: Record<string, unknown> = {
      outputAlias: options.outputAlias || 'params',
      fields: [...fields],
    };
    return this.addNode(id, 'USER_INPUT', cfg, options.name, undefined, options);
  }

  llm(id: string, userPrompt = '{{ input }}', options: GraphLlmOptions = {}): this {
    const cfg: Record<string, unknown> = { userPrompt };
    if (options.systemPrompt) cfg.systemPrompt = options.systemPrompt;
    if (options.modelInstanceId) cfg.modelInstanceId = options.modelInstanceId;
    if (options.visionInputs?.length) {
      cfg.visionEnabled = true;
      cfg.visionInputs = [...options.visionInputs];
    }
    if (options.outputSchema?.length) {
      cfg.outputFormat = 'json';
      cfg.structuredOutput = true;
      cfg.strictJsonSchema = Boolean(options.strictJsonSchema);
      cfg.outputSchema = [...options.outputSchema];
    } else if (options.structuredOutput !== undefined) {
      cfg.structuredOutput = options.structuredOutput;
      if (options.structuredOutput) cfg.outputFormat = 'json';
      if (options.strictJsonSchema !== undefined) cfg.strictJsonSchema = options.strictJsonSchema;
    }
    if (options.schemaRepairRetries !== undefined) {
      cfg.schemaRepairRetries = Math.max(0, Math.min(2, Math.trunc(options.schemaRepairRetries)));
    }
    if (options.streamReasoning !== undefined) {
      cfg.streamReasoning = Boolean(options.streamReasoning);
    }
    if (options.memoryEnabled !== undefined) {
      cfg.memoryEnabled = Boolean(options.memoryEnabled);
      if (options.memoryEnabled && options.memoryWindowSize !== undefined) {
        cfg.memoryWindowSize = Math.max(1, Math.min(20, Math.round(options.memoryWindowSize)));
      }
    } else if (options.memoryWindowSize !== undefined) {
      cfg.memoryWindowSize = Math.max(1, Math.min(20, Math.round(options.memoryWindowSize)));
    }
    if (options.promptTemplateMode) {
      cfg.promptTemplateMode = options.promptTemplateMode.trim().toLowerCase() === 'simple' ? 'simple' : 'messages';
    }
    if (options.messages?.length) {
      cfg.messages = options.messages.map((m) => ({ ...m }));
      if (!cfg.promptTemplateMode) cfg.promptTemplateMode = 'messages';
    }
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    if (options.contextVariables?.length) cfg.contextVariables = [...options.contextVariables];
    if (options.agentTools?.length) {
      cfg.agentTools = [...options.agentTools];
      if (options.maxToolIterations !== undefined) cfg.maxToolIterations = options.maxToolIterations;
    }
    if (options.modelParams && Object.keys(options.modelParams).length) {
      cfg.modelParams = { ...options.modelParams };
    }
    return this.addNode(id, 'LLM', cfg, options.name, undefined, options);
  }

  retrieve(
    id: string,
    knowledgeBaseCodes: string | string[],
    query = '{{ input }}',
    optionsOrTopK: GraphRetrieveOptions | number = {},
    name?: string,
  ): this {
    const opts: GraphRetrieveOptions =
      typeof optionsOrTopK === 'number' ? { topK: optionsOrTopK, name } : optionsOrTopK || {};
    const codes = Array.isArray(knowledgeBaseCodes)
      ? knowledgeBaseCodes.map((c) => String(c).trim()).filter(Boolean)
      : knowledgeBaseCodes && String(knowledgeBaseCodes).trim()
        ? [String(knowledgeBaseCodes).trim()]
        : opts.knowledgeBaseCodes?.map((c) => String(c).trim()).filter(Boolean) || [];
    const cfg: Record<string, unknown> = { knowledgeBaseCodes: codes, query };
    if (opts.topK !== undefined) cfg.topK = opts.topK;
    if (opts.similarityThreshold !== undefined) cfg.similarityThreshold = opts.similarityThreshold;
    if (opts.searchMode) cfg.searchMode = opts.searchMode;
    if (opts.rerankEnabled !== undefined) cfg.rerankEnabled = opts.rerankEnabled;
    if (opts.evidencePolicy) cfg.evidencePolicy = opts.evidencePolicy.toUpperCase();
    if (opts.metadataFilters?.length) {
      cfg.metadataFilters = [...opts.metadataFilters];
      if (opts.metadataFilterLogic) cfg.metadataFilterLogic = opts.metadataFilterLogic.toUpperCase();
    } else if (opts.metadataFilterLogic) {
      cfg.metadataFilterLogic = opts.metadataFilterLogic.toUpperCase();
    }
    if (opts.contextWindowChunks !== undefined) {
      if (opts.contextWindowChunks < 0 || opts.contextWindowChunks > 3) {
        throw new Error('contextWindowChunks must be between 0 and 3');
      }
      cfg.contextWindowChunks = Math.round(opts.contextWindowChunks);
    }
    if (opts.queryRewriteEnabled !== undefined) {
      cfg.queryRewriteEnabled = Boolean(opts.queryRewriteEnabled);
    }
    if (opts.maxRewriteQueries !== undefined) {
      if (opts.maxRewriteQueries < 1 || opts.maxRewriteQueries > 4) {
        throw new Error('maxRewriteQueries must be between 1 and 4');
      }
      cfg.maxRewriteQueries = Math.round(opts.maxRewriteQueries);
    }
    if (opts.queryRewriteModelInstanceId?.trim()) {
      cfg.queryRewriteModelInstanceId = opts.queryRewriteModelInstanceId.trim();
    }
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'KNOWLEDGE_RETRIEVAL', cfg, opts.name ?? name, undefined, opts);
  }

  knowledgeWrite(
    id: string,
    knowledgeBaseCode: string,
    titleExpression = '工作流写入',
    contentExpression = 'lastOutput',
    options: GraphKnowledgeWriteOptions = {},
  ): this {
    const cfg: Record<string, unknown> = {
      knowledgeBaseCode,
      titleExpression,
      contentExpression,
      mode: options.mode || 'draft',
    };
    if (options.tags?.length) cfg.tags = [...options.tags];
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'KNOWLEDGE_WRITE', cfg, options.name, undefined, options);
  }

  tool(
    id: string,
    capabilityName: string,
    inputMapping: Record<string, unknown> = {},
    optionsOrName?: GraphToolOptions | string,
  ): this {
    const opts: GraphToolOptions = typeof optionsOrName === 'string' ? { name: optionsOrName } : optionsOrName || {};
    const resolvedMap = Object.keys(inputMapping).length ? inputMapping : opts.arguments || {};
    const cfg: Record<string, unknown> = { inputMapping: { ...resolvedMap } };
    const cap = capabilityName.trim();
    const ref: Record<string, unknown> = { kind: 'TOOL' };
    if (cap.includes('.') || cap.includes(':')) {
      ref.qualifiedName = cap;
      ref.name = cap.split('.').pop() || cap;
      cfg.qualifiedName = cap;
    } else {
      ref.name = cap;
    }
    if (opts.credentialRef) cfg.credentialRef = opts.credentialRef;
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'TOOL', cfg, opts.name, ref, opts);
  }

  httpRequest(id: string, method: string, url: string, options?: GraphHttpRequestOptions): this;
  httpRequest(
    id: string,
    method: string,
    url: string,
    headers?: Record<string, string>,
    body?: unknown,
    name?: string,
  ): this;
  httpRequest(
    id: string,
    method: string,
    url: string,
    optionsOrHeaders?: GraphHttpRequestOptions | Record<string, string>,
    body?: unknown,
    name?: string,
  ): this {
    const cfg: Record<string, unknown> = { method: method.toUpperCase(), url };
    const isOptionsObj =
      optionsOrHeaders !== undefined &&
      body === undefined &&
      name === undefined &&
      Object.keys(optionsOrHeaders).some((k) => HTTP_OPTION_KEYS.has(k));

    if (isOptionsObj) {
      const opts = optionsOrHeaders as GraphHttpRequestOptions;
      if (opts.queryParams && Object.keys(opts.queryParams).length) cfg.queryParams = { ...opts.queryParams };
      if (opts.headers && Object.keys(opts.headers).length) cfg.headers = { ...opts.headers };
      if (opts.bodyType) cfg.bodyType = opts.bodyType.toLowerCase();
      else if (opts.body !== undefined) cfg.bodyType = 'json';
      if (opts.body !== undefined) cfg.body = opts.body;
      if (opts.timeoutMs !== undefined) cfg.timeoutMs = opts.timeoutMs;
      if (opts.credentialRef) cfg.credentialRef = opts.credentialRef;
      if (opts.retryAllowNonIdempotent !== undefined) cfg.retryAllowNonIdempotent = opts.retryAllowNonIdempotent;
      if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
      return this.addNode(id, 'HTTP_REQUEST', cfg, opts.name, undefined, opts);
    }

    const legacyHeaders = optionsOrHeaders as Record<string, string> | undefined;
    if (legacyHeaders && Object.keys(legacyHeaders).length) cfg.headers = { ...legacyHeaders };
    if (body !== undefined) {
      cfg.bodyType = 'json';
      cfg.body = body;
    }
    return this.addNode(id, 'HTTP_REQUEST', cfg, name);
  }

  mcpCall(
    id: string,
    serverUrl: string,
    toolName: string,
    inputMapping: Record<string, unknown> = {},
    options: GraphMcpCallOptions = {},
  ): this {
    const resolvedMap = Object.keys(inputMapping).length ? inputMapping : options.arguments || {};
    const cfg: Record<string, unknown> = {
      serverUrl,
      toolName,
      inputMapping: { ...resolvedMap },
    };
    if (options.serverRef) cfg.serverRef = options.serverRef;
    if (options.headers && Object.keys(options.headers).length) cfg.headers = { ...options.headers };
    if (options.timeoutMs !== undefined) cfg.timeoutMs = options.timeoutMs;
    if (options.credentialRef) cfg.credentialRef = options.credentialRef;
    if (options.retryAllowNonIdempotent !== undefined) cfg.retryAllowNonIdempotent = options.retryAllowNonIdempotent;
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'MCP_CALL', cfg, options.name, undefined, options);
  }

  documentExtract(
    id: string,
    sourceExpression: string,
    format: 'text' | 'markdown' | 'json' | string = 'text',
    fields?: Array<Record<string, unknown>>,
    optionsOrName?: GraphDocumentExtractOptions | string,
  ): this {
    const opts: GraphDocumentExtractOptions =
      typeof optionsOrName === 'string' ? { name: optionsOrName } : optionsOrName || {};
    const cfg: Record<string, unknown> = { sourceExpression, format };
    if (fields?.length) cfg.fields = [...fields];
    if (opts.maxChars !== undefined) cfg.maxChars = opts.maxChars;
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'DOCUMENT_EXTRACT', cfg, opts.name, undefined, opts);
  }

  parameterExtract(
    id: string,
    fields: Array<Record<string, unknown>> = [],
    options: GraphParameterExtractOptions = {},
  ): this {
    const cfg: Record<string, unknown> = {
      extractMode: (options.extractMode || 'expression').toLowerCase(),
      inputExpression: options.inputExpression || 'input',
      fields: [...fields],
    };
    if (options.modelInstanceId) cfg.modelInstanceId = options.modelInstanceId;
    if (options.systemPrompt) cfg.systemPrompt = options.systemPrompt;
    if (options.userPrompt) cfg.userPrompt = options.userPrompt;
    if (options.modelParams && Object.keys(options.modelParams).length) {
      cfg.modelParams = { ...options.modelParams };
    }
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'PARAMETER_EXTRACT', cfg, options.name, undefined, options);
  }

  intentClassifier(
    id: string,
    classes: Array<Record<string, unknown>> = [],
    options: GraphIntentClassifierOptions = {},
  ): this {
    const cfg: Record<string, unknown> = {
      strategy: (options.strategy || 'KEYWORD').toUpperCase(),
      inputExpression: options.inputExpression || 'input',
      classes: [...classes],
      defaultRoute: options.defaultRoute || 'else',
    };
    if (options.modelInstanceId) cfg.modelInstanceId = options.modelInstanceId;
    if (options.confidenceThreshold !== undefined) cfg.confidenceThreshold = options.confidenceThreshold;
    if (options.llmPrompt) cfg.llmPrompt = options.llmPrompt;
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'INTENT_CLASSIFIER', cfg, options.name, undefined, options);
  }

  ifElse(
    id: string,
    conditionGroups: Array<Record<string, unknown>>,
    defaultRoute = 'else',
    optionsOrName?: GraphCommonNodeOptions | string,
  ): this {
    const opts = normalizeCommonOptions(optionsOrName);
    const cfg: Record<string, unknown> = {
      conditionGroups: normalizeConditionGroups(conditionGroups),
      defaultRoute,
    };
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'IF_ELSE', cfg, opts.name, undefined, opts);
  }

  variableAssign(
    id: string,
    assignments?: Record<string, unknown>,
    operations?: Array<Record<string, unknown>>,
    optionsOrName?: GraphCommonNodeOptions | string,
  ): this {
    const opts = normalizeCommonOptions(optionsOrName);
    const cfg: Record<string, unknown> = {};
    if (assignments && Object.keys(assignments).length) cfg.assignments = { ...assignments };
    if (operations?.length) cfg.operations = [...operations];
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'VARIABLE_ASSIGN', cfg, opts.name, undefined, opts);
  }

  variableAggregator(
    id: string,
    items: Array<Record<string, unknown>> = [],
    options: GraphVariableAggregatorOptions = {},
  ): this {
    const mode = (options.aggregateMode || options.mode || 'object').toLowerCase();
    const cfg: Record<string, unknown> = {
      aggregateMode: mode,
      items: [...items],
    };
    if (options.template) cfg.template = options.template;
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'VARIABLE_AGGREGATOR', cfg, options.name, undefined, options);
  }

  template(id: string, template: string, optionsOrName?: GraphCommonNodeOptions | string): this {
    const opts = normalizeCommonOptions(optionsOrName);
    const cfg: Record<string, unknown> = { template };
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'TEMPLATE', cfg, opts.name, undefined, opts);
  }

  code(
    id: string,
    code = '',
    language = 'javascript',
    optionsOrInputVariables?: GraphCodeOptions | string[],
    name?: string,
  ): this {
    let normLang = (language || 'javascript').trim().toLowerCase();
    if (normLang === 'python3' || normLang === 'py') normLang = 'python';
    else if (normLang === 'js') normLang = 'javascript';

    const cfg: Record<string, unknown> = { language: normLang };
    if (code || normLang !== 'expression') {
      cfg.code = code;
    }
    if (Array.isArray(optionsOrInputVariables)) {
      const mapped: Record<string, string> = {};
      for (const v of optionsOrInputVariables) {
        if (v) mapped[v] = v;
      }
      if (Object.keys(mapped).length) cfg.inputs = mapped;
      return this.addNode(id, 'CODE', cfg, name);
    }
    const opts = optionsOrInputVariables || {};
    if (opts.inputs && Object.keys(opts.inputs).length) cfg.inputs = { ...opts.inputs };
    if (opts.outputs && Object.keys(opts.outputs).length) cfg.outputs = { ...opts.outputs };
    if (opts.timeoutMs !== undefined) cfg.timeoutMs = opts.timeoutMs;
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'CODE', cfg, opts.name ?? name, undefined, opts);
  }

  listOperator(
    id: string,
    source = 'lastOutput',
    operations: Array<Record<string, unknown>> = [],
    optionsOrName?: GraphCommonNodeOptions | string,
  ): this {
    const opts = normalizeCommonOptions(optionsOrName);
    const cfg: Record<string, unknown> = {
      source,
      operations: [...operations],
    };
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'LIST_OPERATOR', cfg, opts.name, undefined, opts);
  }

  loop(id: string, options: GraphLoopOptions): this {
    const normMode = String(options.mode || 'FOREACH').trim().toUpperCase() === 'WHILE' ? 'WHILE' : 'FOREACH';
    const bodyEntry = options.bodyEntry || '';
    const bodyExit = options.bodyExit || bodyEntry;
    const bodyNodeIds: string[] = [];
    for (const candidate of [bodyEntry, ...(options.bodyNodeIds || []), bodyExit]) {
      if (candidate && !bodyNodeIds.includes(candidate)) bodyNodeIds.push(candidate);
    }
    const cfg: Record<string, unknown> = {
      mode: normMode,
      itemAlias: options.itemAlias || 'item',
      indexAlias: options.indexAlias || 'index',
      outputAlias: options.outputAlias || `${id}_results`,
      bodyOutput: options.bodyOutput || 'lastOutput',
      bodyEntry,
      bodyExit,
      bodyNodeIds,
      maxIterations: options.maxIterations ?? (normMode === 'WHILE' ? 10 : 100),
    };
    if (normMode === 'FOREACH') {
      if (options.collection !== undefined) cfg.collection = options.collection;
      cfg.parallelism = options.parallelism ?? 1;
      cfg.errorMode = (options.errorMode || 'TERMINATE').toUpperCase();
    } else {
      cfg.breakLogic = (options.breakLogic || 'AND').toUpperCase();
      cfg.breakConditions = options.breakConditions ? [...options.breakConditions] : [];
      if (options.loopVariables !== undefined) {
        if (Array.isArray(options.loopVariables)) {
          cfg.loopVariables = [...options.loopVariables];
        } else {
          cfg.loopVariables = Object.entries(options.loopVariables).map(([k, v]) => ({ name: k, value: v }));
        }
      }
    }
    return this.addNode(id, 'LOOP', cfg, options.name, undefined, options);
  }

  loopForeach(
    id: string,
    collection: string,
    bodyEntry: string,
    bodyExit?: string,
    bodyNodeIds?: string[],
    options: Omit<GraphLoopOptions, 'mode' | 'collection' | 'bodyEntry' | 'bodyExit' | 'bodyNodeIds'> = {},
  ): this {
    return this.loop(id, {
      ...options,
      mode: 'FOREACH',
      collection,
      bodyEntry,
      bodyExit: bodyExit || bodyEntry,
      bodyNodeIds,
    });
  }

  loopWhile(
    id: string,
    bodyEntry: string,
    bodyExit?: string,
    bodyNodeIds?: string[],
    options: Omit<GraphLoopOptions, 'mode' | 'bodyEntry' | 'bodyExit' | 'bodyNodeIds'> = {},
  ): this {
    return this.loop(id, {
      ...options,
      mode: 'WHILE',
      bodyEntry,
      bodyExit: bodyExit || bodyEntry,
      bodyNodeIds,
    });
  }

  parallel(id: string, options: GraphParallelOptions = {}): this {
    const cfg: Record<string, unknown> = {
      maxConcurrency: options.maxConcurrency ?? 4,
      failureMode: (options.failureMode || 'FAIL_FAST').toUpperCase(),
    };
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'PARALLEL', cfg, options.name, undefined, options);
  }

  dynamicParallel(id: string, itemsExpression: string, options: GraphDynamicParallelOptions = {}): this {
    const cfg: Record<string, unknown> = {
      mode: 'DYNAMIC_MAP',
      itemsExpression,
      itemAlias: options.itemAlias || 'item',
      indexAlias: options.indexAlias || 'index',
      maxItems: Math.max(1, Math.min(64, Math.trunc(options.maxItems ?? 32))),
      maxConcurrency: Math.max(1, Math.min(8, Math.trunc(options.maxConcurrency ?? 4))),
      failureMode: (options.failureMode || 'FAIL_FAST').toUpperCase(),
    };
    if (options.joinNodeId) cfg.joinNodeId = options.joinNodeId;
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'PARALLEL', cfg, options.name, undefined, options);
  }

  stateReducer(fieldName: string, reducer: string): this {
    if (!fieldName || !fieldName.trim()) throw new Error('fieldName is required');
    if (!reducer || !reducer.trim()) throw new Error('reducer is required');
    this.stateReducers[fieldName.trim()] = reducer.trim().toLowerCase();
    return this;
  }

  subWorkflow(
    id: string,
    targetWorkflowId: string,
    inputs: Record<string, unknown> = {},
    optionsOrName?: GraphSubWorkflowOptions | string,
  ): this {
    const opts: GraphSubWorkflowOptions =
      typeof optionsOrName === 'string' ? { name: optionsOrName } : optionsOrName || {};
    const cfg: Record<string, unknown> = { workflowId: targetWorkflowId, inputs: { ...inputs } };
    if (opts.versionId !== undefined) cfg.versionId = opts.versionId;
    if (opts.allowPause) cfg.allowPause = true;
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'SUB_WORKFLOW', cfg, opts.name, undefined, opts);
  }

  humanApproval(
    id: string,
    title: string,
    prompt: string,
    optionsOrAssignees?: GraphHumanApprovalOptions | string[],
    name?: string,
  ): this {
    const opts: GraphHumanApprovalOptions = Array.isArray(optionsOrAssignees)
      ? { approverMode: 'ASSIGNED', approverUsers: optionsOrAssignees, name }
      : optionsOrAssignees || {};
    const users = opts.approverUsers ? [...opts.approverUsers] : [];
    const roles = opts.approverRoles ? [...opts.approverRoles] : [];
    const resolvedMode = opts.approverMode
      ? opts.approverMode.toUpperCase()
      : users.length || roles.length
        ? 'ASSIGNED'
        : undefined;
    const cfg: Record<string, unknown> = { title, prompt };
    if (resolvedMode) cfg.approverMode = resolvedMode;
    if (users.length) cfg.approverUsers = users;
    if (roles.length) cfg.approverRoles = roles;
    if (opts.allowRunnerApprove !== undefined) cfg.allowRunnerApprove = opts.allowRunnerApprove;
    if (opts.timeoutSeconds !== undefined) cfg.timeoutSeconds = opts.timeoutSeconds;
    if (opts.onTimeout) cfg.onTimeout = opts.onTimeout;
    if (opts.defaultRoute && opts.defaultRoute.trim()) cfg.defaultRoute = opts.defaultRoute.trim();
    if (opts.notifyWebhookFormat) cfg.notifyWebhookFormat = opts.notifyWebhookFormat.toLowerCase();
    if (opts.notifyWebhookUrl) cfg.notifyWebhookUrl = opts.notifyWebhookUrl;
    if (opts.notifyWebhookSecret) cfg.notifyWebhookSecret = opts.notifyWebhookSecret;
    if (opts.outputAlias) cfg.outputAlias = opts.outputAlias;
    return this.addNode(id, 'HUMAN_APPROVAL', cfg, opts.name ?? name, undefined, opts);
  }

  interaction(
    id: string,
    interactionType = 'PRESENT_OUTPUT',
    title?: string,
    options: GraphInteractionOptions = {},
  ): this {
    const cfg: Record<string, unknown> = { interactionType: interactionType.toUpperCase() };
    if (title) cfg.title = title;
    if (options.message) cfg.message = options.message;
    if (options.component) cfg.component = options.component;
    if (options.fields?.length) cfg.fields = [...options.fields];
    if (options.options?.length) cfg.options = [...options.options];
    if (options.actions?.length) cfg.actions = [...options.actions];
    if (options.protectedAction) cfg.protectedAction = options.protectedAction;
    if (options.dataExpression) cfg.dataExpression = options.dataExpression;
    if (options.binding && Object.keys(options.binding).length) {
      cfg.binding = { ...options.binding };
    }
    if (options.dataSources && Object.keys(options.dataSources).length) {
      cfg.dataSources = { ...options.dataSources };
    }
    if (options.renderSchema && Object.keys(options.renderSchema).length) {
      cfg.renderSchema = { ...options.renderSchema };
    }
    if (options.blocking !== undefined) cfg.behavior = { blocking: options.blocking };
    if (options.presentationMode) cfg.presentation = { mode: options.presentationMode };
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'INTERACTION', cfg, options.name, undefined, options);
  }

  reviewEdit(
    id: string,
    title: string,
    dataExpression?: string,
    options: GraphInteractionOptions = {},
  ): this {
    return this.interaction(id, 'REVIEW_EDIT', title, {
      ...options,
      ...(dataExpression ? { dataExpression } : {}),
    });
  }

  pageAction(id: string, actionKey: string, options: GraphPageActionOptions = {}): this {
    const cfg: Record<string, unknown> = { actionKey };
    if (options.pageKey) cfg.pageKey = options.pageKey;
    if (options.projectCode) cfg.projectCode = options.projectCode;
    if (options.routePattern) cfg.routePattern = options.routePattern;
    if (options.title) cfg.title = options.title;
    if (options.confirm !== undefined) cfg.confirm = options.confirm;
    if (options.args && Object.keys(options.args).length) cfg.args = { ...options.args };
    if (options.outputAlias) cfg.outputAlias = options.outputAlias;
    return this.addNode(id, 'PAGE_ACTION', cfg, options.name, undefined, options);
  }

  answer(
    id: string,
    template = '{{ lastOutput }}',
    continueAfterAnswerOrOptions: boolean | GraphAnswerOptions = false,
    directAnswerOrName?: boolean | string,
    name?: string,
  ): this {
    const cfg: Record<string, unknown> = { template };
    if (typeof continueAfterAnswerOrOptions === 'object' && continueAfterAnswerOrOptions !== null) {
      if (continueAfterAnswerOrOptions.continueAfterAnswer) cfg.continueAfterAnswer = true;
      if (continueAfterAnswerOrOptions.directAnswer) cfg.directAnswer = true;
      if (continueAfterAnswerOrOptions.outputAlias) cfg.outputAlias = continueAfterAnswerOrOptions.outputAlias;
      return this.addNode(id, 'ANSWER', cfg, continueAfterAnswerOrOptions.name, undefined, continueAfterAnswerOrOptions);
    }
    if (continueAfterAnswerOrOptions) cfg.continueAfterAnswer = true;
    if (typeof directAnswerOrName === 'boolean' && directAnswerOrName) {
      cfg.directAnswer = true;
    }
    const resolvedName = typeof directAnswerOrName === 'string' ? directAnswerOrName : name;
    return this.addNode(id, 'ANSWER', cfg, resolvedName);
  }

  edge(
    from: string,
    to: string,
    condition = 'always',
    priority?: number,
    options?: { allowLoop?: boolean; maxTraversals?: number },
  ): this {
    const item: Record<string, unknown> = { from, to, condition };
    if (priority !== undefined) item.priority = priority;
    if (condition.startsWith('route:')) {
      item.sourceHandle = condition.slice(6);
    }
    if (options?.allowLoop) {
      item.allowLoop = true;
      if (options.maxTraversals !== undefined) {
        item.maxTraversals = Math.max(1, Math.min(32, Math.trunc(options.maxTraversals)));
      }
    }
    this.edges.push(item);
    return this;
  }

  cyclicEdge(from: string, to: string, condition = 'always', maxTraversals = 5): this {
    return this.edge(from, to, condition, undefined, { allowLoop: true, maxTraversals });
  }

  loopEdge(from: string, to: string, condition = 'always', maxTraversals = 5): this {
    return this.cyclicEdge(from, to, condition, maxTraversals);
  }

  onRoute(from: string, route: string, to: string): this {
    return this.edge(from, to, `route:${route}`);
  }

  private inferExitNodeIds(): string[] {
    if (this.exitNodeIds.length) return [...this.exitNodeIds];
    if (!this.nodes.length) return [];
    const loopBodies = new Set<string>();
    for (const n of this.nodes) {
      if (n.type === 'LOOP') {
        const cfg = (n.config as Record<string, unknown>) || {};
        if (Array.isArray(cfg.bodyNodeIds)) {
          for (const bid of cfg.bodyNodeIds) {
            if (bid) loopBodies.add(String(bid));
          }
        }
      }
    }
    for (let i = this.nodes.length - 1; i >= 0; i--) {
      const nid = String(this.nodes[i].id);
      if (!loopBodies.has(nid)) return [nid];
    }
    return [String(this.nodes[this.nodes.length - 1].id)];
  }

  toJSON(): Record<string, unknown> {
    const exits = this.inferExitNodeIds();
    const spec: Record<string, unknown> = {
      schemaVersion: 2,
      entryNodeId: this.entryNodeId || '',
      exitNodeIds: exits,
      nodes: [...this.nodes],
      edges: [...this.edges],
    };
    if (this.explicitInputSchema) {
      spec.inputSchema = { ...this.explicitInputSchema };
    } else if (this.inputFields.length) {
      const properties: Record<string, Record<string, unknown>> = {};
      const required: string[] = [];
      for (const f of this.inputFields) {
        const prop: Record<string, unknown> = { type: f.type };
        if (f.description) prop.description = f.description;
        if (f.defaultValue !== undefined) prop.default = f.defaultValue;
        properties[f.name] = prop;
        if (f.required) required.push(f.name);
      }
      const schemaObj: Record<string, unknown> = {
        type: 'object',
        properties,
      };
      if (required.length) schemaObj.required = required;
      spec.inputSchema = schemaObj;
    }
    if (Object.keys(this.envMap).length) spec.env = { ...this.envMap };
    if (this.conversationVariables.length) {
      spec.conversationVariables = this.conversationVariables.map((v) => ({ ...v }));
    }
    if (Object.keys(this.stateReducers).length) {
      spec.stateSchema = { reducers: { ...this.stateReducers } };
    }
    return spec;
  }

  toString(): string {
    return JSON.stringify(this.toJSON(), null, 2);
  }

  toDefinition(
    options: {
      visibility?: string;
      modelInstanceId?: string;
      systemPrompt?: string;
      metadata?: Record<string, unknown>;
    } = {},
  ): Record<string, unknown> {
    const def: Record<string, unknown> = {
      code: this.workflowCode,
      name: this.name || this.workflowCode,
      description: this.description || null,
      executionEngine: 'GRAPH_SPEC',
      visibility: (options.visibility || 'PROJECT').trim().toUpperCase(),
      graphSpec: this.toJSON(),
    };
    if (options.modelInstanceId) def.modelInstanceId = options.modelInstanceId;
    if (options.systemPrompt) def.systemPrompt = options.systemPrompt;
    if (options.metadata) def.metadata = { ...options.metadata };
    return def;
  }
}
