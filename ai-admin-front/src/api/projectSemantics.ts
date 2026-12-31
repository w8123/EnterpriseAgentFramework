import { controlRequest } from './request'

export interface BusinessDomain {
  key: string
  name: string
  status: 'CONNECTED' | 'UNCONNECTED'
  summary?: string
  pageRoutes?: string[]
  pageKeys?: string[]
}

export type CodeMap = Record<string, string>
export interface GlossaryEntry {
  key: string
  term: string
  category: 'DIMENSION' | 'METRIC' | 'STATUS' | 'RULE'
  aliases?: string[]
  definition?: string
  codeMapping?: CodeMap | string
  unit?: string
  measureKind?: 'FLOW' | 'STOCK' | 'RATIO'
  changeMode?: 'PERCENTAGE_POINT' | 'RELATIVE_PERCENT' | 'ABSOLUTE'
  polarity?: 'HIGHER_BETTER' | 'LOWER_BETTER' | 'NEUTRAL'
  objectKeys?: string[]
  targetTermKey?: string
  evidence?: Evidence[]
  humanLocked?: boolean
}

export type Evidence = string | { path: string; repo?: string; symbol?: string; lines?: string | number | number[] }
export interface ObjectIdentifier {
  key: string
  name: string
  description?: string
  lookupOnly?: boolean
}

export interface BusinessObject {
  key: string
  name: string
  aliases?: string[]
  domainKey?: string
  summary?: string
  identifiers: ObjectIdentifier[]
  perspectives?: Array<{ key: string; name: string; aliases?: string[]; metricKeys: string[]; evidence?: Evidence[] }>
  humanLocked?: boolean
}

export interface ObjectReference {
  object: string
  identifier: string
}

export interface SemanticAcceptBinding extends ObjectReference {
  parameter: string
  multiple?: boolean
  relation?: 'IDENTIFIER' | 'SCOPED_LINK'
  condition?: string
  evidence?: Evidence[]
}

export interface SemanticProvideBinding extends ObjectReference {
  path: string
  labelPath?: string
  whenField?: string
  whenValue?: string | number | boolean
  evidence?: Evidence[]
}

export interface SemanticUsage {
  key: string
  title: string
  description?: string
  aliases?: string[]
  fixedArgs?: Record<string, string | number | boolean>
  requiredArgs?: string[]
  evidence?: Evidence[]
  contractHash?: string
  accepts?: SemanticAcceptBinding[]
  provides?: SemanticProvideBinding[]
}

export interface SemanticDispute {
  id: string
  module?: string
  title: string
  question: string
  options: Array<{ key: string; label: string; effect?: string }>
  recommendedOption?: string
  status: 'OPEN' | 'RESOLVED'
  selectedOption?: string
  resolutionNote?: string | null
  resolvedBy?: number
  resolvedAtMs?: number
  glossaryKey?: string
  qualifiedNames?: string[]
  evidence?: Evidence[]
}

export interface ArgumentHint {
  name: string
  termKey?: string
  description?: string
  required?: boolean
  fixedValue?: string | number | boolean
  codeMap?: CodeMap
}
export interface PageLocation {
  pageKey?: string
  routePath?: string
  breadcrumb?: string | string[]
  cardTitle?: string
  operationGuide?: string
}
export interface FieldSemantics {
  path: string
  label?: string
  unit?: string
  note?: string
  object?: string
  granularity?: string
  termKey?: string
  timeGrain?: 'DAY' | 'MONTH' | 'QUARTER' | 'YEAR'
  timeScope?: 'PERIOD' | 'CUMULATIVE' | 'END' | 'ROLLING'
  timePath?: string
  timeArg?: string
  labelPath?: string
  scopePath?: string
  reasonPath?: string
  evidence?: Evidence[]
}
export interface SemanticCard {
  qualifiedName: string
  assetKind: 'BUSINESS_METHOD' | 'HTTP_API'
  revision?: number
  humanLocked?: boolean
  domainKey?: string | null
  domainName?: string | null
  summary?: string
  termKeys?: string[]
  coveredMetrics?: string[]
  argHints?: ArgumentHint[]
  fieldSemantics?: FieldSemantics[]
  usages?: SemanticUsage[]
  accepts?: SemanticAcceptBinding[]
  provides?: SemanticProvideBinding[]
  ioContractHash?: string
  acceptsObjects?: ObjectReference[]
  providesObjects?: ObjectReference[]
  caveats?: string[]
  pageLocations?: PageLocation[]
  evidence?: Evidence[]
}

export interface RegisteredPage {
  pageKey: string
  title: string
  routePattern?: string | null
}

export interface DisplayBinding {
  qualifiedName: string
  assetKind?: SemanticCard['assetKind']
  usageKey?: string
  path: string
  contractHash?: string
  basisHash?: string
  parameters?: Array<{ name: string; source: 'USER' | 'PAGE' | 'TIME' | 'FIXED' | 'UPSTREAM' | 'DEFAULT'; description?: string }>
  evidence?: Evidence[]
}

export interface DisplayItem {
  key: string
  title: string
  module?: string
  batch?: string
  purpose: 'VALUE' | 'TREND' | 'LIST' | 'SUMMARY' | 'YOY' | 'MOM' | 'TARGET'
  status: 'PENDING' | 'UNMAPPED' | 'COMPUTED' | 'MOCK' | 'STATIC' | 'CONFLICT' | 'MAPPED' | 'STALE'
  statusReason?: string
  pageKey?: string
  pageTitle?: string
  routePath?: string
  component?: string
  termKey?: string
  object?: string
  unit?: string
  aggregation?: string
  scope?: string
  transform?: 'IDENTITY' | 'PERCENT' | 'FORMULA'
  formula?: string
  sourceRevision?: string
  humanLocked?: boolean
  evidence?: Evidence[]
  bindings?: DisplayBinding[]
}

export type DisplayChange = DisplayItem | { key: string; deleted: true } | { key: string; humanLocked: boolean }
export interface DisplayReceipt {
  revision: number
  changed: boolean
  updatedDisplayKeys?: string[]
  deletedDisplayKeys?: string[]
  skippedLockedDisplayItems?: string[]
  displayItems?: DisplayItem[]
}

export function updateDisplayItems(projectCode: string, expectedRevision: number, displayItems: DisplayChange[], preview: boolean) {
  return controlRequest.put<DisplayReceipt>(`/api/registry/projects/${encodeURIComponent(projectCode)}/semantics/glossary`,
    { expectedRevision, displayItems, preview }, { errorFeedback: 'local' })
}

export interface ProjectSemantics {
  projectId: number
  projectCode: string
  revision: number
  domains: BusinessDomain[]
  registeredPages?: RegisteredPage[]
  displayItems?: DisplayItem[]
  displayCoverage?: { known?: boolean; total: number; mapped: number; distinctMetrics: number; stale: number; conflicts: number }
  displayIndex?: {
    projectId: number
    revision: number
    byTerm: Record<string, string[]>
    byCapability: Record<string, string[]>
    byField: Record<string, Record<string, string[]>>
  }
  glossary: GlossaryEntry[]
  objects: BusinessObject[]
  disputes: SemanticDispute[]
  cardCount: number
  lockedCardCount: number
  openDisputeCount: number
}

interface SemanticReceipt {
  revision: number
  changed: boolean
  updatedCards: number
  skippedLockedCards: string[]
}

export function getProjectSemantics(projectCode: string) {
  return controlRequest.get<ProjectSemantics>(`/api/registry/projects/${encodeURIComponent(projectCode)}/semantics`,
    { errorFeedback: 'local' })
}

interface SemanticCardQuery {
  qualifiedName?: string | string[]; module?: string; keyword?: string; page?: number; pageSize?: number
  projection?: 'directory'
}

type CardPage<T> = T & { cards: SemanticCard[]; total: number; page: number; pageSize: number }
export function getSemanticCards<Q extends SemanticCardQuery>(projectCode: string, params: Q) {
  type Metadata = Q extends { projection: 'directory' } ? Pick<ProjectSemantics, 'projectId' | 'projectCode' | 'revision'> : ProjectSemantics
  return controlRequest.get<CardPage<Metadata>>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/semantics/cards`,
    { params, paramsSerializer: { indexes: null }, errorFeedback: 'local' })
}

export function saveSemanticCard(projectCode: string, card: SemanticCard) {
  return controlRequest.put<SemanticReceipt>(`/api/registry/projects/${encodeURIComponent(projectCode)}/semantics/cards`,
    card, { errorFeedback: 'local' })
}

export function saveProjectGlossary(projectCode: string, patch: Partial<Pick<ProjectSemantics, 'domains' | 'glossary' | 'objects'>>) {
  return controlRequest.put<SemanticReceipt>(`/api/registry/projects/${encodeURIComponent(projectCode)}/semantics/glossary`,
    patch, { errorFeedback: 'local' })
}

export function resolveSemanticDispute(projectCode: string, disputeId: string, decision: {
  selectedOption: string; resolutionNote?: string; qualifiedNames?: string[]; glossaryEntry?: GlossaryEntry
  expectedRevision?: number
}) {
  return controlRequest.post<SemanticDispute>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/semantics/disputes/${encodeURIComponent(disputeId)}/resolve`,
    decision, { errorFeedback: 'local' })
}
