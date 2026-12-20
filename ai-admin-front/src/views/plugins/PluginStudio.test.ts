import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { reactive, type Ref } from 'vue'
import ElementPlus from 'element-plus'
import PluginStudio from './PluginStudio.vue'
import PluginReleaseDesk from './PluginReleaseDesk.vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { checkPluginDraft, debugPluginDraft, submitPluginDraft, readPluginRelease, listPluginReleases,
  decidePluginRelease, type PluginRelease } from '@/api/plugins'
import { parseEditorDocument, pluginFile, starterPackage } from './studioPackage'

vi.mock('@/api/plugins', () => ({ checkPluginDraft: vi.fn(), debugPluginDraft: vi.fn(), submitPluginDraft: vi.fn(),
  readPluginRelease: vi.fn(), listPluginReleases: vi.fn(), decidePluginRelease: vi.fn() }))
const route = reactive({ query: {} as Record<string, string>, fullPath: '/plugins/studio' })
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ push: vi.fn() }),
  onBeforeRouteLeave: vi.fn(), onBeforeRouteUpdate: vi.fn() }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('session'), platformSessionUser: ref({ permissionGrants: [] }) }
})
const global = { plugins: [ElementPlus], stubs: {
  AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot/><slot name="footer"/></div>' },
  PageHeader: { template: '<div><slot name="actions"/></div>' }, LiquidGlassLayer: true,
} }
const source = starterPackage()
const sessionId = platformSessionId as Ref<string>
const doc = parseEditorDocument(source)!
const manifest = { ...doc, extensions: doc.contributes, sha256: 'checked-hash' }
const pending: PluginRelease = { id: doc.id, name: doc.name, version: doc.version, revision: 'r1', sha256: 'checked-hash',
  status: 'PENDING', updatedAt: '2026-07-01T00:00:00Z', authorId: 1, note: '' }
const published = { ...pending, status: 'PUBLISHED' as const, revision: 'r2' }
const mockReply = (data: unknown) => ({ data }) as never
let wrapper: VueWrapper
const button = (text: string) => wrapper.findAll('button').find(b => b.text().includes(text))!
const click = async (title: string) => { await button(title).trigger('click'); await flushPromises() }
const grant = (...names: string[]) => {
  platformSessionUser.value!.permissionGrants = names.map(permissionCode => ({
    permissionCode, scopeType: 'GLOBAL' as const, scopeValue: '*',
  }))
}

beforeEach(() => {
  vi.resetAllMocks()
  grant('platform:read', 'platform:write')
  vi.mocked(checkPluginDraft).mockResolvedValue(mockReply(manifest))
  vi.mocked(debugPluginDraft).mockResolvedValue(mockReply({ result: 22, runtime: 'PROCESS', logs: ['续重 3 公斤'], elapsedMs: 30 }))
  vi.mocked(submitPluginDraft).mockResolvedValue(mockReply(pending))
  vi.mocked(listPluginReleases).mockResolvedValue(mockReply({ canManage: true, canDevelop: true, items: [pending] }))
  vi.mocked(readPluginRelease).mockResolvedValue(mockReply({ source }))
  vi.mocked(decidePluginRelease).mockResolvedValue(mockReply(published))
})
afterEach(() => wrapper?.unmount())

describe('plugin developer workflow', () => {
  it('checks the exact file before debug, preserves unrelated extensions, resets results and confirmation on edits', async () => {
    wrapper = mount(PluginStudio, { global })
    expect(button('运行测试').attributes('disabled')).toBeDefined()
    await wrapper.get('input[type=checkbox]').setValue(true)
    await click('运行测试')
    expect(wrapper.get('output').text()).toBe('22')
    expect(wrapper.text()).toContain('续重 3 公斤')
    const [file, hash, tool, inputs] = vi.mocked(debugPluginDraft).mock.calls[0]
    expect([hash, tool, JSON.parse(inputs).weight]).toEqual(['checked-hash', 'quote', 3.6])
    expect(await file.text()).toBe(source)
    await wrapper.get('textarea[aria-label="测试参数"]').setValue('{"weight":2}')
    expect(wrapper.find('output').exists()).toBe(false)
    await wrapper.get('input[aria-label="插件名称"]').setValue('新运费')
    expect(button('运行测试').attributes('disabled')).toBeDefined()
    await click('校验插件')
    const updated = JSON.parse(await vi.mocked(checkPluginDraft).mock.calls[1][0].text())
    expect(updated.name).toBe('新运费')
    expect(updated.contributes).toEqual(doc.contributes)
  })

  it('requires a separate submission and ignores a result from the previous session', async () => {
    wrapper = mount(PluginStudio, { global })
    await click('提交审核')
    expect(submitPluginDraft).not.toHaveBeenCalled()
    await click('确认提交')
    expect(submitPluginDraft).toHaveBeenCalledWith(expect.any(File), 'checked-hash')
    expect(wrapper.text()).toContain('等待管理员审核')
    let accept!: (result: never) => void
    vi.mocked(debugPluginDraft).mockReturnValueOnce(new Promise(resolve => { accept = resolve }))
    await wrapper.get('input[type=checkbox]').setValue(true)
    await click('运行测试')
    sessionId.value = 'changed'
    accept(mockReply({ result: 'old', logs: [] }))
    await flushPromises()
    expect(wrapper.find('output').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('等待管理员审核')
  })

  it('keeps local editing and checks for readers, without any draft execution or submission', async () => {
    grant('platform:read')
    wrapper = mount(PluginStudio, { global })
    expect(button('运行测试')).toBeUndefined()
    expect(button('提交审核')).toBeUndefined()
    await click('校验插件')
    expect(wrapper.text()).toContain('校验通过')
    expect(() => pluginFile('中'.repeat(360000))).toThrow(/1 MiB/)
    expect(parseEditorDocument('{"id":false}')).toBeUndefined()
  })

  it('loads the review queue on direct navigation once the parent finishes loading', async () => {
    wrapper = mount(PluginReleaseDesk, { global, props: { disabled: true } })
    expect(listPluginReleases).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('暂无发布记录')
    await wrapper.setProps({ disabled: false })
    await flushPromises()
    expect(listPluginReleases).toHaveBeenCalledTimes(1)
    expect(button('审核版本')).toBeDefined()
  })

  it('approves reviewed bytes only, and re-reads the published version for normal installation', async () => {
    wrapper = mount(PluginReleaseDesk, { global, props: { disabled: false } })
    await flushPromises()
    await click('审核版本')
    await click('发布到企业')
    expect(button('确认发布').attributes('disabled')).toBeDefined()
    await wrapper.get('input[type=checkbox]').setValue(true)
    await click('确认发布')
    expect(decidePluginRelease).toHaveBeenCalledWith(pending, 'PUBLISH', true, '')
    expect(wrapper.emitted('install')).toBeUndefined()
    await click('查看版本')
    await click('检查并安装')
    expect(readPluginRelease).toHaveBeenLastCalledWith(published)
    expect(await (wrapper.emitted('install')![0][0] as File).text()).toBe(source)
  })

  it('clears an open review when the signed-in user changes and denies stale source responses', async () => {
    wrapper = mount(PluginReleaseDesk, { global, props: { disabled: false } })
    await flushPromises()
    let accept!: (result: never) => void
    vi.mocked(readPluginRelease).mockReturnValueOnce(new Promise(resolve => { accept = resolve }))
    await click('审核版本')
    vi.mocked(listPluginReleases).mockResolvedValueOnce(mockReply({ canManage: false, canDevelop: false, items: [] }))
    sessionId.value = 'reader'
    accept(mockReply({ source }))
    await flushPromises()
    expect(wrapper.find('pre').exists()).toBe(false)
    expect(button('发布到企业')).toBeUndefined()
  })
})
