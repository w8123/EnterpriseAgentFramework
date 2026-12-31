import { computed, ref, shallowRef, watch } from 'vue'
import { getProjectSemantics, getSemanticCards, type ProjectSemantics, type SemanticCard } from '@/api/projectSemantics'
import { semanticBatches } from '@/components/semantics/semanticBatches'
import { termLabel } from '@/components/semantics/semanticReferences'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import { isCurrentResource, projectError, UNASSIGNED } from './resourceModel'

export const semanticFilters = { missing: '缺少语义', covered: '已登记', registered: '允许 AI 更新', locked: '人工锁定' }
export const cardId = (card: SemanticCard) => card.assetKind + '/' + card.qualifiedName
const assetId = (row: BusinessResource) => row.subjectType + '/' + row.qualifiedName
export const retired = (row: BusinessResource) =>
  ['REMOVED', 'SOURCE_MISSING', 'MISSING', 'ARCHIVED'].includes(row.status) || row.sourceAvailability === 'SOURCE_MISSING'

interface Scope { workspace: ResourceWorkspace; scope: string; rows: BusinessResource[] }
type Snapshot = { revision: number; cards: Map<string, SemanticCard>; searched?: Snapshot; labels?: ReturnType<typeof searchLabels> }
const directoryPageSize = 150

function validReferences(value: unknown) {
  return value === undefined || (Array.isArray(value) && value.every(pair => pair && Object.keys(pair).length === 2
    && typeof pair.object === 'string' && pair.object.trim() && typeof pair.identifier === 'string' && pair.identifier.trim()))
}

function searchLabels(data: ProjectSemantics) {
  const terms = new Map(data.glossary.map(entry => [entry.key, termLabel(entry)]))
  const objects = new Map<string, string>()
  for (const object of data.objects ?? []) {
    for (const id of object.identifiers) {
      objects.set(object.key + '\0' + id.key, [object.name, object.key, ...object.aliases ?? [], id.name, id.key].join(' '))
    }
  }
  return { terms, objects }
}

// A page of labels uses exact names. Coverage and semantic filters require a complete scope.
// Only publish a snapshot after every response has been checked against the same project and revision.
export async function readDirectory({ workspace, scope }: Scope, active: () => boolean, keyword?: string, visible?: BusinessResource[]) {
  const module = scope ? 'project-module:' + (scope === UNASSIGNED ? 'unclassified' : scope) : undefined
  const { projectCode, projectId } = workspace
  const batches = visible && semanticBatches(visible.map(({ qualifiedName }) => ({ projectCode, qualifiedName })))
  const cards = new Map<string, SemanticCard>()
  let revision: number | undefined
  let total: number | undefined

  async function load(index: number) {
    const names = batches?.[index]?.names
    const page = names ? 1 : index + 1
    const pageSize = names?.length ?? directoryPageSize
    const { data } = await getSemanticCards(projectCode, { projection: 'directory', module, keyword, page, pageSize,
      ...(names && { qualifiedName: names }) })
    if (data.projectCode !== projectCode || data.projectId !== projectId || !Number.isSafeInteger(data.revision) ||
      !Number.isSafeInteger(data.total) || data.total < 0 || data.page !== page || data.pageSize !== pageSize ||
      !Array.isArray(data.cards) || data.cards.length !== Math.min(pageSize, data.total - (page - 1) * pageSize) ||
      (names && (data.total > names.length || data.cards.some(card => !names.includes(card.qualifiedName))))) {
      throw new Error('Inconsistent semantic directory')
    }
    return data
  }

  // First read determines the full directory size. Named batches already have a bounded request count.
  let count = batches?.length ?? 1
  for (let start = 0; start < count;) {
    if (!active()) return
    const results = await Promise.all(Array.from({ length: Math.min(4, count - start) }, (_, i) => load(start + i)))
    if (!active()) return
    start += results.length
    for (const data of results) {
      revision ??= data.revision
      if (!batches) {
        total ??= data.total
        count = Math.ceil(total / directoryPageSize)
      }
      if (data.revision !== revision || (total !== undefined && data.total !== total)) throw new Error('Inconsistent semantic snapshot')
      for (const card of data.cards) {
        if (!card.qualifiedName || !['HTTP_API', 'BUSINESS_METHOD'].includes(card.assetKind) || cards.has(cardId(card))
          || typeof card.humanLocked !== 'boolean' || (card.coveredMetrics && !Array.isArray(card.coveredMetrics))
          || (card.termKeys && (!Array.isArray(card.termKeys) || card.termKeys.some(key => typeof key !== 'string')))
          || !validReferences(card.acceptsObjects) || !validReferences(card.providesObjects)
          || (card.pageLocations && !Array.isArray(card.pageLocations))) throw new Error('Invalid semantic directory row')
        cards.set(cardId(card), card)
      }
    }
  }
  if (revision !== undefined) {
    const removedKeys = new Set(
      workspace.resources.filter(row => !isCurrentResource(row)).map(row => row.subjectType + '/' + row.qualifiedName),
    )
    for (const row of workspace.resources) {
      if (isCurrentResource(row)) removedKeys.delete(row.subjectType + '/' + row.qualifiedName)
    }
    for (const [id, card] of cards) {
      if (removedKeys.has(card.assetKind + '/' + card.qualifiedName)) cards.delete(id)
    }
    return { revision, cards }
  }
}

export function indexDirectory(rows: BusinessResource[], snapshot: Snapshot) {
  const capabilities = rows.filter(row => row.subjectType !== 'PAGE' && isCurrentResource(row))
  const owners = new Map(capabilities.map(row => [assetId(row), row]))
  const cardFor = (row: BusinessResource) => isCurrentResource(row) ? snapshot.cards.get(assetId(row)) : undefined
  const current = capabilities.filter(row => !retired(row))
  const covered = current.filter(cardFor)
  const entries = [...snapshot.cards.values()].map(card => ({ card, row: owners.get(cardId(card)) }))
  return { revision: snapshot.revision, entries, cardFor, total: current.length, covered: covered.length, excluded: capabilities.length - current.length,
    matches(row: BusinessResource, filter: string) {
      if (retired(row)) return false
      const card = cardFor(row)
      if (!card) return filter === 'missing'
      return filter === 'covered' || filter === (card.humanLocked ? 'locked' : 'registered')
    },
  }
}
export type SemanticDirectory = ReturnType<typeof indexDirectory>

// A small local match set only needs its own labels plus the server's full-text hits.
// Aliases and the current titles/routes of linked pages are outside the indexed card text.
async function searchDirectory(props: Scope, active: () => boolean, keyword: string, local: BusinessResource[], metadataFor: typeof getProjectSemantics) {
  const [searched, labels, metadata] = await Promise.all([
    readDirectory(props, active, keyword),
    local.length ? readDirectory(props, active, undefined, local) : undefined,
    metadataFor(props.workspace.projectCode),
  ])
  if (!active() || !searched) return
  const { data } = metadata
  const { revision } = searched
  if (data.projectCode !== props.workspace.projectCode || data.projectId !== props.workspace.projectId ||
      revision !== data.revision || (labels && labels.revision !== revision)) throw new Error('Stale semantic search')
  const term = keyword.toLowerCase()
  const dictionary = searchLabels(data)
  if ([...dictionary.terms.values(), ...dictionary.objects.values()].some(label => label.toLowerCase().includes(term)) ||
      props.workspace.resources.some(row => row.subjectType === 'PAGE' && !retired(row) &&
        [row.title, row.routePattern].some(text => text?.toLowerCase().includes(term)))) {
    const all = await readDirectory(props, active)
    if (!active() || !all) return
    if (all.revision !== revision) throw new Error('Stale semantic directory')
    return { ...all, searched, labels: dictionary }
  }
  return { revision, cards: new Map([...(labels?.cards ?? []), ...searched.cards]), searched, labels: dictionary }
}

export function useSemanticDirectory(props: Scope & { tab: string }, search: () => string,
  visible?: () => BusinessResource[] | undefined, metadataFor = getProjectSemantics) {
  const error = ref('')
  const loading = ref(false)
  const version = ref(0)
  const snapshot = shallowRef<Snapshot>()
  const subset = computed(() => props.tab === 'capabilities' ? visible?.() : undefined)
  const query = computed(() => props.tab === 'capabilities' && subset.value ? search() : '')
  const directory = computed(() => snapshot.value && indexDirectory(subset.value ?? props.rows, snapshot.value))
  const reload = () => { version.value++ }
  watch([() => props.workspace, () => props.scope, () => props.tab, version, subset, query], async (_, __, cleanup) => {
    let active = true
    cleanup(() => { active = false })
    snapshot.value = undefined
    error.value = ''
    loading.value = false
    if (!['semantics', 'capabilities'].includes(props.tab) || (subset.value?.length === 0 && !query.value)) return
    loading.value = true
    try {
      if (query.value) {
        await new Promise(resolve => setTimeout(resolve, 300))
        if (!active) return
      }
      const result = query.value && subset.value
        ? await searchDirectory(props, () => active, query.value, subset.value, metadataFor)
        : await readDirectory(props, () => active, undefined, subset.value)
      if (active) snapshot.value = result
    } catch (cause) {
      if (active) error.value = projectError(cause, '语义状态未能完整读取，请刷新重试。')
    } finally { if (active) loading.value = false }
  }, { immediate: true })

  // Load the dictionary once per directory, only if a user searches linked terms.
  const labels = shallowRef<ReturnType<typeof searchLabels>>()
  const termError = ref('')
  let resolvedTerms: Snapshot | undefined
  watch([snapshot, () => !!search()], async ([source, querying], _, cleanup) => {
    if (source && source === resolvedTerms) return
    let active = true
    cleanup(() => { active = false })
    labels.value = undefined
    termError.value = ''
    resolvedTerms = undefined
    if (!source || !querying || props.tab !== 'capabilities' ||
      ![...source.cards.values()].some(card => card.termKeys?.length || card.acceptsObjects?.length || card.providesObjects?.length)) return
    if (source.labels) {
      labels.value = source.labels
      resolvedTerms = source
      return
    }
    try {
      const { data } = await metadataFor(props.workspace.projectCode)
      if (!active) return
      if (data.revision !== source.revision || data.projectId !== props.workspace.projectId ||
        data.projectCode !== props.workspace.projectCode) throw new Error('Stale glossary')
      labels.value = searchLabels(data)
      resolvedTerms = source
    } catch { if (active) termError.value = '项目词典更新未确认，词条和业务对象搜索可能不完整，请刷新。' }
  })
  const pages = computed(() => new Map(props.workspace.resources
    .filter(row => row.subjectType === 'PAGE' && !retired(row)).map(row => [row.qualifiedName, row])))
  // Full text includes field hints, evidence and caveats omitted from the compact projection.
  const hits = shallowRef<Snapshot>()
  const searching = ref(false)
  const searchError = ref('')
  watch([search, snapshot], ([keyword, source], _, cleanup) => {
    hits.value = undefined
    searchError.value = ''
    searching.value = false
    if (!source || props.tab !== 'capabilities' || !keyword || keyword.length > 120) return
    if (source.searched) { hits.value = source.searched; return }
    let active = true
    searching.value = true
    const timer = setTimeout(async () => {
      try {
        const result = await readDirectory(props, () => active, keyword)
        if (!active) return
        if (result?.revision !== source.revision) throw new Error('Stale semantic search')
        hits.value = result
      } catch (cause) {
        if (active) searchError.value = projectError(cause, '语义全文搜索未完成，当前仅显示本地匹配结果。')
      } finally { if (active) searching.value = false }
    }, 300)
    cleanup(() => { active = false; clearTimeout(timer) })
  })
  function semanticMatch(row: BusinessResource, keyword: string) {
    const card = directory.value?.cardFor(row)
    if (!card || !keyword) return false
    if (hits.value?.cards.has(cardId(card))) return true
    const text = [row.title, row.qualifiedName, row.methodDescription, card.domainName, card.summary,
      ...card.coveredMetrics ?? [], ...card.termKeys?.map(key => labels.value?.terms.get(key) ?? key) ?? [],
      ...[...card.acceptsObjects ?? [], ...card.providesObjects ?? []].map(({ object, identifier }) =>
        labels.value?.objects.get(object + '\0' + identifier) ?? object + ' ' + identifier),
      ...card.pageLocations?.flatMap(p => {
        const page = p.pageKey && pages.value.get(p.pageKey)
        return [p.pageKey, page ? page.routePattern : p.routePath, page ? page.title : '', p.cardTitle]
      }) ?? []]
      .join(' ').toLowerCase()
    return keyword.toLowerCase().split(/\s+/).every(term => text.includes(term))
  }
  return { directory, error, loading, reload, searching,
    searchError: computed(() => searchError.value || (search() && termError.value)), semanticMatch }
}
