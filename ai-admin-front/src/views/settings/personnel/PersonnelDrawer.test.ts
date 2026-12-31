import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import PersonnelDrawer from './PersonnelDrawer.vue'
import { emptyDirectory } from './directory'

const { post } = vi.hoisted(() => ({ post: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: { post } }))
vi.mock('@/api/platformAuth', () => ({ listBusinessSsoProviders: async () => ({ data: { providers: [] } }) }))

const accounts = [
  { projectCode: 'erp', externalUserId: 'accountA' },
  { projectCode: 'crm', externalUserId: 'accountB' },
]

function drawer(provider = 'LOCAL') {
  const person = { id: 2, sourceProvider: provider, displayName: '张明', username: 'zhang', status: 'ACTIVE', grants: [], activeSessionCount: 0 }
  const directory = emptyDirectory()
  directory.revision = '16'
  directory.identities = accounts.map(user => ({
    ...user, userId: 2, businessId: 77, status: 'ACTIVE', detachable: true,
  }))
  if (provider === 'SDK') {
    directory.identities.push({ userId: 2, businessId: 88, projectCode: 'other', externalUserId: 'native', status: 'ACTIVE', detachable: false })
  }
  const slot = { template: '<div><slot /></div>' }
  return mount(PersonnelDrawer, {
    props: { account: person, accounts: [person], directory },
    global: {
      plugins: [ElementPlus],
      stubs: { AppDrawer: slot, LiquidGlassTabs: slot, ElTabPane: slot, LiquidGlassButton: true, AccessCheck: true, RouterLink: true },
    },
  })
}

afterEach(() => { vi.restoreAllMocks(); post.mockReset() })

describe('personnel identity ownership', () => {
  it('shows one confirmation for all accounts and submits exactly the reviewed group', async () => {
    const prompt = vi.spyOn(ElMessageBox, 'prompt').mockResolvedValue({ action: 'confirm', value: ' 更正归属 ' } as Awaited<ReturnType<typeof ElMessageBox.prompt>>)
    const page = drawer()
    expect(page.text()).toContain('业务身份 #77 · 2 个账号')
    const actions = page.findAll('button').filter(b => b.text() === '解除关联')
    expect(actions).toHaveLength(1)
    await actions[0].trigger('click')
    await flushPromises()
    expect(prompt.mock.calls[0][0]).toContain('erp · accountA、crm · accountB')
    expect(post).toHaveBeenCalledWith('/api/platform/personnel/2/identities/77/unbind', {
      revision: '16', accounts, reason: '更正归属',
    })
    expect(page.emitted('changed')).toHaveLength(1)
    page.unmount()
  })

  it('keeps the original SDK subject in place and leaves cancellation side-effect free', async () => {
    const prompt = vi.spyOn(ElMessageBox, 'prompt').mockRejectedValue('cancel')
    const page = drawer('SDK')
    expect(page.findAll('.identity-group')).toHaveLength(2)
    expect(page.findAll('.identity-group')[1].text()).not.toContain('解除关联')
    await page.find('.identity-group button').trigger('click')
    await flushPromises()
    expect(prompt.mock.calls[0][0]).not.toContain('native')
    expect(post).not.toHaveBeenCalled()
    page.unmount()
  })
})
