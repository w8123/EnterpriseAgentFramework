import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import FileDetail from './FileDetail.vue'
import KnowledgeEvidenceDrawer from './knowledge/KnowledgeEvidenceDrawer.vue'
import { getKnowledgeBase, getFileChunks, getKbFiles, reembedChunk, updateChunk } from '@/api/knowledge'

const access = vi.hoisted(() => ({ write: false }))
vi.mock('@/auth/usePlatformCan', () => ({ usePlatformCan: () => ({ can: () => access.write }) }))
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { code: 'kb_demo', fileId: 'file_1' } }),
  useRouter: () => ({ push: vi.fn() }),
}))
vi.mock('@/api/knowledge', () => ({
  getKnowledgeBase: vi.fn(),
  getKbFiles: vi.fn(),
  getFileChunks: vi.fn(),
  reembedChunk: vi.fn(),
  updateChunk: vi.fn(),
}))
vi.mock('@/api/import', () => ({
  getDocumentImportJob: vi.fn().mockRejectedValue(new Error('expired')),
}))

const sampleFile = {
  fileId: 'file_1',
  fileName: '演示资料-班车时刻.pdf',
  fileType: 'pdf',
  fileSize: 2048,
  parseProvider: 'DOCLING',
  chunkCount: 1,
  activeChunkCount: 1,
  status: 1,
}

const sampleChunk = {
  id: 101,
  fileId: 'file_1',
  chunkIndex: 0,
  title: '',
  content: '银 杏 大道班车 21:30 发车',
  length: 16,
  hitCount: 2,
  enabled: 1,
  vectorId: 'vec_101',
  elementType: 'PARAGRAPH',
  sectionPath: '夜班车安排',
}

beforeEach(() => {
  access.write = false
  vi.mocked(getKnowledgeBase).mockReset().mockResolvedValue({ data: { id: 1, code: 'kb_demo', scope: 'WORKSPACE' } } as never)
  vi.mocked(getKbFiles).mockReset().mockResolvedValue({ data: [sampleFile] } as never)
  vi.mocked(getFileChunks).mockReset().mockResolvedValue({ data: [{ ...sampleChunk }] } as never)
  vi.mocked(reembedChunk).mockReset().mockResolvedValue({ data: {} } as never)
  vi.mocked(updateChunk).mockReset().mockImplementation(async (_fileId, _id, payload) => ({
    data: { ...sampleChunk, ...payload, vectorId: 'vec_102' },
  }) as never)
})

describe('FileDetail & KnowledgeEvidenceDrawer permissions and CJK gap repair', () => {
  it.each([
    { write: false, scope: 'WORKSPACE', code: 'kb_demo', resourceActions: [] },
    { write: true, scope: 'RESOURCE', code: 'kb_demo', resourceActions: ['READ'] },
    { write: true, scope: 'RESOURCE', code: 'wrong', resourceActions: ['WRITE'] },
  ])('blocks edits without a matching write grant %j', async ({ write, ...base }) => {
    access.write = write
    vi.mocked(getKnowledgeBase).mockResolvedValueOnce({ data: { ...base, id: 1 } } as never)
    const wrapper = mount(FileDetail, {
      global: {
        plugins: [ElementPlus],
        stubs: {
          LiquidGlassPage: { template: '<div><slot /></div>' },
          PageHeader: { template: '<header><slot name="leading"/><slot name="tags"/><slot name="meta"/><slot name="actions"/></header>' },
          MetricStrip: true,
          LiquidGlassTable: { template: '<div><slot name="toolbar"/><slot /></div>' },
          AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot /><slot name="footer"/></div>' },
        },
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('疑似断词')
    const sw = wrapper.findComponent({ name: 'ElSwitch' })
    expect(sw.exists()).toBe(true)
    expect(sw.props('disabled')).toBe(true)
    expect(wrapper.findAll('button').some(b => b.text().includes('编辑'))).toBe(false)
    expect(wrapper.findAll('button').some(b => b.text().includes('重建向量'))).toBe(false)

    sw.vm.$emit('change', false)
    await flushPromises()
    expect(updateChunk).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('merges CJK word gaps in FileDetail edit dialog and supports re-embedding in KnowledgeEvidenceDrawer', async () => {
    vi.mocked(getKnowledgeBase).mockResolvedValue({ data: { id: 1, code: 'kb_demo', scope: 'RESOURCE', resourceActions: ['READ', 'WRITE'] } } as never)
    const wrapper = mount(FileDetail, {
      global: {
        plugins: [ElementPlus],
        stubs: {
          LiquidGlassPage: { template: '<div><slot /></div>' },
          PageHeader: { template: '<header><slot /></header>' },
          MetricStrip: true,
          LiquidGlassTable: { template: '<div><slot name="toolbar"/><slot /></div>' },
          AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot /><slot name="footer"/></div>' },
        },
      },
    })
    await flushPromises()

    const editBtn = wrapper.findAll('button').find(b => b.text().trim() === '编辑')!
    await editBtn.trigger('click')
    await flushPromises()

    const mergeBtn = wrapper.findAll('button').find(b => b.text().trim() === '合并断词')
    expect(mergeBtn).toBeDefined()
    await mergeBtn!.trigger('click')
    await flushPromises()

    const saveBtn = wrapper.findAll('button').find(b => b.text().trim() === '保存')!
    await saveBtn.trigger('click')
    await flushPromises()

    expect(updateChunk).toHaveBeenCalledWith('file_1', 101, expect.objectContaining({
      content: '银杏大道班车 21:30 发车',
      expectedVectorId: 'vec_101', expectedTitle: '', expectedEnabled: 1,
    }))
    wrapper.findComponent({ name: 'ElSwitch' }).vm.$emit('change', false)
    await flushPromises()
    expect(updateChunk).toHaveBeenLastCalledWith('file_1', 101, {
      expectedVectorId: 'vec_101', expectedTitle: '', expectedEnabled: 1, enabled: 0,
    })
    wrapper.unmount()

    const drawer = mount(KnowledgeEvidenceDrawer, {
      props: {
        kbCode: 'kb_demo',
        canWrite: true,
        target: { fileId: 'file_1', chunkId: 101, fileName: sampleFile.fileName },
      },
      global: {
        plugins: [ElementPlus],
        stubs: {
          AppDrawer: { template: '<aside><slot /><slot name="footer"/></aside>' },
        },
      },
    })
    await flushPromises()

    const reembedBtn = drawer.findAll('button').find(b => b.text().trim() === '重建向量')
    expect(reembedBtn).toBeDefined()
    await reembedBtn!.trigger('click')
    await flushPromises()
    expect(reembedChunk).toHaveBeenCalledWith('file_1', 101)
    drawer.unmount()
  })
})
