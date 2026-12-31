export type PersonalMemoryType = 'FACT' | 'PREFERENCE' | 'RULE' | 'NOTE'
export type PersonalMemorySource = 'MANUAL' | 'CONVERSATION' | 'AI_TOOL'
export type PersonalMemoryLayer = 'PERSONAL' | 'PROJECT'
/** Initial suggestion for new entries. */
export type PersonalMemoryGroupKind = 'PREFERENCE' | 'NOTE'

export interface PersonalMemory {
  revision?: string
  id: number
  type: PersonalMemoryType
  title?: string | null
  content: string
  tags?: string[] | null
  layer: PersonalMemoryLayer
  /** `personal` or `project:<code>` */
  scope: string
  projectCode?: string | null
  layerName?: string | null
  groupId?: number | null
  groupName?: string | null
  sourceType: PersonalMemorySource
  sourceAgentId?: string | null
  expiresAt?: string | null
  createdAt?: string | null
  updatedAt?: string | null
}

export interface PersonalMemoryPage {
  items: PersonalMemory[]
  total: number
  limit: number
  offset: number
}

export interface SharedMemorySystem {
  linkId: number
  projectCode: string
  accountHint: string
  explicit?: boolean
  directory?: boolean
}

export interface SharedPersonalMemoryApi {
  systems(): Promise<SharedMemorySystem[]>
  list(linkId: number, params: { keyword?: string; limit: number; offset: number }): Promise<PersonalMemoryPage>
  update(linkId: number, id: number, data: Pick<PersonalMemoryUpdateRequest, 'title' | 'content' | 'expectedRevision'>): Promise<PersonalMemory>
  forget(linkId: number, id: number, expectedRevision: string): Promise<unknown>
}

export interface PersonalMemoryListParams {
  scope?: string
  groupId?: number
  agentId?: string
  keyword?: string
  limit?: number
  offset?: number
}

export interface PersonalMemoryGroup {
  /** Only known system groups can disappear when empty. */
  origin: 'DEFAULT' | 'PINNED' | 'USER'
  revision?: string
  id: number
  name: string
  kind: PersonalMemoryGroupKind
  count: number
}

export interface PersonalMemoryLayerView {
  layer: PersonalMemoryLayer
  scope: string
  projectCode?: string | null
  name: string
  count: number
  groups: PersonalMemoryGroup[]
}

export interface PersonalMemoryProjectOption {
  projectCode: string
  name: string
}

export interface PersonalMemoryTree {
  layers: PersonalMemoryLayerView[]
  addableProjects: PersonalMemoryProjectOption[]
  total: number
}

export interface PersonalMemoryRememberRequest {
  defaultGroupKind?: PersonalMemoryGroupKind
  expiresAt?: string
  semanticKey?: string
  type?: PersonalMemoryType
  title?: string
  content: string
  groupId?: number
  projectCode?: string
  clientRequestId?: string
}

export interface PersonalMemoryRememberResult {
  memory: PersonalMemory
  created: boolean
  idempotentReplay: boolean
  requiresConfirmation?: boolean
}

export interface PersonalMemoryUpdateRequest {
  expectedRevision: string
  type?: PersonalMemoryType
  expiresAt?: string
  title?: string
  content?: string
  groupId?: number
}

export interface PersonalMemoryGroupRequest {
  projectCode?: string | null
  name: string
  kind?: PersonalMemoryGroupKind
}

export interface PersonalMemoryEraseAllRequest {
  expectedRevision: string
  confirmation: 'ERASE_ALL_PERSONAL_MEMORIES'
}

export interface PersonalMemoryEraseAllResult {
  status: string
  memoriesErased: number
  groupsErased: number
  erasedAt: string
  idempotent: boolean
  retainedDomains: string[]
}

/** The calls a memory page needs; the console and the employee portal each supply their own transport. */
export interface PersonalMemoryApi {
  controls?: MemoryControlsApi
  tree(): Promise<PersonalMemoryTree>
  list(params: PersonalMemoryListParams): Promise<PersonalMemoryPage>
  remember(data: PersonalMemoryRememberRequest): Promise<PersonalMemoryRememberResult>
  update(id: number, data: PersonalMemoryUpdateRequest): Promise<PersonalMemory>
  forget(id: number, expectedRevision: string): Promise<unknown>
  eraseAll(data: PersonalMemoryEraseAllRequest): Promise<PersonalMemoryEraseAllResult>
  createGroup(data: PersonalMemoryGroupRequest): Promise<PersonalMemoryGroup>
  updateGroup(id: number, data: { name?: string; kind?: PersonalMemoryGroupKind; expectedRevision: string }): Promise<PersonalMemoryGroup>
  deleteGroup(id: number, expectedRevision: string): Promise<unknown>
  addProject(projectCode: string): Promise<PersonalMemoryLayerView>
  /** Optional: only the console offers a JSON download. */
  exportJson?(): Promise<Blob>
}

export interface MemorySettings { readEnabled: boolean; writeEnabled: boolean; sharingEnabled: boolean }
export interface MemoryPreferences {
  account: string
  domain: string
  settings: MemorySettings
  sharedSystems?: SharedMemorySystem[]
  sharingUnavailable?: boolean
  proposals: Array<{ id: string; expiresAt: string; change: {
    operation: string; project?: string; previous?: string; previousProject?: string; groupName?: string; groupId?: number
    kind?: string; title?: string; content?: string; tags?: string[]; agentId?: string
  } }>
}
export interface MemoryErasePreview {
  account: string; domain: string; revision: string; groups: number; total: number; defaults: number
}
export type InputValue = string | boolean | number
export interface InputTarget {
  projectCode: string; sourceKind: string; sourceRef: string; environment: string
  fieldKey: string; label: string; bindingHash: string
}
export interface InputOption extends InputTarget { values: InputValue[] }
export interface InputItem extends InputTarget {
  // Expired settings retain their target and revision until the owner chooses again or removes them.
  id: number; revision: number; value: InputValue | null; enabled: boolean; expiresAt?: string | null
}
export interface MemoryControlsApi {
  preferences(): Promise<MemoryPreferences>
  configure(data: MemorySettings): Promise<MemorySettings>
  decide(id: string, confirm: boolean): Promise<{ state: string }>
  preview(): Promise<MemoryErasePreview>
  defaults(): Promise<{ items: InputItem[]; options: InputOption[]; unavailable?: boolean }>
  setDefault(data: { bindingHash: string; value: InputValue; enabled: boolean; revision: number; id?: number; expiresAt?: string }): Promise<InputItem>
  removeDefault(id: number, revision: number): Promise<unknown>
}
