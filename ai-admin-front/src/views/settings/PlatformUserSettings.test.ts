import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import PlatformUserSettings from './PlatformUserSettings.vue'
import { emptyDirectory } from './personnel/directory'

const api = vi.hoisted(() => ({ users: vi.fn(), directory: vi.fn() }))
vi.mock('vue-router', () => ({ useRoute: () => ({ name: 'AccessPeople' }) }))
vi.mock('@/store/project', () => ({ useProjectStore: () => ({ fetchProjects: async () => [] }) }))
vi.mock('@/api/platformAuth', () => ({
  listPlatformAccounts: api.users, listPlatformManagedRoles: async () => ({ data: [] }),
  listPlatformPermissions: vi.fn(), listPlatformAuthAuditEvents: vi.fn(),
}))
vi.mock('./personnel/directory', async importOriginal => ({
  ...await importOriginal<typeof import('./personnel/directory')>(), loadDirectory: api.directory,
}))
vi.mock('./platform-identity/AccountDirectoryPanel.vue', () => ({
  default: { name: 'AccountDirectoryPanel', props: ['accounts', 'directory'], template: '<div class="accounts" />' },
}))

const users = (revision?: string) => ({
  headers: { 'x-reachai-directory-revision': revision },
  data: [{ id: 1, grants: [{ roleCode: 'READER' }] }, { id: 2, sourceProvider: 'ARCHIVED_SDK' }],
})
const directory = (revision: string) => ({ data: { ...emptyDirectory(), revision } })
const render = () => shallowMount(PlatformUserSettings, {
  global: { renderStubDefaultSlot: true, stubs: {
    ElTabPane: true, ElAlert: { props: ['title'], template: '<div>{{ title }}<slot /></div>' },
    ElButton: { template: '<button><slot /></button>' }, ElSkeleton: true, ElIcon: true,
    AccountDirectoryPanel: false,
  } },
})
beforeEach(() => vi.resetAllMocks())
afterEach(() => vi.restoreAllMocks())

it('does not edit grants read before a concurrent directory change, then reloads both snapshots', async () => {
  let finish!: (value: ReturnType<typeof directory>) => void
  api.users.mockResolvedValueOnce(users('12')).mockResolvedValueOnce(users('13'))
  api.directory.mockImplementationOnce(() => new Promise(resolve => { finish = resolve })).mockResolvedValueOnce(directory('13'))
  const view = render()
  await flushPromises()
  expect(api.users).toHaveBeenCalledOnce()
  expect(view.find('.accounts').exists()).toBe(false)
  finish(directory('13'))
  await flushPromises()
  expect(view.text()).toContain('版本不一致')
  expect(view.find('.accounts').exists()).toBe(false)
  await view.get('button').trigger('click')
  await flushPromises()
  expect(api.users).toHaveBeenCalledTimes(2)
  const panel = view.getComponent({ name: 'AccountDirectoryPanel' })
  expect(panel.props('directory').revision).toBe('13')
  expect(panel.props('accounts')).toEqual([users('13').data[0]])
  view.unmount()
})

it.each([undefined, '', ' '])('blocks editing without a valid account revision %s', async revision => {
  api.users.mockResolvedValueOnce(users(revision))
  api.directory.mockResolvedValueOnce(directory(revision || ''))
  const view = render()
  await flushPromises()
  expect(view.text()).toContain('版本不一致')
  expect(view.find('.accounts').exists()).toBe(false)
  view.unmount()
})
