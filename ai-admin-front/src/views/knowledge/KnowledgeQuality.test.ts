import { describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import Retrieval from './KnowledgeRetrievalTab.vue'
import Hits from './KnowledgeHitsTab.vue'
import Drawer from './KnowledgeEvidenceDrawer.vue'
import { getFileChunks, retrievalTest, updateChunk } from '@/api/knowledge'
import type { ChunkDetail, KnowledgeBase, RetrievalTestResponse } from '@/types/knowledge'
import { missedQueries, compareImport, evaluateCase, hasGap, joinHanGaps, parseCases, retrievalState, settingsOf } from './knowledgeQuality'

vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/api/import', () => ({ getDocumentImportJob: vi.fn(async () => ({ data: {} })) }))
vi.mock('@/api/knowledge', () => ({
  retrievalTest: vi.fn(), getFileChunks: vi.fn(), updateChunk: vi.fn(),
  getKnowledgeHitLogs: vi.fn(async () => ({ data: [] })),
  getKnowledgeOpsDashboard: vi.fn(async () => ({ data: { hotChunks: [{ content: '已被命中的段落', hitCount: 2 }], zeroHitChunks: [] } })),
}))
const options = {
  props: { kbCode: 'kb', kb: { code: 'kb', chunkCount: 1, searchMode: 'hybrid', topK: 5, similarityThreshold: .5 } as KnowledgeBase },
  global: { plugins: [ElementPlus], stubs: { RouterLink: true, AppDrawer: { template: '<div><slot/><slot name="footer"/></div>' } } },
}
function response(content: string, score = .8) {
  return { data: { items: [{ content, fileName: '通知.pdf', fileId: 'f', chunkDbId: 1, chunkIndex: 0, score }],
    totalResults: 1, costMs: 5 } } as never
}
async function submit(w: ReturnType<typeof mount>, query: string) {
  await w.get('textarea').setValue(query)
  await w.get('textarea').trigger('keydown', { key: 'Enter', ctrlKey: true })
  await flushPromises()
}
describe('retrieval verification', () => {
  it('does not classify an outage as missing evidence, and can retry', async () => {
    const w = mount(Retrieval, options)
    vi.mocked(retrievalTest).mockResolvedValueOnce({ data: { items: [], diagnostics: { failedKnowledgeBaseCount: 1 } } } as never)
    await submit(w, '班车')
    expect(w.text()).toContain('检索服务暂不可用')
    expect(w.text()).not.toContain('没有命中')
    vi.mocked(retrievalTest).mockResolvedValueOnce(response('班车案例', 1.52))
    await w.findAll('button').find(b => b.text() === '重试检索')!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('排序分 1.520')
    expect(w.text()).not.toContain('152.0%')
    w.unmount()
  })
  it('binds source navigation to the latest question, even with late responses', async () => {
    const w = mount(Retrieval, options)
    let finish!: (result: never) => void
    vi.mocked(retrievalTest).mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
      .mockResolvedValueOnce(response('测温仪'))
    await submit(w, '班车')
    await submit(w, '设备')
    finish(response('旧结果'))
    await flushPromises()
    expect(w.text()).toContain('测温仪')
    expect(w.text()).not.toContain('旧结果')
    await w.findAll('button').find(b => b.text() === '定位与修订')!.trigger('click')
    expect(w.emitted('inspect')?.[0][0]).toMatchObject({ query: '设备', fileId: 'f', chunkId: 1 })
    w.unmount()
  })
  it('does not submit during IME composition and sends only temporary overrides', async () => {
    const w = mount(Retrieval, options)
    vi.mocked(retrievalTest).mockClear().mockResolvedValueOnce(response('临时'))
    await w.get('textarea').setValue('组词')
    await w.get('textarea').trigger('keydown', { key: 'Enter', ctrlKey: true, isComposing: true })
    expect(retrievalTest).not.toHaveBeenCalled()
    w.vm.applyTrial({ splitType: 'FIXED', chunkSize: 500, chunkOverlap: 50, searchMode: 'keyword', topK: 2 })
    await submit(w, '设备')
    expect(retrievalTest).toHaveBeenCalledWith(expect.objectContaining({ topK: 2, searchMode: 'keyword', recordHit: false }))
    w.unmount()
  })
  it('distinguishes all chunks hit from an empty library', async () => {
    const w = mount(Hits, options)
    await flushPromises()
    expect(w.text()).toContain('所有段落都被命中过')
    expect(w.text()).not.toContain('还没有入库段落')
    w.unmount()
  })
  it('keeps the draft on failure and retests only after the revision commits', async () => {
    const row = { id: 8, fileId: 'f', chunkIndex: 0, enabled: 1, content: '银 杏广场', vectorId: 'v1' }
    vi.mocked(getFileChunks).mockResolvedValueOnce({ data: [row] } as never)
    vi.mocked(updateChunk).mockRejectedValueOnce(new Error()).mockResolvedValueOnce({ data: { ...row, content: '银杏广场', vectorId: 'v2' } } as never)
    const w = mount(Drawer, { global: options.global, props: { kbCode: 'kb', canWrite: true, target: {
      fileId: 'f', chunkId: 8, importJobId: 'job', query: '银杏', vectorId: 'v1',
    } } })
    await flushPromises()
    const click = async (text: string) => {
      await w.findAll('button').find(b => b.text() === text)!.trigger('click')
      await flushPromises()
    }
    await click('合并断词')
    await click('保存并复测')
    expect(w.emitted('verify')).toBeUndefined()
    expect(w.get('textarea').element.value).toBe('银杏广场')
    await click('保存并复测')
    expect(updateChunk).toHaveBeenCalledWith('f', 8, expect.objectContaining({ content: '银杏广场', expectedVectorId: 'v1' }))
    expect(w.emitted('verify')).toEqual([['银杏', true]])
    w.unmount()
  })
  it('counts duplicate paragraphs, disabled text and possible OCR gaps separately', () => {
    const before = [{ content: '甲', enabled: 1 }, { content: '甲', enabled: 0 }, { content: '乙', enabled: 1 }] as ChunkDetail[]
    const next = [{ content: '甲' }, { content: '丙' }]
    const diff = compareImport(before, next)
    expect(diff.added).toEqual([{ content: '丙' }])
    expect(diff.removed).toHaveLength(2)
    expect(diff.disabled).toEqual([before[1]])
    expect(hasGap('银 杏', 'TABLE')).toBe(false)
    expect(joinHanGaps('A B 310 号 银 杏\n东 门')).toBe('A B 310 号银杏\n东门')
  })
  it('keeps service failure separate from a correct empty result in imported test cases', () => {
    const [test] = parseCases(JSON.stringify([{ query: '周五', expectation: 'empty' }]))
    const data = { items: [], diagnostics: { knowledgeBaseCount: 2, failedKnowledgeBaseCount: 1 } } as unknown as RetrievalTestResponse
    expect(retrievalState(data)).toBe('partial')
    expect(evaluateCase(test, data)).toBe('服务异常')
    expect(evaluateCase(test, { ...data, diagnostics: {} })).toBe('符合预期')
    expect(() => parseCases('[{"query":"x","expectation":"source"}]')).toThrow()
    expect(settingsOf({ chunkSize: 500, chunkOverlap: 0, splitType: 'FIXED', vectorWeight: 1, keywordWeight: 1 }).vectorWeight).toBe(.5)
  })
})

it('groups only explicit misses and keeps remote hits and unavailable paragraphs out of the count', () => {
  const row = { id: 1, createTime: '2026-01-01', queryText: ' 班车 ', score: 0 }
  expect(missedQueries([row, { ...row, queryText: '班车' }, { ...row, searchMode: 'external' },
    { ...row, chunkId: 5 }, { ...row, score: undefined }, { ...row, queryText: '设备' }]))
    .toEqual([{ query: '班车', count: 2 }, { query: '设备', count: 1 }])
})

it('copies only the released retrieval parameters and leaves execution and logging explicit', async () => {
  const wrapper = mount(Retrieval, options)
  vi.mocked(retrievalTest).mockReset().mockResolvedValueOnce(response('班车'))
  wrapper.vm.applyWorkflow('政策问答', { version: 'v3', nodeId: 'search', topK: 9, similarityThreshold: 0, rerankEnabled: false })
  await flushPromises()
  expect(wrapper.text()).toContain('政策问答 v3 / search')
  expect(wrapper.text()).toContain('从节点复制条数、下限、重排')
  expect(retrievalTest).not.toHaveBeenCalled()
  await submit(wrapper, '班车')
  expect(retrievalTest).toHaveBeenCalledWith(expect.objectContaining({ query: '班车', topK: 9, scoreThreshold: 0, recordHit: false }))
  wrapper.unmount()
})

it('protects unexported questions and compares rounds without recording a batch as production traffic', async () => {
  const wrapper = mount(Retrieval, options)
  const button = (name: string) => wrapper.findAll('button').find(b => b.text().trim() === name)!
  expect(wrapper.vm.dirty).toBe(false)
  await wrapper.get('textarea').setValue('班车')
  await button('加入题集').trigger('click')
  await flushPromises()
  expect(wrapper.vm.dirty).toBe(true)
  vi.mocked(retrievalTest).mockReset().mockResolvedValueOnce(response('班车')).mockResolvedValueOnce({
    data: { items: [], costMs: 12, diagnostics: { failedKnowledgeBaseCount: 1 } },
  } as never)
  await button('验证 1 题').trigger('click')
  await flushPromises()
  await button('验证 1 题').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('上轮')
  expect(wrapper.text()).toContain('服务异常')
  expect(wrapper.text()).toContain('待人工核对')
  expect(vi.mocked(retrievalTest).mock.calls.map(([body]) => body.recordHit)).toEqual([false, false])
  await button('移除').trigger('click')
  expect(wrapper.vm.dirty).toBe(false)
  wrapper.unmount()
})
