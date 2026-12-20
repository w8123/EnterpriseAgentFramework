import { ReachGraph } from './workflow';

const AGENT_CODE_RE = /^[a-z0-9][a-z0-9_-]{0,95}$/;
const SKILL_RE = /^[a-z0-9._-]+\/[a-z0-9-]+$/;

function requiredText(raw: string | undefined, label: string, limit: number): string {
  if (typeof raw !== 'string' || !raw.trim() || raw.trim().length > limit) {
    throw new Error(`Invalid Agent ${label}`);
  }
  return raw.trim();
}

export interface ReachAgentDefinition {
  code: string;
  revision: number;
  name: string;
  description: string;
  instructions: string;
  model: string;
  managedExecutor?: string;
  workflows: string[];
  skills: Record<string, string>;
  handoffAgents?: string[];
  middleware?: Record<string, unknown>;
}

export class ReachAgent {
  readonly code: string;
  readonly revision: number;
  readonly name: string;
  readonly description: string;
  readonly instructions: string;
  readonly model: string;
  readonly managedExecutor?: string;
  readonly workflows: ReadonlyArray<string>;
  readonly skills: Readonly<Record<string, string>>;
  readonly handoffAgents: ReadonlyArray<string>;
  readonly middleware: Readonly<Record<string, unknown>>;

  constructor(def: ReachAgentDefinition) {
    if (!AGENT_CODE_RE.test(def.code || '')) {
      throw new Error('Agent code must be a lowercase project-local identifier');
    }
    if (!Number.isInteger(def.revision) || def.revision < 1) {
      throw new Error('Agent revision must be positive');
    }
    this.code = def.code;
    this.revision = def.revision;
    this.name = requiredText(def.name || def.code, 'name', 128);
    const desc = (def.description || '').trim();
    if (desc && desc.length > 512) throw new Error('Invalid Agent description');
    this.description = desc;
    this.instructions = requiredText(def.instructions, 'instructions', 32768);
    this.model = requiredText(def.model, 'project model alias', 128);
    if (def.managedExecutor !== undefined) {
      if (!AGENT_CODE_RE.test(def.managedExecutor)) {
        throw new Error('Invalid managed executor alias');
      }
      this.managedExecutor = def.managedExecutor;
    }
    const wfList: string[] = [];
    for (const wf of def.workflows || []) {
      const ref = requiredText(wf, 'workflow code', 128);
      if (wfList.includes(ref)) throw new Error(`Duplicate workflow: ${ref}`);
      wfList.push(ref);
    }
    this.workflows = Object.freeze(wfList);

    const skillMap: Record<string, string> = {};
    for (const [qn, ver] of Object.entries(def.skills || {})) {
      if (!SKILL_RE.test(qn)) throw new Error('Skill name must be publisher/name');
      if (Object.prototype.hasOwnProperty.call(skillMap, qn)) {
        throw new Error(`Duplicate Skill: ${qn}`);
      }
      skillMap[qn] = requiredText(ver, 'Skill version', 64);
    }
    this.skills = Object.freeze(skillMap);
    const handoffs: string[] = [];
    for (const target of def.handoffAgents || []) {
      const ref = requiredText(target, 'handoff agent', 128);
      if (ref === this.code) throw new Error(`Agent cannot handoff to itself: ${ref}`);
      if (!handoffs.includes(ref)) handoffs.push(ref);
    }
    this.handoffAgents = Object.freeze(handoffs);
    this.middleware = Object.freeze(def.middleware ? { ...def.middleware } : {});
  }

  static define(code: string): ReachAgentBuilder {
    return new ReachAgentBuilder(code);
  }

  toJSON(): ReachAgentDefinition {
    const out: ReachAgentDefinition = {
      code: this.code,
      revision: this.revision,
      name: this.name,
      description: this.description,
      instructions: this.instructions,
      model: this.model,
      workflows: [...this.workflows],
      skills: { ...this.skills },
    };
    if (this.managedExecutor !== undefined) {
      out.managedExecutor = this.managedExecutor;
    }
    if (this.handoffAgents.length) {
      out.handoffAgents = [...this.handoffAgents];
    }
    if (Object.keys(this.middleware).length) {
      out.middleware = { ...this.middleware };
    }
    return out;
  }
}

export class ReachAgentBuilder {
  private readonly code: string;
  private rev = 1;
  private agentName: string;
  private desc = '';
  private instr?: string;
  private modelAlias?: string;
  private executorAlias?: string;
  private readonly wfList: string[] = [];
  private readonly skillMap: Record<string, string> = {};
  private readonly handoffList: string[] = [];
  private readonly middlewareConfig: Record<string, unknown> = {};

  constructor(code: string) {
    if (!AGENT_CODE_RE.test(code || '')) {
      throw new Error('Agent code must be a lowercase project-local identifier');
    }
    this.code = code;
    this.agentName = code;
  }

  revision(value: number): this {
    if (!Number.isInteger(value) || value < 1) throw new Error('Agent revision must be positive');
    this.rev = value;
    return this;
  }

  name(value: string): this {
    this.agentName = requiredText(value, 'name', 128);
    return this;
  }

  description(value: string): this {
    this.desc = !value || !value.trim() ? '' : requiredText(value, 'description', 512);
    return this;
  }

  instructions(value: string): this {
    this.instr = value;
    return this;
  }

  model(projectModelAlias: string): this {
    this.modelAlias = projectModelAlias;
    return this;
  }

  managedExecutor(projectAlias: string): this {
    if (!AGENT_CODE_RE.test(projectAlias || '')) {
      throw new Error('Invalid managed executor alias');
    }
    this.executorAlias = projectAlias;
    return this;
  }

  workflow(workflowOrCode: string | ReachGraph): this {
    const code = workflowOrCode instanceof ReachGraph ? workflowOrCode.workflowCode : workflowOrCode;
    const ref = requiredText(code, 'workflow code', 128);
    if (this.wfList.includes(ref)) throw new Error(`Duplicate workflow: ${ref}`);
    this.wfList.push(ref);
    return this;
  }

  skill(qualifiedName: string, version: string): this {
    if (!SKILL_RE.test(qualifiedName || '')) throw new Error('Skill name must be publisher/name');
    if (Object.prototype.hasOwnProperty.call(this.skillMap, qualifiedName)) {
      throw new Error(`Duplicate Skill: ${qualifiedName}`);
    }
    this.skillMap[qualifiedName] = requiredText(version, 'Skill version', 64);
    return this;
  }

  handoff(agentOrCode: string | ReachAgent): this {
    const target = agentOrCode instanceof ReachAgent ? agentOrCode.code : agentOrCode;
    const ref = requiredText(target, 'handoff agent', 128);
    if (ref === this.code) throw new Error(`Agent cannot handoff to itself: ${ref}`);
    if (!this.handoffList.includes(ref)) this.handoffList.push(ref);
    return this;
  }

  contextPromptTemplate(template: string): this {
    this.middlewareConfig.contextPromptTemplate = requiredText(template, 'contextPromptTemplate', 8000);
    return this;
  }

  denyTools(...toolNames: string[]): this {
    const cleaned = toolNames.map((t) => t?.trim()).filter(Boolean);
    if (cleaned.length) this.middlewareConfig.deniedTools = cleaned;
    return this;
  }

  allowToolsForRole(roleCode: string, ...toolNames: string[]): this {
    const role = requiredText(roleCode, 'roleCode', 64);
    const byRole = (this.middlewareConfig.allowedToolsByRole as Record<string, string[]>) || {};
    byRole[role] = toolNames.map((t) => t?.trim()).filter(Boolean);
    this.middlewareConfig.allowedToolsByRole = byRole;
    return this;
  }

  beforeModelCapability(qualifiedName: string): this {
    this.middlewareConfig.beforeModelCapability = requiredText(qualifiedName, 'beforeModelCapability', 192);
    return this;
  }

  afterModelCapability(qualifiedName: string): this {
    this.middlewareConfig.afterModelCapability = requiredText(qualifiedName, 'afterModelCapability', 192);
    return this;
  }

  redactPii(...piiTypes: string[]): this {
    const cleaned = piiTypes.map((t) => t?.trim().toUpperCase()).filter(Boolean);
    if (cleaned.length) this.middlewareConfig.redactPii = cleaned;
    return this;
  }

  outputBlockedKeywords(...keywords: string[]): this {
    const cleaned = keywords.map((k) => k?.trim()).filter(Boolean);
    if (cleaned.length) this.middlewareConfig.blockedKeywords = cleaned;
    return this;
  }

  outputBlockedRegexes(...regexes: string[]): this {
    const cleaned = regexes.map((r) => r?.trim()).filter(Boolean);
    if (cleaned.length) this.middlewareConfig.blockedRegexes = cleaned;
    return this;
  }

  outputBlockMessage(message: string): this {
    this.middlewareConfig.blockMessage = requiredText(message, 'blockMessage', 512);
    return this;
  }

  build(): ReachAgent {
    return new ReachAgent({
      code: this.code,
      revision: this.rev,
      name: this.agentName,
      description: this.desc,
      instructions: this.instr || '',
      model: this.modelAlias || '',
      managedExecutor: this.executorAlias,
      workflows: this.wfList,
      skills: this.skillMap,
      handoffAgents: this.handoffList,
      middleware: this.middlewareConfig,
    });
  }
}
