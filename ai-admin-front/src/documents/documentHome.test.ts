import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, RouterView } from 'vue-router'
import ElementPlus from 'element-plus'
import DocumentWorkspace from '@/views/me/DocumentWorkspace.vue'

const { post, agents } = vi.hoisted(() => ({ post: vi.fn(), agents: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: { post } }))
vi.mock('@/api/workflow', () => ({ listAgents: agents }))
vi.mock('@/documents/Workspace.vue', () => ({
  __esModule: true,
  default: {
    props: ['initial'],
    data(this: { initial: { documentId: string } }) {
      return { documentId: this.initial.documentId, dirty: false }
    },
    template: `
      <div>
        <button class="editor" @click="$emit('back')">{{ documentId }} {{ initial.agentId }}</button>
        <button class="import" @click="documentId = 'imported'">导入</button>
        <button class="edit" @click="dirty = true">编辑</button>
      </div>
    `,
  },
}))

const documents = ['采购合同', '例会纪要'].map((title, index) => ({
  id: 'file-' + index, title, revision: 2, updatedAt: '2026-05-01T03:00:00Z',
}))

let unmount: () => void
async function visit(path = '/me/documents') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/me/documents', name: 'DocumentWorkspace', component: DocumentWorkspace }],
  })
  await router.push(path)
  const page = mount(RouterView, { global: { plugins: [router, ElementPlus] } })
  unmount = () => page.unmount()
  await flushPromises()
  return { page, router }
}
afterEach(() => {
  unmount?.()
  vi.resetAllMocks()
  vi.unstubAllGlobals()
})

describe('个人文档首页', () => {
  it('PDF 从首页以专用命令导入，成功后打开正确草稿', async () => {
    post.mockResolvedValueOnce({ data: { documents: [] } }).mockResolvedValueOnce({ data: { id: 'pdf-one' } })
    const { page, router } = await visit()
    const picker = page.get('input[type="file"]')
    expect(picker.attributes('accept')).toContain('.pdf')
    Object.defineProperty(picker.element, 'files', { value: [new File(['%PDF-1.4\n'], '合同.pdf')] })
    await picker.trigger('change')
    await vi.waitFor(() => expect(router.currentRoute.value.query.documentId).toBe('pdf-one'), { timeout: 3000 })
    expect(post.mock.calls[1][1]).toMatchObject({
      action: 'PDF_CREATE', title: '合同', content: { format: 'pdf-v1', originalPdf: expect.stringMatching(/^JVBERi0/) },
    })
  })
  it('有历史文档时只读取列表，搜索并点选后才打开，返回后仍显示首页', async () => {
    post.mockResolvedValue({ data: { documents } })
    const { page, router } = await visit()
    expect(post).toHaveBeenCalledTimes(1)
    expect(post).toHaveBeenCalledWith('/api/me/documents/commands', { action: 'LIST' }, expect.anything())
    expect(agents).not.toHaveBeenCalled()
    expect(page.find('.editor').exists()).toBe(false)
    expect(page.text()).toContain('新建文档')
    expect(page.text()).toContain('导入文档')
    expect(page.findAll('.entry')).toHaveLength(2)
    await page.get('.search input').setValue('纪要')
    expect(page.findAll('.entry')).toHaveLength(1)
    await page.get('.entry').trigger('click')
    await vi.waitFor(() => expect(page.get('.editor').text()).toBe('file-1'))
    expect(router.currentRoute.value.query.documentId).toBe('file-1')
    await page.get('.editor').trigger('click')
    await flushPromises()
    expect(page.findAll('.entry')).toHaveLength(2)
    expect(router.currentRoute.value.fullPath).toBe('/me/documents')
  })

  it('仅指定智能体时仍停在首页，失败可重试，空列表不创建草稿', async () => {
    post.mockRejectedValueOnce(Error('网络错误')).mockResolvedValue({ data: { documents: [] } })
    const { page } = await visit('/me/documents?agentId=a')
    expect(page.get('[role="alert"]').text()).toContain('网络错误')
    await page.get('.notice button').trigger('click')
    await flushPromises()
    expect(page.text()).toContain('暂无历史文档')
    expect(post.mock.calls.map(call => call[1].action)).toEqual(['LIST', 'LIST'])
  })

  it('指定文档的链接跳过首页并保留预选智能体', async () => {
    const { page } = await visit('/me/documents?documentId=demo&agentId=a')
    await vi.waitFor(() => expect(page.get('.editor').text()).toBe('demo a'))
    expect(post).not.toHaveBeenCalled()
  })

  it('空白稿里导入文件同步地址且不重建编辑器，离开时仍保护未保存修改', async () => {
    const { page, router } = await visit('/me/documents?documentId=blank&agentId=a&mobile=0')
    await vi.waitFor(() => expect(page.get('.editor').text()).toBe('blank a'))
    const editor = page.get('.editor').element
    await page.get('.import').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ documentId: 'imported', agentId: 'a', mobile: '0' })
    expect(page.get('.editor').element).toBe(editor)
    const confirm = vi.fn().mockReturnValue(false)
    vi.stubGlobal('confirm', confirm)
    await page.get('.edit').trigger('click')
    await router.push('/me/documents?documentId=blank&agentId=a')
    expect(confirm).toHaveBeenCalledOnce()
    expect(router.currentRoute.value.query.documentId).toBe('imported')
    confirm.mockReturnValue(true)
    await router.push('/me/documents?documentId=blank&agentId=a')
    expect(page.get('.editor').text()).toBe('blank a')
    expect(page.get('.editor').element).not.toBe(editor)
  })
})
