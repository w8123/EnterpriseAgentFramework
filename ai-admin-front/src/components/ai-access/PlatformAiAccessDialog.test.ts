import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ref, type Ref } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { platformSessionUser } from '@/auth/platformSession'
import PlatformAiAccessDialog from './PlatformAiAccessDialog.vue'

const mocks = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  revoke: vi.fn(),
  issueReview: vi.fn(),
  syncPermissions: vi.fn(),
  enable: vi.fn(),
  update: vi.fn(),
  remove: vi.fn(),
  capabilities: vi.fn(),
  calls: vi.fn(),
  listApprovals: vi.fn(),
}))

vi.mock('@/api/platformAiConnections', () => ({
  listPlatformAiConnections: mocks.list,
  createPlatformAiConnection: mocks.create,
  revokePlatformAiConnection: mocks.revoke,
  issuePlatformAiReviewSession: mocks.issueReview,
  syncPlatformAiConnectionPermissions: mocks.syncPermissions,
  enablePlatformAiConnection: mocks.enable,
  updatePlatformAiConnection: mocks.update,
  deletePlatformAiConnection: mocks.remove,
  listPlatformAiCapabilities: mocks.capabilities,
  listPlatformAiCalls: mocks.calls,
}))
vi.mock('@/api/platformAiApprovals', () => ({ listPlatformAiApprovals: mocks.listApprovals }))
vi.mock('@/auth/platformSession', () => ({
  platformSessionUser: ref({ userId: 7, username: 'operator' }),
  platformSessionId: ref('session'),
}))

const owner = platformSessionUser as unknown as Ref<{ userId: number; username: string } | null>

const connection = {
  id: 19,
  label: '我的 Codex',
  toolKind: 'CODEX' as const,
  tokenHint: 'rpi_hint',
  status: 'ACTIVE' as const,
  createdAt: '2026-10-28T10:00:00',
  expiresAt: '2026-11-04T10:00:00',
  lastUsedAt: null,
}

let wrapper: ReturnType<typeof mount> | undefined

function button(label: string) {
  const found = [...document.querySelectorAll('button')].reverse()
    .find(item => item.textContent?.trim() === label)
  if (!found) throw new Error(`button not found: ${label}`)
  return found as HTMLButtonElement
}

async function openDialog() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: ['/workflows', '/me/ai-connections'].map(path => ({ path, component: { template: '<div />' } })),
  })
  await router.push('/workflows')
  wrapper = mount(PlatformAiAccessDialog, {
    attachTo: document.body,
    props: { modelValue: true },
    global: { plugins: [ElementPlus, router] },
  })
  await flushPromises()
  return router
}

async function openTab(label: string) {
  const tab = [...document.querySelectorAll('.el-tabs__item')].find(item => item.textContent?.trim() === label)
  if (!tab) throw new Error(`tab not found: ${label}`)
  ;(tab as HTMLElement).click()
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  owner.value = { userId: 7, username: 'operator' }
  mocks.list.mockResolvedValue({ data: [] })
  mocks.create.mockResolvedValue({ data: { connection, token: 'rpi_one_time_secret' } })
  mocks.revoke.mockResolvedValue({ data: { ...connection, status: 'REVOKED' } })
  mocks.syncPermissions.mockResolvedValue({ data: { ...connection, permissionsOutdated: false } })
  mocks.enable.mockResolvedValue({ data: { ...connection, status: 'ACTIVE' } })
  mocks.update.mockResolvedValue({ data: { ...connection, status: 'ACTIVE' } })
  mocks.remove.mockResolvedValue({ data: undefined })
  mocks.capabilities.mockResolvedValue({ data: [] })
  mocks.calls.mockResolvedValue({ data: [] })
  mocks.listApprovals.mockResolvedValue({ data: [] })
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('PlatformAiAccessDialog', () => {
  it('loads without telemetry APIs, creates a credential, copies prompt, and emits changed', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } })

    await openDialog()

    expect(mocks.list).toHaveBeenCalledTimes(1)
    expect(mocks.capabilities).toHaveBeenCalledTimes(1)
    expect(mocks.calls).not.toHaveBeenCalled()
    expect(mocks.listApprovals).not.toHaveBeenCalled()
    expect(document.body.textContent).not.toContain('使用中的凭据')
    expect(document.body.textContent).not.toContain('今日调用')
    expect(document.body.textContent).not.toContain('待我审核')
    expect(document.querySelector('.ai-setup__connection')).toBeNull()

    ;(document.querySelector('[data-tool-kind="CODEX"] input') as HTMLInputElement).click()
    await flushPromises()
    expect(document.querySelector('.ai-setup__connection')).not.toBeNull()
    button('获取安装提示词').click()
    await flushPromises()

    expect(mocks.create).toHaveBeenCalledWith({ label: '我的 Codex', toolKind: 'CODEX', ttlDays: 180 })
    expect(wrapper!.emitted('changed')).toEqual([[]])
    expect(document.querySelector('[data-testid="install-prompt"]')?.textContent).toContain('rpi_one_time_secret')

    button('复制提示词').click()
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('rpi_one_time_secret'))
    expect(document.body.textContent).toContain('已复制')
  })

  it('clears the one-time secret when closed and reopened', async () => {
    await openDialog()
    ;(document.querySelector('[data-tool-kind="CODEX"] input') as HTMLInputElement).click()
    await flushPromises()
    button('获取安装提示词').click()
    await flushPromises()
    expect(document.body.textContent).toContain('rpi_one_time_secret')

    button('完成').click()
    await flushPromises()
    expect(wrapper!.emitted('update:modelValue')).toEqual([[false]])

    await wrapper!.setProps({ modelValue: false })
    await wrapper!.setProps({ modelValue: true })
    await flushPromises()
    expect(document.body.textContent).not.toContain('rpi_one_time_secret')
    expect(document.querySelector('.ai-setup__connection')).toBeNull()
    ;(document.querySelector('[data-tool-kind="CODEX"] input') as HTMLInputElement).click()
    await flushPromises()
    expect(document.querySelector('[data-testid="get-install-prompt"]')).not.toBeNull()
  })

  it('supports pairing in the inline credentials tab and clears it when the host closes', async () => {
    const code = 'rpc_' + 'a'.repeat(32)
    mocks.list.mockResolvedValue({ data: [connection] })
    mocks.issueReview.mockResolvedValue({ data: { code, ttlSeconds: 1799 } })
    await openDialog()
    await openTab('访问凭据')
    button('对话审批').click()
    await flushPromises()
    expect(mocks.issueReview).not.toHaveBeenCalled()
    button('生成配对码').click()
    await flushPromises()
    button('显示配对码').click()
    await flushPromises()
    expect(document.body.textContent).toContain(code)
    await wrapper!.setProps({ modelValue: false })
    await flushPromises()
    expect(document.body.innerHTML).not.toContain(code)
  })

  it('revokes a credential in the credentials tab and emits changed', async () => {
    mocks.list.mockResolvedValue({ data: [connection] })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    await openDialog()
    await openTab('访问凭据')
    expect(document.querySelectorAll('[data-testid="credential-row"]')).toHaveLength(1)

    button('停用').click()
    await flushPromises()

    expect(mocks.revoke).toHaveBeenCalledWith(19)
    expect(mocks.list).toHaveBeenCalledTimes(2)
    expect(wrapper!.emitted('changed')).toEqual([[]])
  })

  it('enables, edits, and deletes non-active credentials inside the dialog and emits changed', async () => {
    const revoked = { ...connection, id: 21, label: '已停用凭据', status: 'REVOKED' as const }
    const expired = { ...connection, id: 22, label: '已过期凭据', status: 'EXPIRED' as const }
    mocks.list.mockResolvedValue({ data: [revoked, expired] })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    await openDialog()
    await openTab('访问凭据')
    const rows = [...document.querySelectorAll('[data-testid="credential-row"]')]
    expect([...rows[0].querySelectorAll('button')].map(item => item.textContent?.trim())).toEqual(['启用', '删除'])
    expect([...rows[1].querySelectorAll('button')].map(item => item.textContent?.trim())).toEqual(['编辑', '删除'])

    ;(rows[0].querySelectorAll('button')[0] as HTMLButtonElement).click()
    await flushPromises()
    expect(mocks.enable).toHaveBeenCalledWith(21)

    ;(rows[1].querySelectorAll('button')[0] as HTMLButtonElement).click()
    await flushPromises()
    button('保存并恢复使用').click()
    await flushPromises()
    expect(mocks.update).toHaveBeenCalledWith(22, { label: '已过期凭据', ttlDays: 180 })

    ;(rows[1].querySelectorAll('button')[1] as HTMLButtonElement).click()
    await flushPromises()
    expect(mocks.remove).toHaveBeenCalledWith(22)
    expect(wrapper!.emitted('changed')).toHaveLength(3)
  })

  it('cancels in-flight secret creation safely when signed-in user changes', async () => {
    let resolve!: (result: unknown) => void
    mocks.create.mockReturnValue(new Promise(done => { resolve = done }))

    await openDialog()
    ;(document.querySelector('[data-tool-kind="CODEX"] input') as HTMLInputElement).click()
    await flushPromises()
    button('获取安装提示词').click()
    await flushPromises()

    owner.value = { userId: 8, username: 'another' }
    await flushPromises()
    resolve({ data: { connection, token: 'rpi_previous_user_secret' } })
    await flushPromises()

    expect(document.body.textContent).not.toContain('rpi_previous_user_secret')
    expect(wrapper!.emitted('changed')).toBeUndefined()
  })

  it('closes before navigating to the full-page credentials view', async () => {
    const router = await openDialog()
    const fullPageButton = document.querySelector<HTMLButtonElement>('[data-testid="platform-ai-full-page"]')!
    expect(fullPageButton.textContent?.trim()).toBe('打开完整管理页')

    fullPageButton.click()
    await flushPromises()

    expect(wrapper!.emitted('update:modelValue')).toEqual([[false]])
    expect(router.currentRoute.value.path).toBe('/me/ai-connections')
  })
})
