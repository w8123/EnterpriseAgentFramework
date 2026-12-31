import { invalidNodeField } from './graph-config';
import { extractHtmlText } from './html-text';
import { randomUUID } from 'node:crypto';
import vm from 'node:vm';
import { ReachGraph } from './workflow';
import { validateVariableAssign, variableTarget } from './variable-assign';

const MAX_STEPS = 256;
const WHILE_HARD_MAX_ITERATIONS = 50;
const ARITHMETIC_RE = /^\s*([A-Za-z0-9_.[\]-]+)\s*([+\-*/])\s*([A-Za-z0-9_.[\]-]+)\s*$/;
const INDEX_RE = /\[(\d+)]/g;

export const PLATFORM_ONLY_TYPES = new Set([
  'HUMAN_APPROVAL',
  'INTERACTION',
  'HTTP_REQUEST',
  'KNOWLEDGE_WRITE',
  'PAGE_ACTION',
  'MCP_CALL',
  'SUB_WORKFLOW',
]);

const NEGATIVE_ROUTES = new Set(['reject', 'rejected', 'deny', 'timeout', 'cancel']);
const PATH_LOCAL_KEYS = new Set([
  'lastOutput',
  'previousOutput',
  'route',
  'lastRoute',
  'input',
  'userInput',
  'message',
]);

export interface LocalToolCall {
  id: string;
  name: string;
  arguments?: Record<string, unknown>;
}

export interface LocalLlmTurn {
  content?: string;
  toolCalls?: LocalToolCall[];
}

export const LocalLlmTurns = {
  text(content: string): LocalLlmTurn {
    return { content, toolCalls: [] };
  },
  callTools(toolCalls: LocalToolCall[]): LocalLlmTurn {
    return { content: '', toolCalls: [...toolCalls] };
  },
};

export interface StepCheckpoint {
  checkpointId: string;
  stepIndex: number;
  nodeId: string;
  nodeType: string;
  phase: 'BEFORE' | 'AFTER';
  nextNodeId?: string;
  context: Record<string, unknown>;
}

export interface LocalRunOptions {
  interruptBefore?: string[];
  interruptAfter?: string[];
}

export interface SuspendedCheckpoint {
  spec: Record<string, unknown>;
  waitingNodeId: string;
  interactionId: string;
  context: Record<string, unknown>;
  visitedNodeIds: string[];
  progressEvents: Array<Record<string, unknown>>;
  breakpointPhase?: 'BEFORE' | 'AFTER';
  nextNodeId?: string;
  stepCheckpoints?: StepCheckpoint[];
}

export interface LocalGraphRunResult {
  runId: string;
  success: boolean;
  waiting: boolean;
  code: string;
  answer?: string;
  waitingNodeId?: string;
  interactionId?: string;
  uiRequest?: Record<string, unknown>;
  nodeOutputs: Record<string, unknown>;
  visitedNodeIds: string[];
  progressEvents: Array<Record<string, unknown>>;
  errorMessage?: string;
  checkpoint?: SuspendedCheckpoint;
  stepCheckpoints?: StepCheckpoint[];
}

export type ReadOnlyToolHandler = (args: Record<string, unknown>) => unknown | Promise<unknown>;
export type LlmBridge = (
  modelInstanceId: string | undefined,
  systemPrompt: string,
  userPrompt: string,
  context: Record<string, unknown>,
) => string | Promise<string>;
export type ToolAwareLlmBridge = (
  modelInstanceId: string | undefined,
  messages: Array<Record<string, unknown>>,
  allowedTools: string[],
  context: Record<string, unknown>,
) => LocalLlmTurn | string | Promise<LocalLlmTurn | string>;
export type KnowledgeBridge = (
  knowledgeBaseCode: string,
  query: string,
  topK: number,
  similarityThreshold: number | undefined,
) => unknown | Promise<unknown>;
export type MockHttpHandler = (
  method: string,
  url: string,
  headers: Record<string, string>,
  queryParams: Record<string, string>,
  body: unknown,
) => unknown | Promise<unknown>;
export type MockMcpHandler = (
  server: string,
  toolName: string,
  args: Record<string, unknown>,
) => unknown | Promise<unknown>;
export type MockSubWorkflowHandler = (
  workflowId: string,
  versionId: number | undefined,
  inputs: Record<string, unknown>,
) => unknown | Promise<unknown>;
export type CodeRunner = (
  language: string,
  code: string,
  inputs: Record<string, unknown>,
) => Record<string, unknown> | Promise<Record<string, unknown>>;

export interface LocalGraphRunnerOptions {
  readOnlyTools?: Record<string, ReadOnlyToolHandler>;
  llmBridge?: LlmBridge;
  toolAwareLlmBridge?: ToolAwareLlmBridge;
  knowledgeBridge?: KnowledgeBridge;
  mockHttp?: MockHttpHandler;
  mockMcp?: MockMcpHandler;
  subWorkflows?: Record<string, ReachGraph | Record<string, unknown>>;
  mockSubWorkflow?: MockSubWorkflowHandler;
  codeRunner?: CodeRunner;
  allowJavaScriptCode?: boolean;
  enableInteractiveTesting?: boolean;
}

interface SubpathResult {
  success: boolean;
  waiting: boolean;
  code: string;
  answer?: string;
  output?: unknown;
  waitingNodeId?: string;
  interactionId?: string;
  uiRequest?: Record<string, unknown>;
  errorMessage?: string;
  breakpointPhase?: 'BEFORE' | 'AFTER';
  nextNodeId?: string;
}

function deepClone<T>(val: T): T {
  if (val === undefined || val === null || typeof val !== 'object') return val;
  return structuredClone(val);
}

export class LocalGraphRunner {
  private readonly readOnlyTools: Record<string, ReadOnlyToolHandler>;
  private readonly llmBridge?: LlmBridge;
  private readonly toolAwareLlmBridge?: ToolAwareLlmBridge;
  private readonly knowledgeBridge?: KnowledgeBridge;
  private readonly mockHttp?: MockHttpHandler;
  private readonly mockMcp?: MockMcpHandler;
  private readonly subWorkflows: Record<string, Record<string, unknown>> = {};
  private readonly mockSubWorkflow?: MockSubWorkflowHandler;
  private readonly codeRunner?: CodeRunner;
  private readonly allowJavaScriptCode: boolean;
  private readonly enableInteractiveTesting: boolean;

  constructor(options: LocalGraphRunnerOptions = {}) {
    this.readOnlyTools = { ...(options.readOnlyTools || {}) };
    this.llmBridge = options.llmBridge;
    this.toolAwareLlmBridge = options.toolAwareLlmBridge;
    this.knowledgeBridge = options.knowledgeBridge;
    this.mockHttp = options.mockHttp;
    this.mockMcp = options.mockMcp;
    for (const [wfId, wfObj] of Object.entries(options.subWorkflows || {})) {
      this.subWorkflows[wfId] = wfObj instanceof ReachGraph ? wfObj.toJSON() : deepClone(wfObj);
    }
    this.mockSubWorkflow = options.mockSubWorkflow;
    this.codeRunner = options.codeRunner;
    this.allowJavaScriptCode = Boolean(options.allowJavaScriptCode);
    this.enableInteractiveTesting = Boolean(options.enableInteractiveTesting);
  }

  async run(
    graph: ReachGraph | Record<string, unknown>,
    params: Record<string, unknown> = {},
    options: LocalRunOptions = {},
  ): Promise<LocalGraphRunResult> {
    const runId = randomUUID();
    const spec = graph instanceof ReachGraph ? graph.toJSON() : deepClone(graph);
    const nodes = Array.isArray(spec?.nodes) ? (spec.nodes as Array<Record<string, unknown>>) : [];
    const entryId = text(spec?.entryNodeId);
    if (!nodes.length || !entryId) {
      return {
        runId,
        success: false,
        waiting: false,
        code: 'LOCAL_GRAPH_INVALID',
        nodeOutputs: {},
        visitedNodeIds: [],
        progressEvents: [],
        errorMessage: 'GraphSpec requires nodes and entryNodeId',
        stepCheckpoints: [],
      };
    }

    const invalid = validateNodeConfigs(runId, nodes);
    if (invalid) return invalid;
    const byId = new Map<string, Record<string, unknown>>();
    for (const n of nodes) {
      const id = text(n?.id);
      if (id) byId.set(id, n);
    }
    const exits = new Set<string>(
      Array.isArray(spec.exitNodeIds) ? spec.exitNodeIds.map((x) => text(x)).filter((x): x is string => Boolean(x)) : [],
    );

    const paramMap = deepClone(params || {});
    const conversation: Record<string, unknown> = {};
    if (Array.isArray(spec.conversationVariables)) {
      for (const cv of spec.conversationVariables as Array<Record<string, unknown>>) {
        const cvName = text(cv?.name);
        if (cvName && Object.prototype.hasOwnProperty.call(cv, 'defaultValue')) {
          conversation[cvName] = deepClone(cv.defaultValue);
        }
      }
    }
    if (isRecord(paramMap.conversation)) {
      Object.assign(conversation, deepClone(paramMap.conversation));
    }

    const context: Record<string, unknown> = {
      params: paramMap,
      var: {},
      conversation,
      nodeOutput: {},
    };
    if (isRecord(spec.env)) {
      context.env = deepClone(spec.env);
    }
    if (Object.prototype.hasOwnProperty.call(paramMap, 'input')) {
      context.input = paramMap.input;
    } else if (Object.prototype.hasOwnProperty.call(paramMap, 'message')) {
      context.input = paramMap.message;
    }

    const visited: string[] = [];
    const progressEvents: Array<Record<string, unknown>> = [];
    const stepCheckpoints: StepCheckpoint[] = [];
    const res = await this.executeSubpath(
      spec,
      byId,
      exits,
      undefined,
      entryId,
      exits,
      undefined,
      context,
      visited,
      progressEvents,
      stepCheckpoints,
      new Set(options.interruptBefore || []),
      new Set(options.interruptAfter || []),
    );
    return this.finalizeResult(runId, spec, res, context, visited, progressEvents, stepCheckpoints);
  }

  async resume(
    waitingResult: LocalGraphRunResult,
    action = 'submit',
    values: Record<string, unknown> = {},
    options: LocalRunOptions = {},
  ): Promise<LocalGraphRunResult> {
    if (!waitingResult.waiting || !waitingResult.checkpoint) {
      throw new Error('LocalGraphRunResult is not in waiting state');
    }
    const cp = waitingResult.checkpoint;
    const spec = deepClone(cp.spec);
    const invalid = validateNodeConfigs(waitingResult.runId, spec.nodes);
    if (invalid) return invalid;
    const byId = new Map<string, Record<string, unknown>>();
    for (const n of (spec.nodes as Array<Record<string, unknown>>) || []) {
      const id = text(n?.id);
      if (id) byId.set(id, n);
    }
    const exits = new Set<string>(
      Array.isArray(spec.exitNodeIds) ? spec.exitNodeIds.map((x) => text(x)).filter((x): x is string => Boolean(x)) : [],
    );
    const context = deepClone(cp.context);
    if (cp.breakpointPhase && values && Object.keys(values).length) {
      for (const [k, v] of Object.entries(values)) {
        if (k.trim()) writeTargetVar(context, k.trim(), v);
      }
    }
    let startNode: string | undefined;
    if (cp.breakpointPhase === 'BEFORE') {
      context.__localSkipBreakpointBefore = cp.waitingNodeId;
      startNode = cp.waitingNodeId;
    } else if (cp.breakpointPhase === 'AFTER') {
      startNode = cp.nextNodeId;
    } else {
      context.__localResume = {
        nodeId: cp.waitingNodeId,
        interactionId: cp.interactionId,
        action: firstText(action, 'submit'),
        values: deepClone(values || {}),
      };
      startNode = cp.waitingNodeId;
    }
    const visited = [...cp.visitedNodeIds];
    const progressEvents = deepClone(cp.progressEvents);
    const stepCheckpoints = deepClone(cp.stepCheckpoints || []);
    const res: SubpathResult = startNode
      ? await this.executeSubpath(
          spec,
          byId,
          exits,
          undefined,
          startNode,
          exits,
          undefined,
          context,
          visited,
          progressEvents,
          stepCheckpoints,
          new Set(options.interruptBefore || []),
          new Set(options.interruptAfter || []),
        )
      : {
          success: true,
          waiting: false,
          code: 'LOCAL_GRAPH_EXECUTED',
          answer: firstText(context.lastOutput, ''),
          output: context.lastOutput,
        };
    return this.finalizeResult(waitingResult.runId, spec, res, context, visited, progressEvents, stepCheckpoints);
  }

  async forkAndReplay(
    graph: ReachGraph | Record<string, unknown>,
    checkpoint: StepCheckpoint,
    patchVars: Record<string, unknown> = {},
    options: LocalRunOptions & { overrideStartNodeId?: string } = {},
  ): Promise<LocalGraphRunResult> {
    const runId = randomUUID();
    const spec = graph instanceof ReachGraph ? graph.toJSON() : deepClone(graph);
    const invalid = validateNodeConfigs(runId, spec.nodes);
    if (invalid) return invalid;
    const byId = new Map<string, Record<string, unknown>>();
    for (const n of (spec.nodes as Array<Record<string, unknown>>) || []) {
      const id = text(n?.id);
      if (id) byId.set(id, n);
    }
    const exits = new Set<string>(
      Array.isArray(spec.exitNodeIds) ? spec.exitNodeIds.map((x) => text(x)).filter((x): x is string => Boolean(x)) : [],
    );
    const context = deepClone(checkpoint.context);
    for (const [k, v] of Object.entries(patchVars || {})) {
      if (k.trim()) writeTargetVar(context, k.trim(), v);
    }
    const startNode =
      options.overrideStartNodeId?.trim() ||
      (checkpoint.phase === 'BEFORE' ? checkpoint.nodeId : checkpoint.nextNodeId);
    if (checkpoint.phase === 'BEFORE' && startNode === checkpoint.nodeId) {
      context.__localSkipBreakpointBefore = startNode;
    }
    const visited: string[] = [];
    const progressEvents: Array<Record<string, unknown>> = [];
    const stepCheckpoints: StepCheckpoint[] = [];
    const res: SubpathResult = startNode
      ? await this.executeSubpath(
          spec,
          byId,
          exits,
          undefined,
          startNode,
          exits,
          undefined,
          context,
          visited,
          progressEvents,
          stepCheckpoints,
          new Set(options.interruptBefore || []),
          new Set(options.interruptAfter || []),
        )
      : {
          success: true,
          waiting: false,
          code: 'LOCAL_GRAPH_EXECUTED',
          answer: firstText(context.lastOutput, ''),
          output: context.lastOutput,
        };
    return this.finalizeResult(runId, spec, res, context, visited, progressEvents, stepCheckpoints);
  }

  private finalizeResult(
    runId: string,
    spec: Record<string, unknown>,
    res: SubpathResult,
    context: Record<string, unknown>,
    visited: string[],
    progressEvents: Array<Record<string, unknown>>,
    stepCheckpoints: StepCheckpoint[],
  ): LocalGraphRunResult {
    const nodeOutputs = deepClone((context.nodeOutput as Record<string, unknown>) || {});
    if (res.waiting) {
      const checkpoint: SuspendedCheckpoint = {
        spec: deepClone(spec),
        waitingNodeId: res.waitingNodeId || '',
        interactionId: res.interactionId || '',
        context: deepClone(context),
        visitedNodeIds: [...visited],
        progressEvents: deepClone(progressEvents),
        breakpointPhase: res.breakpointPhase,
        nextNodeId: res.nextNodeId,
        stepCheckpoints: deepClone(stepCheckpoints),
      };
      return {
        runId,
        success: false,
        waiting: true,
        code: res.code || 'LOCAL_GRAPH_WAITING_INTERACTION',
        waitingNodeId: res.waitingNodeId,
        interactionId: res.interactionId,
        uiRequest: res.uiRequest,
        nodeOutputs,
        visitedNodeIds: [...visited],
        progressEvents: deepClone(progressEvents),
        checkpoint,
        stepCheckpoints: deepClone(stepCheckpoints),
      };
    }
    if (!res.success) {
      return {
        runId,
        success: false,
        waiting: false,
        code: res.code,
        nodeOutputs,
        visitedNodeIds: [...visited],
        progressEvents: deepClone(progressEvents),
        errorMessage: res.errorMessage,
        stepCheckpoints: deepClone(stepCheckpoints),
      };
    }
    return {
      runId,
      success: true,
      waiting: false,
      code: 'LOCAL_GRAPH_EXECUTED',
      answer: res.answer,
      nodeOutputs,
      visitedNodeIds: [...visited],
      progressEvents: deepClone(progressEvents),
      stepCheckpoints: deepClone(stepCheckpoints),
    };
  }

  private isMockEnabled(type: string): boolean {
    switch (type) {
      case 'HTTP_REQUEST':
        return Boolean(this.mockHttp);
      case 'MCP_CALL':
        return Boolean(this.mockMcp);
      case 'SUB_WORKFLOW':
        return Boolean(this.mockSubWorkflow) || Object.keys(this.subWorkflows).length > 0;
      case 'INTERACTION':
      case 'HUMAN_APPROVAL':
        return this.enableInteractiveTesting;
      default:
        return false;
    }
  }

  private async executeSubpath(
    spec: Record<string, unknown>,
    byId: Map<string, Record<string, unknown>>,
    globalExits: Set<string>,
    allowedNodeIds: Set<string> | undefined,
    startNodeId: string,
    stopAfterNodeIds: Set<string> | undefined,
    stopBeforeNodeId: string | undefined,
    context: Record<string, unknown>,
    visited: string[],
    progressEvents: Array<Record<string, unknown>>,
    stepCheckpoints?: StepCheckpoint[],
    interruptBefore?: Set<string>,
    interruptAfter?: Set<string>,
  ): Promise<SubpathResult> {
    let currentId: string | undefined = startNodeId;
    let lastAnswer = '';
    let lastOutput: unknown;
    const bpBefore = interruptBefore || new Set<string>();
    const bpAfter = interruptAfter || new Set<string>();

    for (let step = 0; step < MAX_STEPS && currentId; step++) {
      if (stopBeforeNodeId && currentId === stopBeforeNodeId) {
        return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: lastAnswer, output: lastOutput };
      }
      if (allowedNodeIds && !allowedNodeIds.has(currentId)) {
        return {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_FAILED',
          errorMessage: `Subgraph execution escaped allowed boundary at node: ${currentId}`,
        };
      }
      const node = byId.get(currentId);
      if (!node) {
        return {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_MISSING',
          errorMessage: `Node not found: ${currentId}`,
        };
      }
      const nodeId = String(node.id).trim();
      const type = firstText(node.type, '').toUpperCase();
      const cfg = isRecord(node.config) ? node.config : {};
      // Market HTTP is resolved by the platform. Never send it to the generic HTTP mock.
      if ((type === 'HTTP_REQUEST' && Object.hasOwn(cfg, 'httpConfig')) ||
          (PLATFORM_ONLY_TYPES.has(type) && !this.isMockEnabled(type))) {
        return {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED',
          errorMessage: `Node '${nodeId}' (${type}) requires platform execution governance`,
        };
      }
      const skipBefore = text(context.__localSkipBreakpointBefore);
      delete context.__localSkipBreakpointBefore;
      if (stepCheckpoints && bpBefore.has(nodeId) && skipBefore !== nodeId) {
        stepCheckpoints.push({
          checkpointId: `cp_${stepCheckpoints.length + 1}`,
          stepIndex: stepCheckpoints.length + 1,
          nodeId,
          nodeType: type,
          phase: 'BEFORE',
          nextNodeId: nodeId,
          context: deepClone(context),
        });
        return {
          success: false,
          waiting: true,
          code: 'LOCAL_GRAPH_INTERRUPTED_BEFORE',
          waitingNodeId: nodeId,
          interactionId: `bp_before_${nodeId}`,
          uiRequest: { type: 'BREAKPOINT', phase: 'BEFORE', nodeId },
          breakpointPhase: 'BEFORE',
          nextNodeId: nodeId,
        };
      }
      visited.push(nodeId);
      let route: string | undefined;
      let forcedNext: string | undefined;
      let stopAfterAnswer = false;
      let output: unknown;

      try {
        switch (type) {
          case 'USER_INPUT':
            output = execUserInput(cfg, context);
            break;
          case 'VARIABLE_ASSIGN':
            output = execVariableAssign(cfg, context);
            break;
          case 'VARIABLE_AGGREGATOR':
            output = execVariableAggregator(cfg, context);
            break;
          case 'IF_ELSE':
            route = execIfElse(cfg, context);
            output = { route };
            break;
          case 'TEMPLATE':
            output = render(text(cfg.template), context);
            break;
          case 'ANSWER': {
            const tpl = firstText(cfg.template, cfg.answer, cfg.content);
            output = tpl ? render(tpl, context) : firstText(context.input, '');
            lastAnswer = String(output);
            stopAfterAnswer = !cfg.continueAfterAnswer;
            break;
          }
          case 'LIST_OPERATOR':
            output = execListOperator(cfg, context);
            break;
          case 'CODE': {
            const codeRes = await this.execCode(nodeId, cfg, context, progressEvents);
            if (isSubpathStop(codeRes)) return codeRes;
            output = codeRes;
            break;
          }
          case 'HTTP_REQUEST':
            output = await this.execMockHttp(cfg, context);
            break;
          case 'MCP_CALL':
            output = await this.execMockMcp(node, cfg, context);
            break;
          case 'SUB_WORKFLOW':
            output = await this.execMockSubWorkflow(cfg, context);
            break;
          case 'INTERACTION': {
            const ixRes = execInteraction(node, cfg, context);
            if (ixRes.waiting || !ixRes.success) return ixRes;
            output = ixRes.output;
            if (isRecord(output) && text(output.route)) route = text(output.route);
            break;
          }
          case 'HUMAN_APPROVAL': {
            const apRes = execHumanApproval(node, cfg, context);
            if (apRes.waiting || !apRes.success) return apRes;
            output = apRes.output;
            if (isRecord(output) && text(output.route)) route = text(output.route);
            break;
          }
          case 'DOCUMENT_EXTRACT': {
            const srcExpr = firstText(cfg.sourceExpression);
            const rawDoc = resolveInputValue(srcExpr, context);
            if (isPlatformFileRef(rawDoc)) {
              return {
                success: false,
                waiting: false,
                code: 'LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED',
                errorMessage: `DOCUMENT_EXTRACT node '${nodeId}' references a platform-managed file`,
              };
            }
            output = execDocumentExtract(cfg, rawDoc);
            break;
          }
          case 'PARAMETER_EXTRACT': {
            const mode = cfg.extractMode;
            if (mode === 'llm') {
              if (!this.llmBridge) {
                return {
                  success: false,
                  waiting: false,
                  code: 'LOCAL_GRAPH_LLM_BRIDGE_REQUIRED',
                  errorMessage: `PARAMETER_EXTRACT node '${nodeId}' requires llmBridge`,
                };
              }
              const sysP = render(firstText(cfg.systemPrompt, ''), context);
              const usrP = render(
                firstText(cfg.userPrompt, `{{${firstText(cfg.inputExpression, 'input')}}}`),
                context,
              );
              const rawJson = await this.llmBridge(text(cfg.modelInstanceId), sysP, usrP, deepClone(context));
              output = parseJsonOrRaw(rawJson);
            } else {
              output = execParameterExtract(cfg, context);
            }
            break;
          }
          case 'INTENT_CLASSIFIER': {
            const strategy = firstText(cfg.strategy, 'KEYWORD').toUpperCase();
            if (strategy === 'LLM' && !this.llmBridge) {
              return {
                success: false,
                waiting: false,
                code: 'LOCAL_GRAPH_LLM_BRIDGE_REQUIRED',
                errorMessage: `INTENT_CLASSIFIER node '${nodeId}' requires llmBridge`,
              };
            }
            const intentRes = await this.execIntentClassifier(cfg, strategy, context);
            route = intentRes.route;
            output = intentRes.output;
            break;
          }
          case 'LOOP': {
            const loopRes = await this.execLoop(
              spec,
              byId,
              globalExits,
              node,
              cfg,
              context,
              visited,
              progressEvents,
            );
            if (!loopRes.success) return loopRes;
            output = loopRes.output;
            break;
          }
          case 'PARALLEL': {
            const parOutcome = await this.execParallel(
              spec,
              byId,
              globalExits,
              node,
              cfg,
              context,
              visited,
              progressEvents,
            );
            if (!parOutcome.result.success) return parOutcome.result;
            output = parOutcome.result.output;
            forcedNext = parOutcome.joinNodeId;
            break;
          }
          case 'TOOL':
            output = await this.execTool(node, cfg, context);
            break;
          case 'LLM': {
            if (!this.llmBridge && !this.toolAwareLlmBridge) {
              return {
                success: false,
                waiting: false,
                code: 'LOCAL_GRAPH_LLM_BRIDGE_REQUIRED',
                errorMessage: `LLM node '${nodeId}' requires llmBridge or toolAwareLlmBridge`,
              };
            }
            output = await this.execLlm(node, cfg, context, progressEvents);
            break;
          }
          case 'KNOWLEDGE_RETRIEVAL': {
            const policy = cfg.evidencePolicy;
            if (policy !== 'REQUIRED' && policy !== 'OPTIONAL') {
              return { success: false, waiting: false, code: 'LOCAL_GRAPH_INVALID', errorMessage: 'Invalid evidencePolicy for ' + nodeId };
            }
            if (policy === 'REQUIRED') {
              for (const branch of ['evidence', 'no_evidence']) {
                if (!resolveNextEdge((spec.edges as Array<Record<string, unknown>>) || [], nodeId, branch, true)) {
                  return { success: false, waiting: false, code: 'LOCAL_GRAPH_INVALID', errorMessage: 'Missing route:' + branch + ' for ' + nodeId };
                }
              }
            }
            if (!this.knowledgeBridge) {
              return {
                success: false,
                waiting: false,
                code: 'LOCAL_GRAPH_KNOWLEDGE_BRIDGE_REQUIRED',
                errorMessage: `KNOWLEDGE_RETRIEVAL node '${nodeId}' requires knowledgeBridge`,
              };
            }
            const codes = resolveKbCodes(cfg);
            const query = resolveInputString(firstText(cfg.query, '{{ input }}'), context);
            const topK = Number(cfg.topK ?? 5);
            const parts: unknown[] = [];
            for (const code of codes) {
              parts.push(await this.knowledgeBridge(code, query, topK, typeof cfg.similarityThreshold === 'number' ? cfg.similarityThreshold : undefined));
            }
            // Preserve the public output shape. A response envelope alone is not a hit.
            output = parts.length === 1 ? parts[0] : parts.every(Array.isArray) ? parts.flat() : parts;
            if (policy === 'REQUIRED') {
              route = parts.every(isEmptyValue) ? 'no_evidence' : 'evidence';
            }
            break;
          }
          default:
            return {
              success: false,
              waiting: false,
              code: 'LOCAL_GRAPH_NODE_UNSUPPORTED',
              errorMessage: `Node type '${type}' is not supported in LocalGraphRunner`,
            };
        }
      } catch (err) {
        return {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_FAILED',
          errorMessage: err instanceof Error ? err.message : String(err),
        };
      }

      (context.nodeOutput as Record<string, unknown>)[nodeId] = output;
      lastOutput = output;
      const alias = text(cfg.outputAlias);
      if (alias && !(type === 'USER_INPUT' && alias === 'params')) {
        (context.var as Record<string, unknown>)[alias] = output;
      }
      if (type !== 'IF_ELSE' && type !== 'INTENT_CLASSIFIER') {
        context.lastOutput = output;
        if (output !== undefined && output !== null && type !== 'ANSWER') {
          lastAnswer = typeof output === 'object' ? JSON.stringify(output) : String(output);
        }
      }
      if (stopAfterAnswer || (stopAfterNodeIds && stopAfterNodeIds.has(nodeId))) {
        if (stepCheckpoints) {
          stepCheckpoints.push({
            checkpointId: `cp_${stepCheckpoints.length + 1}`,
            stepIndex: stepCheckpoints.length + 1,
            nodeId,
            nodeType: type,
            phase: 'AFTER',
            context: deepClone(context),
          });
        }
        return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: lastAnswer, output: lastOutput };
      }
      let nextId: string | undefined;
      if (forcedNext !== undefined) {
        nextId = forcedNext;
      } else {
        const matchedEdge = resolveNextEdge((spec.edges as Array<Record<string, unknown>>) || [], nodeId, route);
        if (matchedEdge && matchedEdge.allowLoop === true) {
          const maxTrav = Math.max(1, Math.min(32, Math.trunc(Number(matchedEdge.maxTraversals ?? 5))));
          const counts = (isRecord(context.__edgeTraversalCounts)
            ? context.__edgeTraversalCounts
            : (context.__edgeTraversalCounts = {})) as Record<string, number>;
          const edgeKey = `${matchedEdge.from}->${matchedEdge.to}`;
          const used = (counts[edgeKey] || 0) + 1;
          if (used > maxTrav) {
            return {
              success: false,
              waiting: false,
              code: 'GRAPH_LOOP_LIMIT_EXCEEDED',
              errorMessage: `Controlled cyclic edge ${edgeKey} exceeded maxTraversals (${maxTrav})`,
            };
          }
          counts[edgeKey] = used;
        }
        nextId = matchedEdge ? String(matchedEdge.to).trim() : undefined;
      }
      if (stepCheckpoints) {
        stepCheckpoints.push({
          checkpointId: `cp_${stepCheckpoints.length + 1}`,
          stepIndex: stepCheckpoints.length + 1,
          nodeId,
          nodeType: type,
          phase: 'AFTER',
          nextNodeId: nextId,
          context: deepClone(context),
        });
        if (bpAfter.has(nodeId) && nextId) {
          return {
            success: false,
            waiting: true,
            code: 'LOCAL_GRAPH_INTERRUPTED_AFTER',
            waitingNodeId: nodeId,
            interactionId: `bp_after_${nodeId}`,
            uiRequest: { type: 'BREAKPOINT', phase: 'AFTER', nodeId },
            breakpointPhase: 'AFTER',
            nextNodeId: nextId,
          };
        }
      }
      currentId = nextId;
    }

    if (currentId) {
      if (stopBeforeNodeId && currentId === stopBeforeNodeId) {
        return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: lastAnswer, output: lastOutput };
      }
      return {
        success: false,
        waiting: false,
        code: 'LOCAL_GRAPH_STEP_LIMIT_EXCEEDED',
        errorMessage: `Exceeded local step limit: ${MAX_STEPS}`,
      };
    }
    return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: lastAnswer, output: lastOutput };
  }

  private async execCode(
    nodeId: string,
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
    progressEvents: Array<Record<string, unknown>>,
  ): Promise<unknown> {
    const rawLang = text(cfg.language);
    const lang = rawLang ? rawLang.toLowerCase() : 'expression';
    if (lang === 'expression') {
      const out: Record<string, unknown> = {};
      if (isRecord(cfg.outputs)) {
        for (const [k, expr] of Object.entries(cfg.outputs)) {
          out[k] = evalExpression(String(expr), context);
        }
      }
      return out;
    }

    const codeInputs: Record<string, unknown> = {};
    if (isRecord(cfg.inputs)) {
      for (const [k, v] of Object.entries(cfg.inputs)) {
        codeInputs[k] = resolveAssignedValue(v, context);
      }
    }
    const src = firstText(cfg.code, '');
    let rawOut: unknown;
    if (this.codeRunner) {
      rawOut = await this.codeRunner(lang, src, codeInputs);
    } else if (lang === 'javascript' && this.allowJavaScriptCode) {
      const sandbox = vm.createContext({ __inputs: deepClone(codeInputs), JSON, Math, Number, String, Boolean, Array, Object });
      rawOut = vm.runInContext(`${src}\n;main(__inputs);`, sandbox, { timeout: 5000 });
      rawOut = deepClone(rawOut);
    } else {
      return {
        __subpathStop: true,
        success: false,
        waiting: false,
        code: 'LOCAL_GRAPH_PLATFORM_SANDBOX_REQUIRED',
        errorMessage: `CODE node '${nodeId}' (${lang}) requires platform sandbox or allowJavaScriptCode/codeRunner`,
      };
    }

    if (isRecord(rawOut) && Object.prototype.hasOwnProperty.call(rawOut, '__progress')) {
      const cleaned = { ...rawOut };
      const prog = cleaned.__progress;
      delete cleaned.__progress;
      if (Array.isArray(prog)) {
        for (const item of prog) {
          const ev: Record<string, unknown> = isRecord(item) ? { ...item } : { message: String(item) };
          if (!ev.nodeId) ev.nodeId = nodeId;
          if (!ev.nodeType) ev.nodeType = 'CODE';
          progressEvents.push(ev);
        }
      }
      return cleaned;
    }
    return rawOut;
  }

  private async execMockHttp(cfg: Record<string, unknown>, context: Record<string, unknown>): Promise<unknown> {
    const method = firstText(cfg.method, 'GET').toUpperCase();
    const url = render(firstText(cfg.url, ''), context);
    const headers: Record<string, string> = {};
    if (isRecord(cfg.headers)) {
      for (const [k, v] of Object.entries(cfg.headers)) headers[k] = render(String(v ?? ''), context);
    }
    const query: Record<string, string> = {};
    if (isRecord(cfg.queryParams)) {
      for (const [k, v] of Object.entries(cfg.queryParams)) query[k] = render(String(v ?? ''), context);
    }
    let body = cfg.body;
    if (typeof body === 'string') {
      const rendered = render(body, context);
      body = firstText(cfg.bodyType, '').toLowerCase() === 'json' && rendered ? parseJsonOrRaw(rendered) : rendered;
    }
    return this.mockHttp!(method, url, headers, query, body);
  }

  private async execMockMcp(
    node: Record<string, unknown>,
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
  ): Promise<unknown> {
    const serverUrl = text(cfg.serverUrl);
    const server = serverUrl ? render(serverUrl, context) : firstText(cfg.serverRef, '');
    const refName = isRecord(node.ref) ? text(node.ref.name) : undefined;
    const toolName = firstText(cfg.toolName, refName, '');
    const args: Record<string, unknown> = {};
    if (isRecord(cfg.inputMapping)) {
      for (const [k, v] of Object.entries(cfg.inputMapping)) args[k] = resolveAssignedValue(v, context);
    }
    return this.mockMcp!(server, toolName, args);
  }

  private async execMockSubWorkflow(cfg: Record<string, unknown>, context: Record<string, unknown>): Promise<unknown> {
    const wfId = firstText(cfg.workflowId);
    const verId = cfg.versionId !== undefined && cfg.versionId !== null ? Number(cfg.versionId) : undefined;
    const inputs: Record<string, unknown> = {};
    if (isRecord(cfg.inputs)) {
      for (const [k, v] of Object.entries(cfg.inputs)) inputs[k] = resolveAssignedValue(v, context);
    }
    if (Object.hasOwn(this.subWorkflows, wfId)) {
      if (verId !== undefined && this.subWorkflows[wfId].versionId !== verId) {
        throw new Error('SUB_WORKFLOW versionId mismatch');
      }
      const childRes = await this.run(this.subWorkflows[wfId], inputs);
      if (!childRes.success) {
        throw new Error(`Mock SUB_WORKFLOW '${wfId}' failed: ${childRes.errorMessage || childRes.code}`);
      }
      return { answer: childRes.answer || '', nodeOutputs: childRes.nodeOutputs };
    }
    if (this.mockSubWorkflow) {
      return this.mockSubWorkflow(wfId, verId, inputs);
    }
    throw new Error(`No mock registered for SUB_WORKFLOW '${wfId}'`);
  }

  private async execIntentClassifier(
    cfg: Record<string, unknown>,
    strategy: string,
    context: Record<string, unknown>,
  ): Promise<{ route: string; output: Record<string, unknown> }> {
    const defaultRoute = firstText(cfg.defaultRoute, 'else');
    const inputText = resolveInputString(firstText(cfg.inputExpression, 'input'), context);
    const lowerIn = inputText.toLowerCase();
    const classes = Array.isArray(cfg.classes) ? (cfg.classes as Array<Record<string, unknown>>) : [];

    if (strategy !== 'LLM') {
      for (const cls of classes) {
        const cid = text(cls?.id);
        if (!cid || !Array.isArray(cls.keywords)) continue;
        for (const kw of cls.keywords) {
          const kwStr = text(kw);
          if (kwStr && lowerIn.includes(kwStr.toLowerCase())) {
            return { route: cid, output: { classId: cid, route: cid, matchedBy: 'KEYWORD' } };
          }
        }
      }
    }
    if ((strategy === 'HYBRID' || strategy === 'LLM') && this.llmBridge) {
      const reply = String(
        (await this.llmBridge(
          text(cfg.modelInstanceId),
          firstText(cfg.llmPrompt, 'Classify intent id'),
          inputText,
          deepClone(context),
        )) || '',
      ).trim();
      for (const cls of classes) {
        const cid = text(cls?.id);
        if (cid && (reply.toLowerCase() === cid.toLowerCase() || reply.includes(cid))) {
          return { route: cid, output: { classId: cid, route: cid, matchedBy: 'LLM' } };
        }
      }
    }
    return { route: defaultRoute, output: { classId: defaultRoute, route: defaultRoute, matchedBy: 'DEFAULT' } };
  }

  private async execTool(
    node: Record<string, unknown>,
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
  ): Promise<unknown> {
    const ref = isRecord(node.ref) ? node.ref : {};
    const qn = firstText(ref.qualifiedName, ref.name);
    const handler = qn && Object.hasOwn(this.readOnlyTools, qn) ? this.readOnlyTools[qn] : undefined;
    if (!handler) {
      throw new Error(`Unbound read-only TOOL '${qn || String(node.id)}' in LocalGraphRunner`);
    }
    const args: Record<string, unknown> = {};
    const mapping = isRecord(cfg.inputMapping) && Object.keys(cfg.inputMapping).length ? cfg.inputMapping : cfg.args;
    if (isRecord(mapping)) {
      for (const [k, v] of Object.entries(mapping)) {
        args[k] = typeof v === 'string' ? (v.includes('{{') ? render(v, context) : resolvePath(v, context) ?? v) : v;
      }
    }
    return handler(args);
  }

  private async execLlm(
    node: Record<string, unknown>,
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
    progressEvents: Array<Record<string, unknown>>,
  ): Promise<unknown> {
    const nodeId = String(node.id).trim();
    const modelId = text(cfg.modelInstanceId);
    const messages: Array<Record<string, unknown>> = [];
    for (const message of Array.isArray(cfg.messages) ? cfg.messages : []) {
      if (!isRecord(message) || message.enabled === false) continue;
      const content = render(text(message.content), context);
      if (content) messages.push({ role: firstText(message.role, 'user'), content });
    }
    if (!messages.some(m => m.role === 'user')) messages.push({ role: 'user', content: render('{{ input }}', context) });
    const sysPrompt = messages.filter(m => m.role === 'system').map(m => m.content).join('\n');
    const userPrompt = messages.filter(m => m.role === 'user').map(m => m.content).join('\n');

    const allowedTools: string[] = [];
    if (Array.isArray(cfg.agentTools)) {
      for (const item of cfg.agentTools) {
        if (typeof item === 'string' && item.trim()) allowedTools.push(item.trim());
        else if (isRecord(item)) {
          const qn = firstText(item.qualifiedName, item.name);
          if (qn) allowedTools.push(qn);
        }
      }
    }

    const rawReply = await this.runLlmTurns(
      nodeId,
      modelId,
      sysPrompt,
      userPrompt,
      messages,
      allowedTools,
      cfg,
      context,
      progressEvents,
    );

    const outputSchema = Array.isArray(cfg.outputSchema) ? (cfg.outputSchema as Array<Record<string, unknown>>) : [];
    const structured =
      Boolean(cfg.structuredOutput) ||
      firstText(cfg.outputFormat, '').toLowerCase() === 'json' ||
      outputSchema.length > 0;
    if (!structured) return rawReply;

    const maxRepairs =
      cfg.schemaRepairRetries !== undefined && cfg.schemaRepairRetries !== null
        ? Math.max(0, Math.min(2, Math.trunc(Number(cfg.schemaRepairRetries))))
        : outputSchema.length > 0
          ? 1
          : 0;

    let candidate = rawReply;
    for (let attempt = 0; attempt <= maxRepairs; attempt++) {
      let err: string | undefined;
      let parsed: Record<string, unknown> | undefined;
      try {
        const loaded = JSON.parse(candidate || '');
        if (!isRecord(loaded)) {
          err = 'Expected JSON object';
        } else {
          parsed = loaded;
          if (outputSchema.length > 0) {
            err = validateOutputSchema(outputSchema, parsed);
          }
        }
      } catch (ex) {
        err = `Invalid JSON: ${ex instanceof Error ? ex.message : String(ex)}`;
      }
      if (!err && parsed) return parsed;
      if (attempt >= maxRepairs) {
        if (outputSchema.length > 0 || cfg.strictJsonSchema) {
          throw new Error(`LLM node '${nodeId}' structured output validation failed: ${err}`);
        }
        return parseJsonOrRaw(candidate);
      }
      progressEvents.push({
        nodeId,
        nodeType: 'LLM',
        phase: 'schema_repair.retry',
        attempt: attempt + 1,
        reason: err,
      });
      const repairPrompt = `Your previous JSON output failed schema validation: ${err}. Return ONLY a valid JSON object.`;
      messages.push({ role: 'assistant', content: candidate || '' });
      messages.push({ role: 'user', content: repairPrompt });
      if (this.toolAwareLlmBridge) {
        const turn = await this.toolAwareLlmBridge(modelId, deepClone(messages), [], deepClone(context));
        candidate = typeof turn === 'string' ? turn : turn?.content || '';
      } else {
        candidate = String((await this.llmBridge!(modelId, sysPrompt, `${userPrompt}\n\n${repairPrompt}`, deepClone(context))) || '');
      }
    }
    return parseJsonOrRaw(candidate);
  }

  private async runLlmTurns(
    nodeId: string,
    modelId: string | undefined,
    sysPrompt: string,
    userPrompt: string,
    messages: Array<Record<string, unknown>>,
    allowedTools: string[],
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
    progressEvents: Array<Record<string, unknown>>,
  ): Promise<string> {
    if (allowedTools.length > 0 && this.toolAwareLlmBridge) {
      const maxIter = Math.max(1, Math.min(6, Math.trunc(Number(cfg.maxToolIterations ?? 4))));
      for (let iter = 0; iter < maxIter; iter++) {
        const turn = await this.toolAwareLlmBridge(
          modelId,
          deepClone(messages),
          [...allowedTools],
          deepClone(context),
        );
        if (typeof turn === 'string') return turn;
        if (!turn?.toolCalls?.length) return turn?.content || '';
        messages.push({
          role: 'assistant',
          content: turn.content || '',
          toolCalls: turn.toolCalls.map((tc) => ({
            id: tc.id || `call_${iter}`,
            name: tc.name,
            arguments: { ...(tc.arguments || {}) },
          })),
        });
        for (const tc of turn.toolCalls) {
          const handler = this.resolveAgentTool(tc.name, allowedTools);
          if (!handler) {
            throw new Error(`Unbound or unauthorized agentTool '${tc.name}' in LocalGraphRunner`);
          }
          progressEvents.push({ nodeId, nodeType: 'LLM', phase: 'tool_call.started', tool: tc.name });
          const toolRes = await handler({ ...(tc.arguments || {}) });
          progressEvents.push({
            nodeId,
            nodeType: 'LLM',
            phase: 'tool_call.completed',
            tool: tc.name,
            status: 'SUCCESS',
          });
          messages.push({
            role: 'tool',
            toolCallId: tc.id || `call_${iter}`,
            name: tc.name,
            content: typeof toolRes === 'string' ? toolRes : JSON.stringify(toolRes),
          });
        }
      }
      const finalTurn = await this.toolAwareLlmBridge(modelId, deepClone(messages), [], deepClone(context));
      return typeof finalTurn === 'string' ? finalTurn : finalTurn?.content || '';
    }
    if (this.llmBridge) {
      return String((await this.llmBridge(modelId, sysPrompt, userPrompt, deepClone(context))) || '');
    }
    const single = await this.toolAwareLlmBridge!(modelId, deepClone(messages), [...allowedTools], deepClone(context));
    return typeof single === 'string' ? single : single?.content || '';
  }

  private resolveAgentTool(requested: string, allowedTools: string[]): ReadOnlyToolHandler | undefined {
    const matches = allowedTools.filter((name) =>
      name === requested || name.replace(/[^A-Za-z0-9_-]/g, '_') === requested);
    return matches.length === 1 && Object.hasOwn(this.readOnlyTools, matches[0]) ? this.readOnlyTools[matches[0]] : undefined;
  }

  private async execLoop(
    spec: Record<string, unknown>,
    byId: Map<string, Record<string, unknown>>,
    globalExits: Set<string>,
    node: Record<string, unknown>,
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
    visited: string[],
    progressEvents: Array<Record<string, unknown>>,
  ): Promise<SubpathResult> {
    const nodeId = String(node.id).trim();
    const mode = firstText(cfg.mode, 'FOREACH').toUpperCase();
    const bodyEntry = text(cfg.bodyEntry);
    const bodyExit = firstText(cfg.bodyExit, bodyEntry);
    if (!bodyEntry) {
      return { success: false, waiting: false, code: 'LOCAL_GRAPH_NODE_FAILED', errorMessage: `LOOP '${nodeId}' missing bodyEntry` };
    }
    const bodyIds = new Set<string>([bodyEntry, bodyExit]);
    if (Array.isArray(cfg.bodyNodeIds)) {
      for (const bid of cfg.bodyNodeIds) if (text(bid)) bodyIds.add(String(bid).trim());
    }

    const itemAlias = firstText(cfg.itemAlias, 'item');
    const indexAlias = firstText(cfg.indexAlias, 'index');
    const bodyOutputExpr = firstText(cfg.bodyOutput, 'lastOutput');
    const results: unknown[] = [];

    if (mode === 'WHILE') {
      const maxIter = Math.min(WHILE_HARD_MAX_ITERATIONS, Math.max(1, Math.trunc(Number(cfg.maxIterations ?? 10))));
      const breakLogic = firstText(cfg.breakLogic, 'AND').toUpperCase();
      const breakConds = Array.isArray(cfg.breakConditions) ? (cfg.breakConditions as Array<Record<string, unknown>>) : [];
      if (Array.isArray(cfg.loopVariables)) {
        for (const lv of cfg.loopVariables as Array<Record<string, unknown>>) {
          if (text(lv?.name)) writeTargetVar(context, String(lv.name), resolveAssignedValue(lv.value, context));
        }
      }
      for (let idx = 0; idx < maxIter; idx++) {
        (context.var as Record<string, unknown>)[indexAlias] = idx;
        if (breakConds.length && evalConditions(breakConds, breakLogic, context, false)) break;
        const sub = await this.executeSubpath(
          spec,
          byId,
          globalExits,
          bodyIds,
          bodyEntry,
          new Set([bodyExit]),
          undefined,
          context,
          visited,
          progressEvents,
        );
        if (!sub.success) return sub;
        results.push(resolveInputValue(bodyOutputExpr, context));
        progressEvents.push({ nodeId, nodeType: 'LOOP', phase: 'loop.iteration.completed', iteration: idx + 1 });
        if (breakConds.length && evalConditions(breakConds, breakLogic, context, false)) break;
      }
    } else {
      const rawCol = resolveInputValue(firstText(cfg.collection, 'lastOutput'), context);
      const items = Array.isArray(rawCol) ? [...rawCol] : rawCol === undefined || rawCol === null ? [] : [rawCol];
      const maxIter = Math.max(1, Math.trunc(Number(cfg.maxIterations ?? 100)));
      for (let idx = 0; idx < Math.min(items.length, maxIter); idx++) {
        (context.var as Record<string, unknown>)[itemAlias] = items[idx];
        (context.var as Record<string, unknown>)[indexAlias] = idx;
        context.item = items[idx];
        const sub = await this.executeSubpath(
          spec,
          byId,
          globalExits,
          bodyIds,
          bodyEntry,
          new Set([bodyExit]),
          undefined,
          context,
          visited,
          progressEvents,
        );
        if (!sub.success) {
          const mode = firstText(cfg.errorMode, 'TERMINATE').toUpperCase();
          if (sub.waiting || sub.code !== 'LOCAL_GRAPH_NODE_FAILED' || mode === 'TERMINATE') return sub;
          if (mode === 'KEEP') results.push({ index: idx, error: sub.code, message: 'Loop item failed' });
          continue;
        }
        results.push(resolveInputValue(bodyOutputExpr, context));
        progressEvents.push({ nodeId, nodeType: 'LOOP', phase: 'loop.iteration.completed', iteration: idx + 1 });
      }
      delete context.item;
    }

    const alias = firstText(cfg.outputAlias, `${nodeId}_results`);
    (context.var as Record<string, unknown>)[alias] = results;
    return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: JSON.stringify(results), output: results };
  }

  private async execParallel(
    spec: Record<string, unknown>,
    byId: Map<string, Record<string, unknown>>,
    globalExits: Set<string>,
    node: Record<string, unknown>,
    cfg: Record<string, unknown>,
    context: Record<string, unknown>,
    visited: string[],
    progressEvents: Array<Record<string, unknown>>,
  ): Promise<{ result: SubpathResult; joinNodeId?: string }> {
    const nodeId = String(node.id).trim();
    const edges = (spec.edges as Array<Record<string, unknown>>) || [];
    const branchEntries = edges
      .filter((e) => text(e?.from) === nodeId && text(e?.to) && e.allowLoop !== true)
      .map((e) => String(e.to).trim());
    if (!branchEntries.length) {
      return { result: { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: '0/0', output: { branches: [] } } };
    }

    const adj = buildMainAdjacency(byId, edges);
    const mode = firstText(cfg.mode, '').toUpperCase();
    if (mode === 'DYNAMIC_MAP' || mode === 'SEND' || text(cfg.itemsExpression)) {
      return this.execDynamicMapParallel(
        spec,
        byId,
        globalExits,
        nodeId,
        cfg,
        branchEntries,
        adj,
        context,
        visited,
        progressEvents,
      );
    }
    const reachSets = branchEntries.map((entry) => reachableFrom(entry, adj));
    let joinNodeId: string | undefined;
    if (reachSets.length > 1) {
      const common = [...reachSets[0]].filter((cand) => reachSets.every((s) => s.has(cand)));
      if (common.length > 0) {
        const commonSet = new Set(common);
        const queue = [branchEntries[0]];
        const seen = new Set<string>();
        while (queue.length) {
          const cur = queue.shift()!;
          if (seen.has(cur)) continue;
          seen.add(cur);
          if (commonSet.has(cur)) {
            joinNodeId = cur;
            break;
          }
          for (const nxt of adj.get(cur) || []) queue.push(nxt);
        }
      }
    }

    const baseline = deepClone(context);
    const failureMode = firstText(cfg.failureMode, 'FAIL_FAST').toUpperCase();
    const summaries: Array<Record<string, unknown>> = [];
    let succeeded = 0;

    for (const entry of branchEntries) {
      const branchCtx = deepClone(baseline);
      const res = await this.executeSubpath(
        spec,
        byId,
        globalExits,
        undefined,
        entry,
        joinNodeId ? undefined : globalExits,
        joinNodeId,
        branchCtx,
        visited,
        progressEvents,
      );
      if (res.success) {
        succeeded++;
        mergeScopedContext(spec, context, baseline, branchCtx, new Set());
        summaries.push({ entryNodeId: entry, success: true, output: res.output });
      } else {
        summaries.push({ entryNodeId: entry, success: false, error: res.errorMessage });
        if (failureMode === 'FAIL_FAST') {
          return { result: res, joinNodeId };
        }
      }
    }

    const out = { branches: summaries, succeeded, failed: branchEntries.length - succeeded };
    return {
      result: {
        success: true,
        waiting: false,
        code: 'LOCAL_GRAPH_EXECUTED',
        answer: `${succeeded}/${branchEntries.length}`,
        output: out,
      },
      joinNodeId,
    };
  }

  private async execDynamicMapParallel(
    spec: Record<string, unknown>,
    byId: Map<string, Record<string, unknown>>,
    globalExits: Set<string>,
    nodeId: string,
    cfg: Record<string, unknown>,
    branchEntries: string[],
    adj: Map<string, string[]>,
    context: Record<string, unknown>,
    visited: string[],
    progressEvents: Array<Record<string, unknown>>,
  ): Promise<{ result: SubpathResult; joinNodeId?: string }> {
    const itemsExpr = text(cfg.itemsExpression);
    if (!itemsExpr || branchEntries.length !== 1) {
      return {
        result: {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_FAILED',
          errorMessage: `DYNAMIC_MAP PARALLEL '${nodeId}' requires itemsExpression and exactly 1 worker entry`,
        },
      };
    }
    const workerEntry = branchEntries[0];
    let joinNodeId = text(cfg.joinNodeId);
    if (!joinNodeId) {
      const targets = adj.get(workerEntry) || [];
      if (targets.length === 1) joinNodeId = targets[0];
    }
    let rawItems = resolveInputValue(itemsExpr, context);
    if (typeof rawItems === 'string' && rawItems.trim().startsWith('[')) {
      try {
        rawItems = JSON.parse(rawItems);
      } catch {
        // ignore
      }
    }
    if (!Array.isArray(rawItems)) {
      return {
        result: {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_FAILED',
          errorMessage: `DYNAMIC_MAP itemsExpression '${itemsExpr}' did not resolve to an array`,
        },
        joinNodeId,
      };
    }
    const maxItems = Math.max(1, Math.min(64, Math.trunc(Number(cfg.maxItems ?? 32))));
    if (rawItems.length > maxItems) {
      return {
        result: {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_FAILED',
          errorMessage: `DYNAMIC_MAP items count ${rawItems.length} exceeds maxItems ${maxItems}`,
        },
        joinNodeId,
      };
    }
    const itemAlias = firstText(cfg.itemAlias, 'item');
    const indexAlias = firstText(cfg.indexAlias, 'index');
    const failureMode = firstText(cfg.failureMode, 'FAIL_FAST').toUpperCase();
    const baseline = deepClone(context);
    const itemSummaries: Array<Record<string, unknown>> = [];
    let succeeded = 0;

    for (let idx = 0; idx < rawItems.length; idx++) {
      const branchCtx = deepClone(baseline);
      branchCtx[itemAlias] = rawItems[idx];
      branchCtx[indexAlias] = idx;
      (branchCtx.var as Record<string, unknown>)[itemAlias] = rawItems[idx];
      (branchCtx.var as Record<string, unknown>)[indexAlias] = idx;
      const res = await this.executeSubpath(
        spec,
        byId,
        globalExits,
        undefined,
        workerEntry,
        joinNodeId ? undefined : globalExits,
        joinNodeId,
        branchCtx,
        visited,
        progressEvents,
      );
      if (res.success) {
        succeeded++;
        mergeScopedContext(spec, context, baseline, branchCtx, new Set([itemAlias, indexAlias]));
        itemSummaries.push({ index: idx, item: rawItems[idx], status: 'SUCCESS', output: res.output });
      } else {
        itemSummaries.push({ index: idx, item: rawItems[idx], status: 'FAILED', error: res.errorMessage });
        if (failureMode === 'FAIL_FAST') {
          return { result: res, joinNodeId };
        }
      }
    }

    return {
      result: {
        success: true,
        waiting: false,
        code: 'LOCAL_GRAPH_EXECUTED',
        answer: `${succeeded}/${rawItems.length}`,
        output: {
          mode: 'DYNAMIC_MAP',
          items: itemSummaries,
          succeeded,
          failed: rawItems.length - succeeded,
          total: rawItems.length,
        },
      },
      joinNodeId,
    };
  }
}

function isRecord(val: unknown): val is Record<string, unknown> {
  return Boolean(val && typeof val === 'object' && !Array.isArray(val));
}

function isSubpathStop(val: unknown): val is SubpathResult {
  return isRecord(val) && val.__subpathStop === true;
}

function text(val: unknown): string | undefined {
  if (val === undefined || val === null) return undefined;
  const s = String(val).trim();
  return s ? s : undefined;
}

function firstText(...vals: unknown[]): string {
  for (const v of vals) {
    const t = text(v);
    if (t) return t;
  }
  return '';
}

const RETIRED_CONFIG_FIELDS: Record<string, string | string[]> = {
  USER_INPUT: 'userInputConfig', VARIABLE_AGGREGATOR: 'aggregateConfig', IF_ELSE: 'conditionConfig',
  ANSWER: 'answerConfig', LIST_OPERATOR: 'listConfig', CODE: 'codeConfig',
  HTTP_REQUEST: 'httpConfig', MCP_CALL: ['mcpConfig', 'arguments', 'args'], SUB_WORKFLOW: ['subWorkflowConfig', 'workflowCode', 'inputMapping'],
  INTERACTION: ['mode', 'type', 'renderer', 'actionKey', 'interactionConfig'], DOCUMENT_EXTRACT: 'documentExtractConfig',
  HUMAN_APPROVAL: 'approvalConfig',
  PARAMETER_EXTRACT: 'parameterConfig', INTENT_CLASSIFIER: 'classifierConfig',
  LOOP: ['itemExpression', 'loopKey', 'loopConfig'],
  PARALLEL: 'parallelConfig', TOOL: ['qualifiedName', 'ref', 'toolName', 'arguments', 'toolConfig'],
  LLM: ['llmConfig', 'systemPrompt', 'userPrompt', 'prompt', 'options', 'temperature', 'maxTokens', 'topP'],
  KNOWLEDGE_RETRIEVAL: ['knowledgeConfig', 'knowledgeBaseGroupId', 'knowledgeBaseId'], FILE_INPUT: 'fileConfig', FILE_OUTPUT: 'fileConfig',
  SKILL: 'skillConfig', PAGE_ACTION: ['route', 'confirmRequired', 'pageActionConfig'],
  KNOWLEDGE_WRITE: 'knowledgeWriteConfig',
};

function validateNodeConfigs(runId: string, nodes: unknown): LocalGraphRunResult | undefined {
  if (!Array.isArray(nodes)) return;
  for (const node of nodes) {
    const cfg = isRecord(node?.config) ? node.config : {};
    const type = firstText(node?.type, '').toUpperCase();
    if (type === 'VARIABLE_ASSIGN') {
      try {
        validateVariableAssign(cfg);
      } catch (error) {
        return {
          runId, success: false, waiting: false, code: 'LOCAL_GRAPH_INVALID',
          nodeOutputs: {}, visitedNodeIds: [], progressEvents: [], stepCheckpoints: [],
          errorMessage: "Node '" + node.id + "': " + (error as Error).message,
        };
      }
    }
    const fields = RETIRED_CONFIG_FIELDS[type];
    let field = Array.isArray(fields) ? fields.find((k) => Object.hasOwn(cfg, k)) : fields;
    if (type === 'HTTP_REQUEST') {
      if (Object.hasOwn(cfg, 'marketRef')) field = 'marketRef';
      else if (Object.hasOwn(cfg, 'marketBinding')) field = 'marketBinding';
      else if (isRecord(cfg.httpConfig) && Object.hasOwn(cfg.httpConfig, 'marketBinding')) continue;
    }
    if (type === 'HUMAN_APPROVAL' && Object.hasOwn(cfg, 'onTimeout') && cfg.onTimeout !== 'fail' && cfg.onTimeout !== 'route_timeout') {
      field = 'onTimeout';
    }
    if (type === 'PAGE_ACTION') {
      if (Object.hasOwn(cfg, 'confirm') && typeof cfg.confirm !== 'boolean') field = 'confirm';
      if (Object.hasOwn(cfg, 'routePattern') && typeof cfg.routePattern !== 'string') field = 'routePattern';
    }
    if (type === 'INTERACTION' && Object.hasOwn(cfg, 'interactionType') && typeof cfg.interactionType !== 'string') {
      field = 'interactionType';
    }
    if (type === 'TOOL' || type === 'PAGE_ACTION') {
      if (Object.hasOwn(cfg, 'inputMapping') && !isRecord(cfg.inputMapping)) field = 'inputMapping';
      if (Object.hasOwn(cfg, 'args') && !isRecord(cfg.args)) field = 'args';
    }
    if (field && !Object.hasOwn(cfg, field)) field = undefined;
    field ??= invalidNodeField(type, cfg);
    if (!field && type === 'LOOP' && !['SKIP', 'KEEP', 'TERMINATE'].includes(firstText(cfg.errorMode, 'TERMINATE').toUpperCase())) field = 'errorMode';
    if (!field && type === 'MCP_CALL' && Object.hasOwn(cfg, 'inputMapping') && !isRecord(cfg.inputMapping)) field = 'inputMapping';
    if (!field && type === 'SUB_WORKFLOW') {
      if (typeof cfg.workflowId !== 'string' || !cfg.workflowId.trim()) field = 'workflowId';
      else if (cfg.versionId != null && (typeof cfg.versionId !== 'number' || !Number.isSafeInteger(cfg.versionId) || cfg.versionId < 1)) field = 'versionId';
      else if (Object.hasOwn(cfg, 'inputs') && !isRecord(cfg.inputs)) field = 'inputs';
    }
    if (field) {
      return {
        runId, success: false, waiting: false, code: 'LOCAL_GRAPH_INVALID',
        nodeOutputs: {}, visitedNodeIds: [], progressEvents: [], stepCheckpoints: [],
        errorMessage: "Node '" + node.id + "' uses unsupported config." + field,
      };
    }
  }
}

function resolvePath(expr: string | undefined, context: Record<string, unknown>): unknown {
  if (!expr || !expr.trim()) return undefined;
  let clean = expr.trim().replace(INDEX_RE, '.$1');
  if (clean.startsWith('{{') && clean.endsWith('}}')) clean = clean.slice(2, -2).trim();
  let cur: unknown = context;
  for (const seg of clean.split('.')) {
    if (!seg) continue;
    if (isRecord(cur)) cur = cur[seg];
    else if (Array.isArray(cur) && /^\d+$/.test(seg)) cur = cur[Number(seg)];
    else return undefined;
    if (cur === undefined || cur === null) return undefined;
  }
  return cur;
}

function render(template: string | undefined, context: Record<string, unknown>): string {
  if (!template) return '';
  const parts: string[] = [];
  let cursor = 0;
  let search = 0;
  for (;;) {
    const start = template.indexOf('{{', search);
    if (start < 0) break;
    const end = template.indexOf('}', start + 2);
    if (end < 0) break;
    search = end + 1;
    if (end === start + 2 || template[end + 1] !== '}') continue;
    const path = template.slice(start + 2, end).split('|', 1)[0].trim();
    const val = resolvePath(path, context);
    parts.push(template.slice(cursor, start), val == null ? '' : typeof val === 'object' ? JSON.stringify(val) : String(val));
    cursor = search = end + 2;
  }
  return parts.join('') + template.slice(cursor);
}

function resolveAssignedValue(raw: unknown, context: Record<string, unknown>): unknown {
  if (typeof raw !== 'string') return raw;
  if (raw.includes('{{')) return render(raw, context);
  const trimmed = raw.trim();
  if (
    trimmed.startsWith('params.') ||
    trimmed.startsWith('var.') ||
    trimmed.startsWith('env.') ||
    trimmed.startsWith('nodeOutput.') ||
    trimmed.startsWith('conversation.') ||
    trimmed.startsWith('item.') ||
    trimmed === 'lastOutput' ||
    trimmed === 'input'
  ) {
    const resolved = resolvePath(trimmed, context);
    if (resolved !== undefined) return resolved;
  }
  return raw;
}

function resolveInputValue(raw: unknown, context: Record<string, unknown>): unknown {
  if (typeof raw !== 'string') return raw;
  if (raw.includes('{{')) return render(raw, context);
  const resolved = resolvePath(raw, context);
  return resolved !== undefined ? resolved : raw;
}

function resolveInputString(raw: string, context: Record<string, unknown>): string {
  if (!raw) return '';
  if (raw.includes('{{')) return render(raw, context);
  const resolved = resolvePath(raw, context);
  if (resolved !== undefined) return String(resolved);
  if (raw.trim() === 'input.message') {
    const fb = resolvePath('input', context);
    if (fb !== undefined) return String(fb);
  }
  return raw;
}

function writeAssignment(context: Record<string, unknown>, target: string, value: unknown): void {
  const path = target.split('.');
  let cursor = context[path[0]] as Record<string, unknown>;
  for (const key of path.slice(1, -1)) {
    const child = Object.hasOwn(cursor, key) ? cursor[key] : undefined;
    const next = isRecord(child) ? { ...child } : {};
    cursor[key] = next;
    cursor = next;
  }
  cursor[path.at(-1)!] = value;
}

function writeTargetVar(context: Record<string, unknown>, target: string, value: unknown): void {
  if (target.startsWith('conversation.')) {
    (context.conversation as Record<string, unknown>)[target.slice('conversation.'.length)] = value;
    return;
  }
  const key = target.startsWith('var.') ? target.slice(4) : target;
  (context.var as Record<string, unknown>)[key] = value;
}

function execUserInput(cfg: Record<string, unknown>, context: Record<string, unknown>): string {
  const params = context.params as Record<string, unknown>;
  const rawInput = firstText(context.input, params.input, params.message, '');
  if (rawInput && !Object.prototype.hasOwnProperty.call(context, 'input')) {
    context.input = rawInput;
  }
  if (Array.isArray(cfg.fields)) {
    for (const f of cfg.fields as Array<Record<string, unknown>>) {
      const name = firstText(f?.name, f?.key);
      if (!name) continue;
      const source = text(f.source);
      const defVal = f.defaultValue ?? f.default;
      if (Object.prototype.hasOwnProperty.call(params, name) && (!source || source === 'input.message' || source === `input.${name}`)) {
        continue;
      }
      let resolved: unknown;
      if (source && source !== 'input' && source !== 'input.message' && source !== `input.${name}`) {
        resolved = resolveInputValue(source, context);
      } else if (isRecord(context.input) && Object.prototype.hasOwnProperty.call(context.input, name)) {
        resolved = context.input[name];
      }
      if ((resolved === undefined || resolved === null) && defVal !== undefined && defVal !== '') {
        resolved = defVal;
      }
      if (resolved !== undefined && resolved !== null) {
        params[name] = resolved;
      } else if (f.required && !Object.prototype.hasOwnProperty.call(params, name)) {
        params[name] = !source || source === 'input' || source === 'input.message' ? rawInput : '';
      }
    }
  }
  return rawInput;
}

function execVariableAssign(cfg: Record<string, unknown>, context: Record<string, unknown>): Record<string, unknown> {
  // Snapshot assignments see the original context. Only committed steps are visible to later nodes.
  const working = {
    ...context,
    var: { ...(context.var as Record<string, unknown>) },
    conversation: { ...(context.conversation as Record<string, unknown>) },
  };
  if (Array.isArray(cfg.operations) && cfg.operations.length) {
    for (const op of cfg.operations) {
      const target = variableTarget(op.target);
      const operator = firstText(op.operator, 'set').toLowerCase();
      const current = resolvePath(target, working);
      const value = operator === 'clear' ? null : resolveAssignedValue(op.value, working);
      writeAssignment(working, target, applyAssignment(operator, current, value));
    }
  } else if (isRecord(cfg.assignments)) {
    for (const [target, expr] of Object.entries(cfg.assignments)) {
      writeAssignment(working, variableTarget(target), resolveAssignedValue(expr, context));
    }
  }
  context.var = working.var;
  context.conversation = working.conversation;
  return deepClone(working.var);
}

function assignmentNumber(value: unknown): number {
  const number = typeof value === 'string' && value.trim() ? Number(value) : value;
  if (typeof number !== 'number' || !Number.isFinite(number)) {
    throw new Error('VARIABLE_ASSIGN requires numeric values');
  }
  return number;
}

function applyAssignment(operator: string, current: unknown, value: unknown): unknown {
  if (operator === 'set') return value ?? null;
  if (operator === 'clear') {
    if (Array.isArray(current)) return [];
    if (isRecord(current)) return {};
    return typeof current === 'string' ? '' : null;
  }
  if (operator === 'append' || operator === 'extend') {
    const list = Array.isArray(current) ? [...current] : current == null ? [] : [current];
    if (operator === 'append') list.push(value ?? null);
    else if (Array.isArray(value)) list.push(...value);
    else if (value != null) list.push(value);
    return list;
  }
  const left = assignmentNumber(current ?? 0);
  const unitDefault = operator !== 'multiply' && operator !== 'divide';
  const right = assignmentNumber(value == null && unitDefault ? 1 : value);
  let next: number;
  switch (operator) {
    case 'increment': next = left + right; break;
    case 'decrement': next = left - right; break;
    case 'multiply': next = left * right; break;
    case 'divide':
      if (right === 0) throw new Error('Division by zero in VARIABLE_ASSIGN');
      next = left / right;
      break;
    default: throw new Error('Invalid VARIABLE_ASSIGN operator: ' + operator);
  }
  if (!Number.isFinite(next)) throw new Error('VARIABLE_ASSIGN result must be finite');
  return next;
}

function execVariableAggregator(cfg: Record<string, unknown>, context: Record<string, unknown>): unknown {
  const mode = firstText(cfg.aggregateMode, 'object').toLowerCase();
  const items = Array.isArray(cfg.items) ? cfg.items : [];
  const resolvedMap: Record<string, unknown> = {};
  const resolvedList: unknown[] = [];
  items.forEach((item, idx) => {
    if (isRecord(item)) {
      const name = firstText(item.name, `item_${idx}`);
      const src = firstText(item.source, item.expression);
      const val = src ? resolveAssignedValue(src, context) : undefined;
      resolvedMap[name] = val;
      resolvedList.push(val);
    } else if (typeof item === 'string') {
      const val = resolveAssignedValue(item, context);
      resolvedMap[`item_${idx}`] = val;
      resolvedList.push(val);
    }
  });
  if (mode === 'array' || mode === 'list') return resolvedList.filter((v) => v !== undefined && v !== null);
  if (mode === 'first' || mode === 'first_non_null' || mode === 'first_non_empty') {
    return resolvedList.find((v) => !isEmptyValue(v)) ?? null;
  }
  if (mode === 'text' || mode === 'template') {
    const tpl = text(cfg.template);
    if (tpl) return render(tpl, { ...context, ...resolvedMap });
    return resolvedList.filter((v) => v !== undefined && v !== null).map(String).join('\n');
  }
  return resolvedMap;
}

function execIfElse(cfg: Record<string, unknown>, context: Record<string, unknown>): string {
  const defaultRoute = firstText(cfg.defaultRoute, 'else');
  const groups = cfg.conditionGroups;
  if (Array.isArray(groups)) {
    for (const grp of groups as Array<Record<string, unknown>>) {
      const gid = firstText(grp?.id, 'true');
      const logic = firstText(grp?.logic, 'AND').toUpperCase();
      if (Array.isArray(grp?.conditions) && grp.conditions.length && evalConditions(grp.conditions, logic, context, false)) {
        return gid;
      }
    }
  }
  return defaultRoute;
}

function execListOperator(cfg: Record<string, unknown>, context: Record<string, unknown>): Record<string, unknown> {
  const src = firstText(cfg.source, 'lastOutput');
  const rawList = resolveInputValue(src, context);
  let items: unknown[] = Array.isArray(rawList) ? [...rawList] : rawList === undefined || rawList === null ? [] : [rawList];
  for (const op of (cfg.operations as Array<Record<string, unknown>>) || []) {
    const opType = firstText(op?.type, op?.operator).toLowerCase();
    if (opType === 'filter') {
      const logic = firstText(op.logic, 'AND').toUpperCase();
      const conds = Array.isArray(op.conditions) ? op.conditions : [op];
      items = items.filter((elem) => evalConditions(conds, logic, { ...context, item: elem }, true));
    } else if (opType === 'sort') {
      const fld = text(op.field);
      const desc = firstText(op.order, 'asc').toLowerCase() === 'desc';
      items.sort((a, b) => {
        const lv = fld ? extractItemField(a, fld) : a;
        const rv = fld ? extractItemField(b, fld) : b;
        if (lv === rv) return 0;
        if (lv === undefined || lv === null) return 1;
        if (rv === undefined || rv === null) return -1;
        const ln = Number(lv);
        const rn = Number(rv);
        const cmp = !Number.isNaN(ln) && !Number.isNaN(rn) ? ln - rn : String(lv).localeCompare(String(rv));
        return desc ? -cmp : cmp;
      });
    } else if (opType === 'unique') {
      const fld = text(op.field);
      const seen = new Set<string>();
      items = items.filter((elem) => {
        const kv = fld ? extractItemField(elem, fld) : elem;
        const norm = typeof kv === 'object' ? JSON.stringify(kv) : `${typeof kv}:${String(kv)}`;
        if (seen.has(norm)) return false;
        seen.add(norm);
        return true;
      });
    } else if (opType === 'offset') {
      items = items.slice(Math.max(0, Math.trunc(Number(op.count ?? 0))));
    } else if (opType === 'limit') {
      items = items.slice(0, Math.max(0, Math.trunc(Number(op.count ?? 0))));
    } else if (opType === 'pluck') {
      const fld = text(op.field);
      if (fld) items = items.map((elem) => extractItemField(elem, fld));
    }
  }
  return {
    items,
    count: items.length,
    first: items[0] ?? null,
    last: items[items.length - 1] ?? null,
  };
}

function execInteraction(
  node: Record<string, unknown>,
  cfg: Record<string, unknown>,
  context: Record<string, unknown>,
): SubpathResult {
  const nodeId = String(node.id).trim();
  const ixType = firstText(cfg.interactionType, 'COLLECT_INPUT').replace(/-/g, '_').toUpperCase();
  if (!['COLLECT_INPUT', 'CONFIRM_ACTION', 'USER_CHOICE', 'REVIEW_EDIT', 'PRESENT_OUTPUT'].includes(ixType)) {
    return {
      success: false,
      waiting: false,
      code: 'LOCAL_GRAPH_NODE_FAILED',
      errorMessage: 'Unsupported interaction type: ' + ixType,
    };
  }
  const dataExpr = text(cfg.dataExpression);
  const dataObj = dataExpr ? resolveInteractionData(dataExpr, context) : context.lastOutput;

  if (ixType === 'PRESENT_OUTPUT') {
    const out: Record<string, unknown> = { interactionType: ixType, acknowledged: true };
    if (dataObj !== undefined) out.data = dataObj;
    return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: String(dataObj ?? ''), output: out };
  }

  const prefilled = buildInteractionPrefilled(ixType, cfg, dataObj, context);
  const resumeEnv = context.__localResume;
  if (isRecord(resumeEnv) && resumeEnv.nodeId === nodeId) {
    delete context.__localResume;
    const rawAction = firstText(resumeEnv.action, 'submit').toLowerCase();
    const rawValues = isRecord(resumeEnv.values) ? { ...resumeEnv.values } : {};

    if (ixType === 'CONFIRM_ACTION') {
      const negative = ['reject', 'rejected', 'cancel', 'deny'].includes(rawAction) || rawValues.confirmed === false;
      const route = negative ? 'reject' : 'confirm';
      return {
        success: true,
        waiting: false,
        code: 'LOCAL_GRAPH_EXECUTED',
        answer: route,
        output: { interactionType: ixType, action: route, confirmed: !negative, route, values: rawValues },
      };
    }

    if (ixType === 'USER_CHOICE') {
      let selected = firstText(
        rawValues.choice,
        rawValues.value,
        rawValues.selected,
        rawAction !== 'submit' ? rawAction : undefined,
      );
      if (!selected) {
        return {
          success: false,
          waiting: false,
          code: 'LOCAL_GRAPH_NODE_FAILED',
          errorMessage: `USER_CHOICE interaction '${nodeId}' requires a selected option`,
        };
      }
      let route = selected;
      if (Array.isArray(cfg.options)) {
        for (const opt of cfg.options as Array<Record<string, unknown>>) {
          const optVal = firstText(opt?.value, opt?.id);
          if (optVal && optVal.toLowerCase() === selected.toLowerCase()) {
            route = firstText(opt.route, optVal);
            selected = optVal;
            break;
          }
        }
      }
      return {
        success: true,
        waiting: false,
        code: 'LOCAL_GRAPH_EXECUTED',
        answer: selected,
        output: { interactionType: ixType, action: 'submit', choice: selected, value: selected, route, values: rawValues },
      };
    }

    if (ixType === 'REVIEW_EDIT' && ['reject', 'rejected', 'cancel', 'deny'].includes(rawAction)) {
      return {
        success: true,
        waiting: false,
        code: 'LOCAL_GRAPH_EXECUTED',
        answer: 'reject',
        output: { interactionType: ixType, action: 'reject', approved: false, route: 'reject', values: rawValues },
      };
    }

    const mergedVals: Record<string, unknown> = { ...prefilled, ...rawValues };
    if (Array.isArray(cfg.fields)) {
      for (const f of cfg.fields as Array<Record<string, unknown>>) {
        const key = firstText(f?.key, f?.name);
        if (!key) continue;
        if (!Object.prototype.hasOwnProperty.call(mergedVals, key) && f.defaultValue !== undefined) {
          mergedVals[key] = f.defaultValue;
        }
        const val = mergedVals[key];
        if (f.required && (val === undefined || val === null || (typeof val === 'string' && !val.trim()))) {
          return {
            success: false,
            waiting: false,
            code: 'LOCAL_GRAPH_NODE_FAILED',
            errorMessage: `Required interaction field '${key}' is missing on node '${nodeId}'`,
          };
        }
        if (val !== undefined && val !== null) {
          writeTargetVar(context, firstText(f.targetPath, `var.${key}`), val);
        }
      }
    }
    const out: Record<string, unknown> = {
      ...mergedVals,
      interactionType: ixType,
      action: 'submit',
      values: mergedVals,
    };
    if (ixType === 'REVIEW_EDIT') {
      out.approved = true;
      out.route = 'submit';
      out.data = mergedVals;
    }
    return { success: true, waiting: false, code: 'LOCAL_GRAPH_EXECUTED', answer: JSON.stringify(mergedVals), output: out };
  }

  const uiRequest: Record<string, unknown> = {
    type: 'INTERACTION',
    interactionType: ixType,
    nodeId,
    title: firstText(cfg.title, node.name, nodeId),
  };
  const msg = firstText(cfg.message, cfg.prompt);
  if (msg) uiRequest.message = render(msg, context);
  if (Array.isArray(cfg.fields)) uiRequest.fields = deepClone(cfg.fields);
  if (Array.isArray(cfg.options)) uiRequest.options = deepClone(cfg.options);
  if (dataObj !== undefined) uiRequest.data = deepClone(dataObj);
  if (ixType === 'REVIEW_EDIT' || Object.keys(prefilled).length > 0) {
    uiRequest.prefilled = prefilled;
  }
  return {
    success: false,
    waiting: true,
    code: 'LOCAL_GRAPH_WAITING_INTERACTION',
    waitingNodeId: nodeId,
    interactionId: `ix_local_${nodeId}`,
    uiRequest,
  };
}

function execHumanApproval(
  node: Record<string, unknown>,
  cfg: Record<string, unknown>,
  context: Record<string, unknown>,
): SubpathResult {
  const nodeId = String(node.id).trim();
  const resumeEnv = context.__localResume;
  if (isRecord(resumeEnv) && resumeEnv.nodeId === nodeId) {
    delete context.__localResume;
    const rawAction = firstText(resumeEnv.action, 'approved').toLowerCase();
    let route = 'rejected';
    let approved = false;
    if (['approved', 'approve', 'confirm', 'submit'].includes(rawAction)) {
      route = 'approved';
      approved = true;
    } else if (rawAction === 'timeout') {
      route = 'timeout';
    }
    const vals = isRecord(resumeEnv.values) ? { ...resumeEnv.values } : {};
    return {
      success: true,
      waiting: false,
      code: 'LOCAL_GRAPH_EXECUTED',
      answer: route,
      output: { action: route, route, approved, values: vals },
    };
  }
  return {
    success: false,
    waiting: true,
    code: 'LOCAL_GRAPH_WAITING_INTERACTION',
    waitingNodeId: nodeId,
    interactionId: `ap_local_${nodeId}`,
    uiRequest: {
      type: 'HUMAN_APPROVAL',
      nodeId,
      title: firstText(cfg.title, node.name, nodeId),
      prompt: render(firstText(cfg.prompt, ''), context),
    },
  };
}

function execDocumentExtract(cfg: Record<string, unknown>, raw: unknown): Record<string, unknown> {
  const fmt = firstText(cfg.format, 'text').toLowerCase();
  const rawText = raw === undefined || raw === null ? '' : String(raw);
  const maxChars = cfg.maxChars && Number(cfg.maxChars) > 0 ? Math.trunc(Number(cfg.maxChars)) : undefined;

  if (fmt === 'json') {
    const parsed = typeof raw === 'object' && raw !== null ? raw : rawText.trim() ? JSON.parse(rawText) : {};
    let serialized = typeof raw === 'string' ? rawText.trim() : JSON.stringify(parsed);
    if (maxChars !== undefined) serialized = serialized.slice(0, maxChars);
    const out: Record<string, unknown> = { text: serialized, charCount: serialized.length };
    if (Array.isArray(cfg.fields)) {
      const extracted: Record<string, unknown> = {};
      for (const f of cfg.fields as Array<Record<string, unknown>>) {
        const name = text(f?.name);
        if (!name) continue;
        const val = extractItemField(parsed, firstText(f.source, name));
        if (val !== undefined && val !== null) {
          extracted[name] = val;
          if (!Object.prototype.hasOwnProperty.call(out, name)) out[name] = val;
        }
      }
      out.fields = extracted;
    }
    return out;
  }

  let cleaned = extractHtmlText(rawText);
  if (maxChars !== undefined) cleaned = cleaned.slice(0, maxChars);
  const out: Record<string, unknown> = { text: cleaned, charCount: cleaned.length };
  if (Array.isArray(cfg.fields)) {
    const extracted: Record<string, unknown> = {};
    for (const f of cfg.fields as Array<Record<string, unknown>>) {
      const name = text(f?.name);
      const pat = text(f?.source);
      if (!name || !pat) continue;
      const m = new RegExp(pat).exec(cleaned);
      if (m) {
        const matched = m[1] !== undefined ? m[1] : m[0];
        extracted[name] = matched;
        if (!Object.prototype.hasOwnProperty.call(out, name)) out[name] = matched;
      }
    }
    out.fields = extracted;
  }
  return out;
}

function execParameterExtract(cfg: Record<string, unknown>, context: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  if (Array.isArray(cfg.fields)) {
    for (const f of cfg.fields as Array<Record<string, unknown>>) {
      const name = text(f?.name);
      if (!name) continue;
      const src = text(f.source);
      let val = src ? resolveInputValue(src, context) : resolvePath(`params.${name}`, context) ?? resolvePath(`input.${name}`, context);
      if (val === undefined || val === null) val = f.defaultValue;
      out[name] = val;
    }
  }
  return out;
}

function evalExpression(expr: string, context: Record<string, unknown>): unknown {
  if (expr.includes('{{')) return render(expr, context);
  const m = ARITHMETIC_RE.exec(expr);
  if (m) {
    const lv = toNumber(resolveOperand(m[1], context), 0);
    const rv = toNumber(resolveOperand(m[3], context), 0);
    switch (m[2]) {
      case '+':
        return lv + rv;
      case '-':
        return lv - rv;
      case '*':
        return lv * rv;
      default:
        if (rv === 0) throw new Error('Division by zero in CODE expression');
        return lv / rv;
    }
  }
  return resolveOperand(expr.trim(), context);
}

function resolveOperand(token: string, context: Record<string, unknown>): unknown {
  const num = Number(token);
  if (token !== '' && !Number.isNaN(num)) return num;
  const resolved = resolvePath(token, context);
  return resolved !== undefined ? resolved : token;
}

function evalConditions(
  conds: unknown[],
  logic: string,
  context: Record<string, unknown>,
  itemDefault: boolean,
): boolean {
  const orMode = logic.toUpperCase() === 'OR';
  for (const c of conds) {
    if (!isRecord(c)) continue;
    const ok = evalSingleCondition(c, context, itemDefault);
    if (orMode && ok) return true;
    if (!orMode && !ok) return false;
  }
  return !orMode;
}

function evalSingleCondition(
  cond: Record<string, unknown>,
  context: Record<string, unknown>,
  itemDefault: boolean,
): boolean {
  let left = firstText(cond.left, cond.variable);
  if (!left && text(cond.field)) {
    const fld = String(cond.field).trim();
    left = itemDefault && !fld.startsWith('item.') ? `item.${fld}` : fld;
  }
  const op = firstText(cond.operator, 'equals').toLowerCase();
  const rawRight = Object.prototype.hasOwnProperty.call(cond, 'right') ? cond.right : cond.value;
  const expected = resolveAssignedValue(rawRight, context);
  const actual = resolvePath(left, context);
  return matchesCondition(actual, op, expected);
}

function matchesCondition(actual: unknown, op: string, expected: unknown): boolean {
  const a = actual === undefined || actual === null ? '' : String(actual).trim();
  const e = expected === undefined || expected === null ? '' : String(expected).trim();
  switch (op) {
    case 'equals':
    case 'eq':
    case '==':
      return typeof actual === 'boolean' || typeof expected === 'boolean' ? a.toLowerCase() === e.toLowerCase() : a === e;
    case 'not_equals':
    case 'ne':
    case '!=':
      return a !== e;
    case 'contains':
      return Array.isArray(actual) ? actual.includes(expected) : a.includes(e);
    case 'not_contains':
      return Array.isArray(actual) ? !actual.includes(expected) : !a.includes(e);
    case 'starts_with':
      return a.startsWith(e);
    case 'ends_with':
      return a.endsWith(e);
    case 'empty':
    case 'is_empty':
      return isEmptyValue(actual);
    case 'not_empty':
    case 'is_not_empty':
      return !isEmptyValue(actual);
    case 'exists':
    case 'not_null':
      return actual !== undefined && actual !== null;
    case 'not_exists':
    case 'is_null':
      return actual === undefined || actual === null;
    case 'is_true':
      return actual === true || a.toLowerCase() === 'true';
    case 'is_false':
      return actual === false || a.toLowerCase() === 'false';
    case 'in': {
      const list = Array.isArray(expected) ? expected.map((x) => String(x).trim()) : String(expected ?? '').split(',').map((x) => x.trim());
      return list.includes(a);
    }
    case 'not_in': {
      const list = Array.isArray(expected) ? expected.map((x) => String(x).trim()) : String(expected ?? '').split(',').map((x) => x.trim());
      return !list.includes(a);
    }
    case 'gt':
    case '>':
      return toNumber(actual, Number.NaN) > toNumber(expected, Number.NaN);
    case 'gte':
    case '>=':
      return toNumber(actual, Number.NaN) >= toNumber(expected, Number.NaN);
    case 'lt':
    case '<':
      return toNumber(actual, Number.NaN) < toNumber(expected, Number.NaN);
    case 'lte':
    case '<=':
      return toNumber(actual, Number.NaN) <= toNumber(expected, Number.NaN);
    default:
      return false;
  }
}

function extractItemField(item: unknown, path: string | undefined): unknown {
  if (!path || item === undefined || item === null) return item;
  let clean = path.trim().replace(INDEX_RE, '.$1');
  if (clean.startsWith('item.')) clean = clean.slice(5);
  let cur: unknown = item;
  for (const seg of clean.split('.')) {
    if (!seg) continue;
    if (isRecord(cur)) cur = cur[seg];
    else if (Array.isArray(cur) && /^\d+$/.test(seg)) cur = cur[Number(seg)];
    else return undefined;
    if (cur === undefined || cur === null) return undefined;
  }
  return cur;
}

function toNumber(val: unknown, fallback: number): number {
  if (typeof val === 'number' && !Number.isNaN(val)) return val;
  if (val === undefined || val === null || typeof val === 'boolean') return fallback;
  const parsed = Number(String(val).trim());
  return Number.isNaN(parsed) ? fallback : parsed;
}

function isEmptyValue(val: unknown): boolean {
  if (val === undefined || val === null) return true;
  if (typeof val === 'string') return !val.trim();
  if (Array.isArray(val)) return val.length === 0;
  if (isRecord(val)) {
    if (Object.keys(val).length === 0 || val.empty === true) return true;
    if (Array.isArray(val.hits) && val.hits.length === 0) return true;
  }
  return false;
}

function isPlatformFileRef(raw: unknown): boolean {
  if (typeof raw === 'string') {
    const s = raw.trim();
    return s.startsWith('file://') || s.startsWith('wf_file_');
  }
  if (isRecord(raw)) {
    return Object.prototype.hasOwnProperty.call(raw, 'fileId') && !raw.text && !raw.content;
  }
  return false;
}

function parseJsonOrRaw(raw: string): unknown {
  if (!raw || !raw.trim()) return {};
  try {
    return JSON.parse(raw);
  } catch {
    return raw;
  }
}

function resolveKbCodes(cfg: Record<string, unknown>): string[] {
  const values = cfg.knowledgeBaseCodes;
  if (!Array.isArray(values) || values.some((value) => typeof value !== 'string' || !value.trim())) return [];
  return [...new Set<string>(values.map((value) => value.trim()))];
}

function resolveInteractionData(expr: string, context: Record<string, unknown>): unknown {
  if (expr.includes('{{')) return render(expr, context);
  const direct = resolvePath(expr, context);
  if (direct !== undefined) return direct;
  if (expr.startsWith('params.')) {
    return resolvePath(expr.slice('params.'.length), context);
  }
  return undefined;
}

function buildInteractionPrefilled(
  ixType: string,
  cfg: Record<string, unknown>,
  dataObj: unknown,
  context: Record<string, unknown>,
): Record<string, unknown> {
  const prefilled: Record<string, unknown> = {};
  if (ixType === 'REVIEW_EDIT' && isRecord(dataObj)) {
    Object.assign(prefilled, deepClone(dataObj));
  }
  if (Array.isArray(cfg.fields)) {
    for (const f of cfg.fields as Array<Record<string, unknown>>) {
      const key = firstText(f?.key, f?.name);
      if (!key) continue;
      const src = text(f.source);
      if (src) {
        const resolved = resolveInteractionData(src, context);
        if (resolved !== undefined) {
          prefilled[key] = resolved;
          continue;
        }
      }
      if (!Object.prototype.hasOwnProperty.call(prefilled, key) && f.defaultValue !== undefined) {
        prefilled[key] = f.defaultValue;
      }
    }
  }
  return prefilled;
}

function validateOutputSchema(fields: Array<Record<string, unknown>>, parsed: Record<string, unknown>): string | undefined {
  for (const f of fields) {
    const name = text(f?.name);
    if (!name) continue;
    const val = parsed[name];
    if (f.required && (val === undefined || val === null)) {
      return `Missing required field '${name}'`;
    }
    if (val !== undefined && val !== null) {
      const exp = firstText(f.type, 'string').toLowerCase();
      let ok = true;
      if (exp === 'string') ok = typeof val === 'string';
      else if (exp === 'number') ok = typeof val === 'number' && !Number.isNaN(val);
      else if (exp === 'integer') ok = typeof val === 'number' && Number.isInteger(val);
      else if (exp === 'boolean') ok = typeof val === 'boolean';
      else if (exp === 'array') ok = Array.isArray(val);
      else if (exp === 'object') ok = isRecord(val);
      if (!ok) return `Field '${name}' expected ${exp} but got ${typeof val}`;
    }
  }
  return undefined;
}

function resolveNextEdge(
  edges: Array<Record<string, unknown>>,
  fromId: string,
  route: string | undefined,
  requireMatch = false,
): Record<string, unknown> | undefined {
  const outgoing = edges
    .filter((e) => text(e?.from) === fromId && text(e?.to))
    .sort((a, b) => Number(a.priority ?? Number.MAX_SAFE_INTEGER) - Number(b.priority ?? Number.MAX_SAFE_INTEGER));

  if (route) {
    for (const e of outgoing) {
      const cond = text(e.condition);
      if (!cond) continue;
      const expected = cond.toLowerCase().startsWith('route:') ? cond.slice(6).trim() : cond;
      if (expected.toLowerCase() === route.toLowerCase()) {
        return e;
      }
    }
    if (requireMatch || NEGATIVE_ROUTES.has(route.trim().toLowerCase())) {
      return undefined;
    }
  }
  for (const e of outgoing) {
    const cond = text(e.condition);
    if (!cond || cond.toLowerCase() === 'always' || cond.toLowerCase() === 'success') {
      return e;
    }
  }
  return undefined;
}

function buildMainAdjacency(
  byId: Map<string, Record<string, unknown>>,
  edges: Array<Record<string, unknown>>,
): Map<string, string[]> {
  const loopBodies = new Set<string>();
  for (const n of byId.values()) {
    if (firstText(n.type, '').toUpperCase() === 'LOOP') {
      const lc = isRecord(n.config) ? n.config : {};
      if (Array.isArray(lc.bodyNodeIds)) {
        for (const bid of lc.bodyNodeIds) if (text(bid)) loopBodies.add(String(bid).trim());
      }
    }
  }
  const adj = new Map<string, string[]>();
  for (const e of edges) {
    if (!e || e.allowLoop === true) continue;
    const frm = text(e?.from);
    const to = text(e?.to);
    if (!frm || !to || !byId.has(frm) || !byId.has(to)) continue;
    if (loopBodies.has(frm) || loopBodies.has(to)) continue;
    const list = adj.get(frm) || [];
    if (!list.includes(to)) list.push(to);
    adj.set(frm, list);
  }
  return adj;
}

function reachableFrom(start: string, adj: Map<string, string[]>): Set<string> {
  const visited = new Set<string>();
  const queue = [start];
  while (queue.length) {
    const cur = queue.shift()!;
    if (visited.has(cur)) continue;
    visited.add(cur);
    for (const nxt of adj.get(cur) || []) {
      if (!visited.has(nxt)) queue.push(nxt);
    }
  }
  return visited;
}

function extractStateReducers(spec: Record<string, unknown>): Record<string, string> {
  const schema = spec.stateSchema;
  if (!isRecord(schema)) return {};
  const out: Record<string, string> = {};
  if (isRecord(schema.reducers)) {
    for (const [k, v] of Object.entries(schema.reducers)) {
      if (k.trim() && text(v)) out[k.trim()] = String(v).trim().toLowerCase();
    }
  }
  if (isRecord(schema.properties)) {
    for (const [k, v] of Object.entries(schema.properties)) {
      if (k.trim() && isRecord(v) && text(v.reducer) && !out[k.trim()]) {
        out[k.trim()] = String(v.reducer).trim().toLowerCase();
      }
    }
  }
  return out;
}

function resolveReducer(reducers: Record<string, string>, namespace: string | undefined, name: string): string | undefined {
  if (namespace && reducers[`${namespace}.${name}`]) return reducers[`${namespace}.${name}`];
  return reducers[name];
}

function extractListDelta(baseline: unknown, incoming: unknown): unknown[] {
  if (Array.isArray(incoming)) {
    if (
      Array.isArray(baseline) &&
      incoming.length >= baseline.length &&
      baseline.every((item, idx) => JSON.stringify(item) === JSON.stringify(incoming[idx]))
    ) {
      return incoming.slice(baseline.length);
    }
    return [...incoming];
  }
  return incoming === undefined || incoming === null ? [] : [incoming];
}

function applyReducer(strategy: string, current: unknown, baseline: unknown, incoming: unknown): unknown {
  if (strategy === 'append' || strategy === 'concat_list') {
    const merged = Array.isArray(current) ? [...current] : current === undefined || current === null ? [] : [current];
    merged.push(...extractListDelta(baseline, incoming));
    return merged;
  }
  if (strategy === 'add_messages') {
    const merged = Array.isArray(current) ? [...current] : current === undefined || current === null ? [] : [current];
    for (const item of extractListDelta(baseline, incoming)) {
      const id = isRecord(item) ? text(item.id) : undefined;
      if (id) {
        const idx = merged.findIndex((existing) => isRecord(existing) && text(existing.id) === id);
        if (idx >= 0) merged[idx] = item;
        else merged.push(item);
      } else {
        merged.push(item);
      }
    }
    return merged;
  }
  if (strategy === 'sum') {
    const baseNum = toNumber(baseline, 0);
    const curNum = toNumber(current, baseNum);
    const inNum = toNumber(incoming, 0);
    return curNum + (inNum - baseNum);
  }
  if (strategy === 'min') {
    if (current === undefined || current === null) return incoming;
    if (incoming === undefined || incoming === null) return current;
    return toNumber(incoming, Infinity) < toNumber(current, Infinity) ? incoming : current;
  }
  if (strategy === 'max') {
    if (current === undefined || current === null) return incoming;
    if (incoming === undefined || incoming === null) return current;
    return toNumber(incoming, -Infinity) > toNumber(current, -Infinity) ? incoming : current;
  }
  if (strategy === 'merge_dict' || strategy === 'deep_merge') {
    const merged: Record<string, unknown> = isRecord(current) ? { ...current } : {};
    if (isRecord(incoming)) {
      for (const [k, v] of Object.entries(incoming)) {
        if (strategy === 'deep_merge' && isRecord(merged[k]) && isRecord(v)) {
          merged[k] = applyReducer('deep_merge', merged[k], undefined, v);
        } else {
          merged[k] = v;
        }
      }
    }
    return merged;
  }
  return incoming;
}

function mergeScopedContext(
  spec: Record<string, unknown>,
  target: Record<string, unknown>,
  baseline: Record<string, unknown>,
  branch: Record<string, unknown>,
  ignoredVarKeys: Set<string>,
): void {
  const reducers = extractStateReducers(spec);
  for (const mapKey of ['nodeOutput', 'var', 'conversation']) {
    const branchSub = branch[mapKey];
    if (!isRecord(branchSub)) continue;
    const baseSub = isRecord(baseline[mapKey]) ? (baseline[mapKey] as Record<string, unknown>) : {};
    const targetSub = (target[mapKey] as Record<string, unknown>) || {};
    target[mapKey] = targetSub;
    for (const [k, v] of Object.entries(branchSub)) {
      if (mapKey === 'var' && ignoredVarKeys.has(k) && !Object.prototype.hasOwnProperty.call(baseSub, k)) {
        continue;
      }
      if (Object.prototype.hasOwnProperty.call(baseSub, k) && JSON.stringify(baseSub[k]) === JSON.stringify(v)) {
        continue;
      }
      const strategy = mapKey === 'nodeOutput' ? undefined : resolveReducer(reducers, mapKey, k);
      targetSub[k] = strategy ? applyReducer(strategy, targetSub[k], baseSub[k], v) : v;
    }
  }
  for (const [k, v] of Object.entries(branch)) {
    if (
      PATH_LOCAL_KEYS.has(k) ||
      ignoredVarKeys.has(k) ||
      k.startsWith('__') ||
      ['nodeOutput', 'var', 'conversation', 'params', 'env'].includes(k)
    ) {
      continue;
    }
    if (JSON.stringify(baseline[k]) !== JSON.stringify(v)) {
      const strategy = resolveReducer(reducers, undefined, k);
      target[k] = strategy ? applyReducer(strategy, target[k], baseline[k], v) : v;
    }
  }
}
