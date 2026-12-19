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
    template: '<button class="editor" @click="$emit(\'back\')">{{ initial.documentId }} {{ initial.agentId }}</button>',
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
})

describe('个人文档首页', () => {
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
})
