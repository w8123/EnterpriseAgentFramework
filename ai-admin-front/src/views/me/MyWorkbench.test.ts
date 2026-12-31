import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ref, type Ref } from 'vue'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { createPinia } from 'pinia'
import MyWorkbench from './MyWorkbench.vue'
import { usePersonalWork } from '@/store/personalWork'
import {
  businessSystemUrl,
  readWorkbenchConnections,
  writeWorkbenchConnections,
} from './myWorkbench'

const mocks = vi.hoisted(() => ({ projects: vi.fn(), history: vi.fn() }))
vi.mock('@/api/personalConversations', () => ({ listPersonalConversations:mocks.history }))
vi.mock('@/api/scanProject', () => ({ getScanProjects: mocks.projects }))
vi.mock('@/auth/platformSession', () => ({
  platformSessionId: ref('console-a'),
  platformSessionUser: ref({ userId: 7, username: 'operator', permissions: ['platform:read'] }),
}))

const session = platformSessionId as unknown as Ref<string>
const user = platformSessionUser as unknown as Ref<{ userId: number; username: string; permissions: string[] }>
const profile = { projectCode: 'erp', systemName: '芋道 ERP', account: '1', userName: '张三' }
const crmProfile = { projectCode: 'crm', systemName: '客户管理', account: '2', userName: '李四' }
const projects = [
  { id: 1, projectCode: 'erp', name: '芋道 ERP', businessPageUrl: 'https://erp.example.com', baseUrl: 'https://api.example.com' },
  { id: 2, projectCode: 'crm', name: '客户管理', baseUrl: 'https://api.crm.example.com' },
]
const fetchMock = vi.fn()
let wrapper: ReturnType<typeof mount> | undefined
let router: Router
function reply(data: unknown, status = 200) { return new Response(JSON.stringify({ code: status, data }), { status }) }
function defaultFetch(url: string, init?: RequestInit) {
  const token = new Headers(init?.headers).get('Authorization')
  if (url.endsWith('/me')) return Promise.resolve(reply(token === 'Bearer crm-session' ? crmProfile : profile))
  return Promise.reject(new Error('unexpected request'))
}
async function mountPage(path = '/me') {
  router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/me', component: MyWorkbench }, { path: '/me/:section', component: { template: '<div />' } }] })
  await router.push(path)
  wrapper = mount(MyWorkbench, { attachTo: document.body, global: { plugins: [createPinia(), router, ElementPlus] } })
  await flushPromises()
}
function button(text: string) {
  const element = [...document.querySelectorAll('button')].find(item => item.textContent?.trim() === text)
  if (!element) throw new Error(`Missing button: ${text}`)
  return element
}
beforeEach(() => {
  vi.clearAllMocks()
  mocks.history.mockResolvedValue({ items: [] })
  localStorage.clear(); sessionStorage.clear()
  session.value = 'console-a'
  user.value = { userId: 7, username: 'operator', permissions: ['platform:read'] }
  mocks.projects.mockResolvedValue({ data: projects })
  fetchMock.mockImplementation(defaultFetch)
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
})

describe('personal AI workbench', () => {
  it('offers connection guidance without requesting an administrative catalog for a no-role user', async () => {
    user.value = { userId: 7, username: 'employee', permissions: [] }
    await mountPage()
    expect(mocks.projects).not.toHaveBeenCalled()
    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper!.text()).toContain('尚未连接业务系统')
    expect(wrapper!.text()).not.toContain('平台 AI 接入')
    await router.push('/me?connectHelp=1')
    await flushPromises()
    expect(document.body.textContent).toContain('在个人页点击「在工作台中使用」')
  })

  it('opens the chosen connection in this tab and does not suggest the last system for a generic connection', async () => {
    await mountPage('/me?systems=1')
    button('连接 AI').click()
    await flushPromises()
    const link = document.querySelector('.my-open-link')
    expect(link?.getAttribute('href')).toBe('https://erp.example.com/')
    expect(link?.getAttribute('target')).toBe('_self')
    expect(document.body.textContent).toContain('在当前标签页打开芋道 ERP')
    button('知道了').click()
    await flushPromises()
    await router.push('/me?connectHelp=1')
    await flushPromises()
    expect(document.querySelector('.my-open-link')).toBeNull()
    expect(document.body.textContent).toContain('已有连接的工作台标签页')
  })

  it('opens configured frontend URLs and never treats a backend address as a system entry', async () => {
    await mountPage('/me?systems=1')
    const cards = [...document.querySelectorAll('.workbench-system')]
    expect(cards[0].querySelector('a')?.getAttribute('href')).toBe('https://erp.example.com/')
    expect(cards[0].querySelector('a')?.getAttribute('rel')).toContain('noopener')
    expect(cards[1].querySelector('a')).toBeNull()
    expect(cards[1].textContent).toContain('入口未配置')
    expect(wrapper!.findAll('.panel')).toHaveLength(4)
    expect(wrapper!.find('a[href="/me/apps"]').exists()).toBe(true)
  })

  it('verifies an explicit portal handoff and uses its business identity for activity', async () => {
    sessionStorage.setItem('reachai.employee-portal.token', 'erp-session')
    await mountPage('/me?connect=business')
    expect(router.currentRoute.value.query.connect).toBeUndefined()
    expect(readWorkbenchConnections('console-a')[0].profile.account).toBe('1')
    expect(usePersonalWork().systems).toEqual([{code:'erp',name:'芋道 ERP'}])
    expect(mocks.history).toHaveBeenCalledOnce()
    expect(fetchMock.mock.calls.every(([url]) => url.endsWith('/me'))).toBe(true)
    expect(fetchMock.mock.calls.every(([, init]) => new Headers(init.headers).get('Authorization') === 'Bearer erp-session')).toBe(true)
    expect(localStorage.getItem('reachai.my-workbench.preferences.v1.7')).not.toContain('erp-session')
  })

  it('does not silently import an unrelated portal session without an explicit handoff', async () => {
    sessionStorage.setItem('reachai.employee-portal.token', 'erp-session')
    await mountPage()
    expect(fetchMock).not.toHaveBeenCalled()
    expect(mocks.history).not.toHaveBeenCalled()
  })

  it('only promotes validated connections to sidebar shortcuts',async () => {
    writeWorkbenchConnections('console-a', [{token:'erp-session', profile}, {token:'crm-session',profile:crmProfile}])
    await mountPage('/me?systems=1')
    expect(usePersonalWork().systems).toHaveLength(2)
    const ask = document.querySelectorAll<HTMLButtonElement>('.workbench-system__ask')
    ask[1].click()
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({new:'1',projectCode:'crm'})
  })

  it('removes expired business credentials while leaving the console signed in', async () => {
    writeWorkbenchConnections('console-a', [{ token: 'expired', profile }])
    fetchMock.mockResolvedValue(reply(null, 401))
    await mountPage()
    expect(wrapper!.text()).toContain('业务登录已过期')
    expect(mocks.history).not.toHaveBeenCalled()
    expect(readWorkbenchConnections('console-a')).toEqual([])
    expect(session.value).toBe('console-a')
  })

  it('ignores an old account request completing after the console account changes', async () => {
    let resolveOld!: (value: unknown) => void
    mocks.projects.mockImplementationOnce(() => new Promise(resolve => { resolveOld = resolve }))
    await mountPage()
    session.value = 'console-b'
    user.value = { userId: 8, username: 'new-user', permissions: [] }
    await flushPromises()
    resolveOld({ data: projects })
    await flushPromises()
    expect(wrapper!.findAll('.workbench-system')).toHaveLength(0)
    expect(wrapper!.text()).toContain('new-user')
  })

  it('retains credentials through a temporary verification failure so retry can recover', async () => {
    writeWorkbenchConnections('console-a', [{ token: 'erp-session', profile }])
    fetchMock.mockRejectedValueOnce(new TypeError('network unavailable'))
    await mountPage()
    expect(wrapper!.text()).toContain('连接暂时无法验证')
    expect(readWorkbenchConnections('console-a')).toHaveLength(1)
    button('重新检查').click()
    await flushPromises()
    expect(mocks.history).toHaveBeenCalledOnce()
  })

  it('can retry a new portal handoff even after removing its navigation flag', async () => {
    sessionStorage.setItem('reachai.employee-portal.token', 'erp-session')
    fetchMock.mockRejectedValueOnce(new TypeError('temporary outage'))
    await mountPage('/me?connect=business')
    expect(router.currentRoute.value.query.connect).toBeUndefined()
    button('重新检查').click()
    await flushPromises()
    expect(usePersonalWork().systems[0].name).toBe('芋道 ERP')
  })

  it('discards a delayed directory response after switching accounts', async () => {
    writeWorkbenchConnections('console-a', [{token:'erp-session', profile}])
    let resolve!: (value: unknown) => void
    mocks.history.mockImplementationOnce(() => new Promise(done => { resolve=done }))
    await mountPage()
    session.value = 'console-b'
    await flushPromises()
    resolve({ items:[{id:'a',title:'旧对话'}] })
    await flushPromises()
    expect(wrapper!.text()).not.toContain('旧对话')
    expect(usePersonalWork().systems).toEqual([])
  })

  it('provides bounded system browsing, local search and pin preferences', async () => {
    mocks.projects.mockResolvedValue({ data: [...projects, ...Array.from({ length: 6 }, (_, i) => ({ id: i + 3, projectCode: `system-${i}`, name: `业务系统${i}` }))] })
    await mountPage('/me?systems=1')
    await flushPromises()
    const input = document.querySelector('input[aria-label="搜索业务系统"]') as HTMLInputElement
    input.value = '业务系统5'; input.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    expect(document.querySelectorAll('.my-system-grid--all .workbench-system')).toHaveLength(1)
    const pin = document.querySelector('button[aria-label="置顶业务系统5"]') as HTMLButtonElement
    pin.click()
    await flushPromises()
    expect(localStorage.getItem('reachai.my-workbench.preferences.v1.7')).toContain('system-5')
  })

  it('rejects unsafe and credential-bearing system addresses', () => {
    for (const value of ['javascript:alert(1)', 'data:text/html,abc', '//example.com', 'https://user:secret@example.com']) expect(businessSystemUrl(value)).toBeUndefined()
  })
})
