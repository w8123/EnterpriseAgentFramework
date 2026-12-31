import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import EmbedMemoryPanel from './EmbedMemoryPanel.vue'

function ok(data: unknown) {
  return Promise.resolve(new Response(JSON.stringify({ code: 200, data }), { status: 200 }))
}

describe('EmbedMemoryPanel', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('lists the end user own memories with the embed token and deletes one', async () => {
    let items = [{
      id: 3, revision: 'r1', type: 'PREFERENCE', content: '默认用中文回答', sourceAgentId: 'erp-assistant',
      layer: 'PERSONAL', scope: 'personal', layerName: '个人记忆', groupName: '偏好',
    }]
    const fetchMock = vi.fn((_url: string, init?: RequestInit) => {
      if (init?.method === 'DELETE') {
        items = []
        return ok({ id: 3 })
      }
      return ok({ items, total: items.length })
    })
    vi.stubGlobal('fetch', fetchMock)

    const wrapper = mount(EmbedMemoryPanel, {
      props: { apiBase: '/api/embed', getToken: () => Promise.resolve('tok') },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('默认用中文回答')
    expect(wrapper.text()).toContain('个人记忆 · 偏好')
    expect(wrapper.text()).toContain('当前对话仍可能保留已发送的内容')
    expect(wrapper.text()).not.toContain('待确认')
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/candidates'))).toBe(false)
    const [firstUrl, firstInit] = fetchMock.mock.calls[0]
    expect(firstUrl).toMatch(/^\/api\/embed\/memories/)
    expect((firstInit?.headers as Record<string, string>).Authorization).toBe('Bearer tok')

    await wrapper.find('.eaf-memory__item .danger').trigger('click')
    await flushPromises()

    expect(fetchMock.mock.calls.every(([, init]) => init?.method !== 'DELETE')).toBe(true)
    await wrapper.get('.eaf-memory__item .danger').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith('/api/embed/memories/3?expectedRevision=r1', expect.objectContaining({ method: 'DELETE' }))
    expect(wrapper.text()).not.toContain('默认用中文回答')
  })

  it('shows the server message when an action fails', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(
      new Response(JSON.stringify({ code: 401, message: 'embed token expired' }), { status: 401 }))))

    const wrapper = mount(EmbedMemoryPanel, {
      props: { apiBase: '/api/embed', getToken: () => Promise.resolve('tok') },
    })
    await flushPromises()

    expect(wrapper.find('[role="alert"]').text()).toBe('embed token expired')
  })

  it('explains in English that the current conversation can retain sent messages', async () => {
    vi.stubGlobal('fetch', vi.fn(() => ok({ items: [], total: 0 })))
    const wrapper = mount(EmbedMemoryPanel, {
      props: { apiBase: '/api/embed', getToken: () => Promise.resolve('tok'), locale: 'en-US' },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('messages already sent may remain in the current conversation')
  })
})

it('gets layers from the complete tree, resets the page when filtering, and confirms the exact erase preview', async () => {
  const fetchMock = vi.fn((url: string, init?: RequestInit) => {
    if (url.endsWith('/tree')) return ok({total:101,layers:[{scope:'personal',name:'个人',count:100},{scope:'project:a',name:'项目 A',count:1}]})
    if (url.endsWith('/erase-preview')) return ok({account:'account',domain:'domain',revision:'v1',total:102,groups:2,defaults:1})
    if (url.endsWith('/erase-all')) return ok({})
    const scoped = url.includes('scope=')
    const last = scoped || url.includes('offset=100')
    return ok({items:last?[{id:101,content:'第 101 条'}]:[],total:scoped?1:101,method:init?.method})
  })
  vi.stubGlobal('fetch', fetchMock)
  const view = mount(EmbedMemoryPanel,{props:{apiBase:'/api/embed',getToken:async()=>'test'}})
  await flushPromises()
  const click = async (name: string) => {
    await view.findAll('button').find(b=>b.text()===name)!.trigger('click')
    await flushPromises()
  }
  await click('下一页')
  expect(view.text()).toContain('第 101 条')
  await click('项目 A (1)')
  expect(view.text()).toContain('全部 (101)')
  expect(view.text()).not.toContain('清空全部记忆')
  await click('全部 (101)')
  await click('清空全部记忆')
  expect(view.text()).toContain('1 个查询默认值')
  await click('确定清空')
  expect(fetchMock).toHaveBeenCalledWith('/api/embed/memories/erase-all',expect.objectContaining({
    method:'POST',body:JSON.stringify({confirmation:'ERASE_ALL_PERSONAL_MEMORIES',expectedRevision:'v1'}),
  }))
  view.unmount()
  vi.unstubAllGlobals()
})
