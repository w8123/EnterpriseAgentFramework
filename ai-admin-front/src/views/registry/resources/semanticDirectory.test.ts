import { beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { flushPromises } from '@vue/test-utils'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { GlossaryEntry, SemanticCard } from '@/api/projectSemantics'
import { cardId, indexDirectory, readDirectory, useSemanticDirectory } from './semanticDirectory'
import { semanticInsights, searchInsights } from './semanticInsights'

const { getSemanticCards, getProjectSemantics } = vi.hoisted(() => ({ getSemanticCards: vi.fn(), getProjectSemantics: vi.fn() }))
vi.mock('@/api/projectSemantics', () => ({ getSemanticCards, getProjectSemantics }))
const row: BusinessResource = { subjectType: 'BUSINESS_METHOD', subjectId: 1, qualifiedName: 'shop:list', title: '滚动订单',
  status: 'ACCEPTED', primaryModuleKey: null, referenceModuleKeys: [], manual: false, revision: 1 }
const workspace: ResourceWorkspace = { projectCode: 'shop', projectId: 9, projectName: '商城', canManage: true, modules: [],
  resources: [row] }
const card: SemanticCard = { assetKind: 'BUSINESS_METHOD', qualifiedName: row.qualifiedName, humanLocked: true }
const product = { key: 'product', name: '产品', aliases: ['商品'], identifiers: [
  { key: 'id', name: '产品内码' }, { key: 'name', name: '检索名称', lookupOnly: true },
] }
const productId = { object: product.key, identifier: 'id' }
const first = { projectCode: 'shop', projectId: 9, revision: 7, page: 1, pageSize: 150, total: 151,
  cards: Array.from({ length: 150 }, (_, i) => ({ ...card, qualifiedName: 'shop:' + i })) }
const second = { ...first, page: 2, cards: [card] }
const scope = { workspace, rows: [row], scope: '~unassigned' }
beforeEach(() => { getSemanticCards.mockReset(); getProjectSemantics.mockReset() })

describe('project semantic directory', () => {
  it('reads the last page under the same project, formal scope and keyword before filtering by lock', async () => {
    getSemanticCards.mockResolvedValueOnce({ data: first }).mockResolvedValueOnce({ data: second })
    const snapshot = await readDirectory(scope, () => true, '票据')
    expect(getSemanticCards).toHaveBeenNthCalledWith(2, 'shop', {
      projection: 'directory', module: 'project-module:unclassified', keyword: '票据', page: 2, pageSize: 150,
    })
    expect(snapshot?.cards.size).toBe(151)
    const directory = indexDirectory([row], snapshot!)
    expect(directory.matches(row, 'locked')).toBe(true)
    expect(directory.matches(row, 'missing')).toBe(false)
    expect(directory.matches({ ...row, subjectType: 'HTTP_API' }, 'missing')).toBe(true)
    expect(directory.matches({ ...row, status: 'REMOVED' }, 'covered')).toBe(false)
  })
  it.each([{ revision: 8 }, { projectId: 10 }, { projectCode: 'other' }, { page: 1 }, { cards: [] },
    { cards: [first.cards[0]] }, { cards: [{ ...card, humanLocked: undefined }] }])('rejects mixed snapshots %o', async change => {
    getSemanticCards.mockResolvedValueOnce({ data: first }).mockResolvedValueOnce({ data: { ...second, ...change } })
    await expect(readDirectory(scope, () => true)).rejects.toThrow()
  })
  it('splits long names by encoded URL length and rejects inconsistent page labels', async () => {
    const rows = [1, 2].map(i => ({ ...row, subjectId: i, qualifiedName: 'shop:' + '商'.repeat(300) + i }))
    const batch = (i: number, revision: number) => ({ data: { ...first, revision, pageSize: 1, total: 1,
      cards: [{ ...card, qualifiedName: rows[i]!.qualifiedName }] } })
    getSemanticCards.mockResolvedValueOnce(batch(0, 7)).mockResolvedValueOnce(batch(1, 8))
    await expect(readDirectory(scope, () => true, undefined, rows)).rejects.toThrow()
    expect(getSemanticCards.mock.calls.map(call => call[1].qualifiedName)).toEqual(rows.map(item => [item.qualifiedName]))
    getSemanticCards.mockResolvedValueOnce(batch(1, 7))
    await expect(readDirectory(scope, () => true, undefined, [rows[0]!])).rejects.toThrow()
  })
  it.each([null, {}, [null], [{ object: 'product' }], [{ ...productId, identifier: 1 }],
    [{ ...productId, object: ' ' }], [{ ...productId, path: 'data.id' }]])('rejects malformed object pairs %j', async invalid => {
    for (const direction of ['acceptsObjects', 'providesObjects']) {
      getSemanticCards.mockResolvedValueOnce({ data: { ...first, total: 1, cards: [{ ...card, [direction]: invalid }] } })
      await expect(readDirectory(scope, () => true)).rejects.toThrow('Invalid semantic directory row')
    }
  })
  it('ignores late labels when the visible page changes and never queries an empty slice', async () => {
    let finish!: (response: unknown) => void
    const rows = ref([row])
    const effects = effectScope()
    try {
      getSemanticCards.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
        .mockResolvedValueOnce({ data: { ...first, pageSize: 1, total: 0, cards: [] } })
      const lookup = effects.run(() => useSemanticDirectory({ ...scope, tab: 'capabilities' }, () => '', () => rows.value))!
      rows.value = [{ ...row, qualifiedName: 'shop:next' }]
      await flushPromises()
      finish({ data: { ...first, pageSize: 1, total: 1, cards: [card] } })
      await flushPromises()
      expect(lookup.directory.value?.covered).toBe(0)
      expect(lookup.directory.value?.cardFor(row)).toBeUndefined()
      rows.value = []
      await flushPromises()
      expect(lookup.directory.value).toBeUndefined()
      expect(getSemanticCards).toHaveBeenCalledTimes(2)
    } finally { effects.stop() }
  })
  it('stops reading when a module has changed', async () => {
    let active = true
    getSemanticCards.mockImplementation(() => { active = false; return { data: first } })
    expect(await readDirectory(scope, () => active)).toBeUndefined()
    expect(getSemanticCards).toHaveBeenCalledTimes(1)
  })
  it.each([100, 3001, 10000])('limits an exact lookup among %d resources to named labels and a keyword page', async count => {
    vi.useFakeTimers()
    const effects = effectScope()
    const rows = Array.from({ length: count }, (_, n) => ({ ...row, subjectId: n + 1, qualifiedName: 'shop:' + (n + 1) }))
    const last = rows[count - 1]!
    const query = ref('first')
    try {
      getProjectSemantics.mockResolvedValue({ data: { projectCode: 'shop', projectId: 9, revision: 7, glossary: [] } })
      getSemanticCards.mockImplementation((_, q) => ({ data: { ...first, total: 1, pageSize: q.pageSize,
        cards: [{ ...card, qualifiedName: last.qualifiedName }] } }))
      const lookup = effects.run(() => useSemanticDirectory({ ...scope, rows, tab: 'capabilities' },
        () => query.value, () => [last]))!
      query.value = last.qualifiedName
      await vi.advanceTimersByTimeAsync(602)
      expect(getSemanticCards).toHaveBeenCalledTimes(2)
      expect(getSemanticCards.mock.calls.map(call => call[1].keyword || call[1].qualifiedName))
        .toEqual([last.qualifiedName, [last.qualifiedName]])
      expect(lookup.semanticMatch(last, query.value)).toBe(true)
      expect(lookup.semanticMatch(rows[0]!, query.value)).toBe(false)
    } finally { effects.stop(); vi.useRealTimers() }
  })

  it('keeps alias-only hits even when no local titles match and rejects an outdated dictionary', async () => {
    vi.useFakeTimers()
    const effects = effectScope()
    try {
      const data = { projectCode: 'shop', projectId: 9, revision: 7, glossary: [{ key: 'sale', term: '净销售额', aliases: ['实收'] }] }
      getProjectSemantics.mockResolvedValue({ data })
      getSemanticCards.mockImplementation((_, q) => ({ data: { ...first, total: q.keyword ? 0 : 1,
        cards: q.keyword ? [] : [{ ...card, termKeys: ['sale'] }] } }))
      const lookup = effects.run(() => useSemanticDirectory({ ...scope, tab: 'capabilities' }, () => '实收', () => []))!
      await vi.advanceTimersByTimeAsync(602)
      expect(lookup.semanticMatch(row, '实收')).toBe(true)
      getProjectSemantics.mockResolvedValue({ data: { ...data, revision: 8 } })
      lookup.reload()
      await vi.advanceTimersByTimeAsync(602)
      expect(lookup.directory.value).toBeUndefined()
      expect(lookup.error.value).toBeTruthy()
    } finally { effects.stop(); vi.useRealTimers() }
  })

  it.each(['商品', '产品内码', '产品'])('finds %s only on cards referencing that object and identifier', async keyword => {
    vi.useFakeTimers()
    const effects = effectScope()
    const unrelated = { ...row, qualifiedName: 'shop:other' }
    try {
      getProjectSemantics.mockResolvedValue({ data: { ...first, glossary: [], objects: [product] } })
      getSemanticCards.mockImplementation((_, q) => ({ data: { ...first, total: q.keyword ? 0 : 2, cards: q.keyword ? [] : [
        { ...card, acceptsObjects: [productId] }, { ...card, qualifiedName: unrelated.qualifiedName },
      ] } }))
      const lookup = effects.run(() => useSemanticDirectory({ ...scope, rows: [row, unrelated], tab: 'capabilities' },
        () => keyword, () => []))!
      await vi.advanceTimersByTimeAsync(602)
      expect(lookup.semanticMatch(row, keyword)).toBe(true)
      expect(lookup.semanticMatch(row, '检索名称')).toBe(false)
      expect(lookup.semanticMatch(unrelated, keyword)).toBe(false)
      expect(getProjectSemantics).toHaveBeenCalledTimes(1)
    } finally { effects.stop(); vi.useRealTimers() }
  })

  it('uses object labels without term references for multi-word searches of the full directory', async () => {
    const effects = effectScope()
    try {
      getProjectSemantics.mockResolvedValue({ data: { ...first, glossary: [], objects: [product] } })
      getSemanticCards.mockResolvedValue({ data: { ...first, total: 1, cards: [{ ...card, providesObjects: [productId] }] } })
      const lookup = effects.run(() => useSemanticDirectory({ ...scope, tab: 'capabilities' }, () => '商品 内码'))!
      await flushPromises()
      expect(lookup.semanticMatch(row, '商品 内码')).toBe(true)
    } finally { effects.stop() }
  })

  it('loads aliases only on demand and shares one verified glossary across searches', async () => {
    getSemanticCards.mockResolvedValue({ data: { ...first, total: 1, cards: [{ ...card, termKeys: ['sale'] }] } })
    getProjectSemantics.mockResolvedValue({ data: {
      projectCode: 'shop', projectId: 9, revision: 7, glossary: [{ key: 'sale', term: '净销售额', aliases: ['实收'] }],
    } })
    const search = ref('')
    const effects = effectScope()
    try {
      const lookup = effects.run(() => useSemanticDirectory({ ...scope, tab: 'capabilities' }, () => search.value))!
      await flushPromises()
      expect(getProjectSemantics).not.toHaveBeenCalled()
      search.value = '实收'
      await flushPromises()
      expect(lookup.semanticMatch(row, '实收')).toBe(true)
      search.value = ''
      await flushPromises()
      search.value = '净销售额'
      await flushPromises()
      expect(lookup.semanticMatch(row, '净销售额')).toBe(true)
      expect(getProjectSemantics).toHaveBeenCalledTimes(1)
    } finally { effects.stop() }
  })
  it('prefers stable keys across renames and flags stale paths without redirecting a missing page', () => {
    const page = { ...row, subjectType: 'PAGE' as const, qualifiedName: 'orders', title: '管理订单', routePattern: '/new' }
    const refs = { ...card, termKeys: ['sale', 'missing'], pageLocations: [
      { pageKey: 'orders', routePath: '/old' }, { pageKey: 'moved', routePath: '/new' }, { routePath: '/outside' },
    ] }
    const directory = indexDirectory([row, page], { revision: 8, cards: new Map([[cardId(card), refs]]) })
    const terms: GlossaryEntry[] = [{ key: 'sale', term: '新口径', aliases: ['新名称'], category: 'METRIC' }]
    const insights = semanticInsights(directory, [row, page], terms, '', { objects: [], disputes: [] })
    expect(insights.topics.get('term:sale')?.title).toBe('新口径')
    expect(insights.topics.get('term:sale')?.pages.size).toBe(1)
    expect(searchInsights('新名称', 'topics', terms, insights)).toHaveLength(1)
    expect(insights.issues).toHaveLength(1)
    for (const value of ['missing', '/old → /new', 'moved', '/outside']) expect(insights.issues[0].reason).toContain(value)
  })

  it('groups identifiers by visible capability and flags only open disputes and unregistered references', () => {
    const consumer = { ...row, subjectId: 2, qualifiedName: 'shop:stock', title: '查库存' }
    const retired = { ...row, subjectId: 3, qualifiedName: 'shop:old', title: '旧查询', status: 'ARCHIVED' }
    const rows = [row, consumer, retired]
    const cards = [
      { ...card, providesObjects: [productId, { ...productId, identifier: 'name' }, productId] },
      { ...card, qualifiedName: consumer.qualifiedName, acceptsObjects: [productId, { ...productId, identifier: 'bad' },
        { ...productId, object: 'unknown' }] },
      { ...card, qualifiedName: retired.qualifiedName, providesObjects: [productId] },
      { ...card, qualifiedName: 'shop:hidden', acceptsObjects: [productId] },
    ]
    const directory = indexDirectory(rows, { revision: 7, cards: new Map(cards.map(item => [cardId(item), item])) })
    const dispute = { id: 'type', title: '传参', question: '选择哪个标识', options: [] }
    const insights = semanticInsights(directory, rows, [], 'goods', { objects: [product], disputes: [
      { ...dispute, status: 'OPEN', qualifiedNames: [row.qualifiedName] },
      { ...dispute, id: 'old', status: 'RESOLVED', qualifiedNames: [consumer.qualifiedName] },
      { ...dispute, id: 'other', status: 'OPEN' },
    ] })
    const linked = insights.objects.get(product.key)!
    expect(insights).toMatchObject({ hidden: 1, linkedCount: 2, suspendedCount: 1 })
    expect(linked.providers.size).toBe(1)
    expect(linked.consumers.size).toBe(1)
    expect(linked.providers.get(row)?.suspended).toBe(true)
    expect(linked.providers.get(row)?.identifiers).toEqual(new Set(product.identifiers))
    expect(linked.consumers.get(consumer)?.suspended).toBe(false)
    for (const query of ['查库存', '滚动订单', '产品', '商品', '检索名称', 'shop:stock', 'id'])
      expect(searchInsights(query, 'objects', [], insights)).toHaveLength(1)
    for (const query of ['shop:hidden', '旧查询']) expect(searchInsights(query, 'objects', [], insights)).toHaveLength(0)
    for (const query of ['暂停自动绑定', 'product.bad', 'unknown']) expect(searchInsights(query, 'issues', [], insights)).toHaveLength(1)
  })

  it('deduplicates explicit terms and page locations, retaining ambiguous aliases separately', () => {
    const glossary: GlossaryEntry[] = [
      { key: 'sale', term: '销售额', category: 'METRIC', aliases: ['成交额', '总额'] },
      { key: 'cost', term: '成本', category: 'METRIC', aliases: ['总额'] },
    ]
    const api: BusinessResource = { ...row, subjectType: 'HTTP_API', qualifiedName: 'shop:estimate' }
    const page: BusinessResource = { ...row, subjectType: 'PAGE', qualifiedName: 'sale.list', title: '销售订单', routePattern: '/sale' }
    const cards: SemanticCard[] = [
      { ...card, coveredMetrics: ['销售额', '成交额', '总额'], pageLocations: [{ pageKey: page.qualifiedName }, { routePath: '/sale' }] },
      { ...card, assetKind: 'HTTP_API', qualifiedName: api.qualifiedName, coveredMetrics: ['成交额'],
        pageLocations: [{ pageKey: 'unknown', routePath: '/sale' }] },
    ]
    const rows = [row, api, page]
    const index = indexDirectory(rows, { revision: 2, cards: new Map(cards.map(c => [cardId(c), c])) })
    const insights = semanticInsights(index, rows, glossary, '', { objects: [], disputes: [] })
    const sale = insights.topics.get('term:sale')!
    expect(sale.pages.size).toBe(1)
    expect(sale.capabilities.size).toBe(2)
    expect(insights.topics.get('metric:总额')?.term).toBeUndefined()
    expect(insights.issues).toHaveLength(1)
    expect(insights.issues[0].row).toBe(api)
    expect(searchInsights('/sale', 'topics', glossary, insights)).toHaveLength(2)
    expect(searchInsights('成本', 'rules', glossary, insights)).toHaveLength(1)
  })
})
