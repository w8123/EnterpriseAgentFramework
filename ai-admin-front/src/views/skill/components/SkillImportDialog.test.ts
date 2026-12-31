import { flushPromises, mount, shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import type { AgentSkillAccessCapabilities } from '@/types/skill'
import SkillImportDialog from './SkillImportDialog.vue'

const probe = vi.hoisted(() => vi.fn())
const api = vi.hoisted(() => ({ search: vi.fn(), upload: vi.fn(), discover: vi.fn() }))
vi.mock('@/api/skillMarket', () => ({ probeSkillMarketSource: probe, searchSkillMarket: api.search }))
vi.mock('@/api/skill', () => ({ importAgentSkill: api.upload, discoverAgentSkillBundle: api.discover }))
const candidates = ['', 'extra'].map(root => ({
  sourceRoot: root, name: root || 'root', selectable: true, selectedSourceSha256: 'sha-' + root,
}))
const result = { data: { repository: { owner: 'example', commitSha: '123456789abcd' }, candidates } }

it('requires a choice even for a repository root and discards both stale results and in-flight probes', async () => {
  const wrapper = shallowMount(SkillImportDialog, {
    props: {
      modelValue: false, initialTab: 'github', scanProjects: [],
      skillAccess: { canImport: true } as AgentSkillAccessCapabilities,
    },
    global: { plugins: [ElementPlus] },
  })
  const vm = wrapper.vm as unknown as {
    githubRepoUrl: string
    githubProbeResult: unknown
    runGithubProbe(): Promise<void>
    canSubmitGithubImport: boolean
    handleGithubCandidateChange(root: string): void
  }
  await wrapper.setProps({ modelValue: true })
  vm.githubRepoUrl = 'https://github.com/example/first'
  probe.mockResolvedValueOnce(result)
  await vm.runGithubProbe()
  expect(vm.githubProbeResult).toBeTruthy()
  expect(vm.canSubmitGithubImport).toBe(false)
  vm.handleGithubCandidateChange('')
  expect(vm.canSubmitGithubImport).toBe(true)
  vm.githubRepoUrl = 'https://github.com/example/next'
  expect(vm.canSubmitGithubImport).toBe(false)
  let finish!: (value: unknown) => void
  probe.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  const pending = vm.runGithubProbe()
  vm.githubRepoUrl = 'https://github.com/example/last'
  finish(result)
  await pending
  expect(vm.githubProbeResult).toBeNull()
  expect(vm.canSubmitGithubImport).toBe(false)
  wrapper.unmount()
})

function openDialog(initialTab: 'zip' | 'market') {
  return mount(SkillImportDialog, {
    props: { modelValue: true, initialTab, scanProjects: [],
      skillAccess: { canImport: true, maxPackageBytes: 1000 } as AgentSkillAccessCapabilities },
    global: { plugins: [ElementPlus], stubs: {
      AppDialog: { template: '<div><slot /><slot name="footer" /></div>' }, PluginPicker: true,
      LiquidGlassButton: { template: '<button><slot /></button>' },
      SkillMarketCard: { props: ['item'], template: `<button class="inspect" @click="$emit('inspect', item)">检查并导入</button>` },
    } },
  })
}

it('keeps the selected ZIP and recovery instructions when import fails', async () => {
  api.discover.mockResolvedValueOnce({ data: { candidates: [candidates[0]] } })
  api.upload.mockRejectedValueOnce(new Error('此版本不能覆盖'))
  const wrapper = openDialog('zip')
  const input = wrapper.get<HTMLInputElement>('.file-picker input[type=file]')
  expect(input.element.tabIndex).toBe(0)
  Object.defineProperty(input.element, 'files', { value: [new File(['content'], 'fixture.zip')] })
  await input.trigger('change')
  await flushPromises()
  const submit = wrapper.findAll('button').find(button => button.text() === '确认导入 ZIP')!
  await submit.trigger('click')
  await flushPromises()
  expect(wrapper.get('.zip-error[role=alert]').text()).toContain('此版本不能覆盖')
  expect(wrapper.text()).toContain('fixture.zip')
  expect(wrapper.emitted('imported')).toBeUndefined()
  api.upload.mockResolvedValueOnce({ data: { created: true, skill: { id: 1 }, version: { id: 2 } } })
  await submit.trigger('click')
  await flushPromises()
  expect(wrapper.emitted('imported')).toEqual([[{ skillId: 1, versionId: 2 }]])
  wrapper.unmount()
})

it('ignores composition Enter and can return to a filtered market after checking a repository', async () => {
  api.search.mockResolvedValue({ data: { items: [{ id: '1', name: 'test', installUrl: 'https://github.com/demo/test' }] } })
  probe.mockResolvedValue(result)
  const wrapper = openDialog('market')
  await flushPromises()
  const search = wrapper.get<HTMLInputElement>('.market-query-input input')
  await search.setValue('原始搜索')
  search.element.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', isComposing: true }))
  await search.trigger('keyup', { key: 'Enter' })
  expect(api.search).toHaveBeenCalledTimes(1)
  await search.trigger('keydown', { key: 'Enter' })
  await flushPromises()
  expect(api.search).toHaveBeenCalledTimes(2)
  await wrapper.get('.inspect').trigger('click')
  await flushPromises()
  const back = wrapper.findAll('button').find(button => button.text() === '返回精选市场')!
  await back.trigger('click')
  await flushPromises()
  expect(wrapper.get<HTMLInputElement>('.market-query-input input').element.value).toBe('原始搜索')
  expect(wrapper.get('.market-subnav-pill').attributes('aria-pressed')).toBe('true')
  expect(api.search).toHaveBeenCalledTimes(2)
  wrapper.unmount()
})
