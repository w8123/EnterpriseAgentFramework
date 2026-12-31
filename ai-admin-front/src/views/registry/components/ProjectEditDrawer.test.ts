import { reactive } from 'vue'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, expect, it, vi } from 'vitest'
import type { ScanProject, ScanProjectUpsertRequest } from '@/types/scanProject'
import type { ProjectEditSection } from '../composables/useRegistryProjectDetailActions'
import ProjectEditDrawer from './ProjectEditDrawer.vue'

enableAutoUnmount(afterEach)
vi.mock('./ProjectBackgroundDraft.vue', () => ({
  default: { template: '<button @click="$emit(\'apply\', \'起草的内容\')">AI 起草</button>' },
}))

const overlay = {
  props: ['modelValue', 'title', 'beforeClose'],
  template: '<section v-if="modelValue"><slot name="header" /><slot /><footer><slot name="footer" /></footer></section>',
}

async function render(initialSection: ProjectEditSection = 'basic', overrides: Partial<ScanProject> = {}, unavailable = false) {
  const project: ScanProject = {
    id: 4, name: '订单中心', projectCode: 'orders', projectKind: 'REGISTERED', visibility: 'PRIVATE',
    environment: 'test', baseUrl: 'https://api.example.com', contextPath: '/api', apiCount: 0, status: 'created',
    registryCredentialConfigured: true, ...overrides,
  }
  const form = reactive<ScanProjectUpsertRequest>({
    name: project.name, projectCode: project.projectCode, projectKind: project.projectKind, visibility: project.visibility,
    baseUrl: project.baseUrl, contextPath: project.contextPath, projectBackground: project.projectBackground,
  })
  const credentials = reactive({ appKey: '', appSecret: '' })
  const save = vi.fn(async (): Promise<ProjectEditSection | undefined> => undefined)
  const upload = vi.fn(async () => {})
  const ui = mount(ProjectEditDrawer, {
    props: {
      modelValue: true, initialSection, project, form, credentials, sdk: project.projectKind === 'REGISTERED',
      saving: false, backgroundUnavailable: unavailable, pages: [], actions: [], save, upload,
    },
    global: { plugins: [ElementPlus], stubs: { AppDrawer: overlay, AppDialog: overlay, LiquidGlassLayer: true } },
  })
  await flushPromises()
  const click = async (label: string) => {
    const button = ui.findAll('button, [role=tab]').find(item => item.text().trim() === label)
    expect(button, label).toBeDefined()
    await button!.trigger('click')
    await flushPromises()
  }
  return { ui, form, credentials, save, upload, click }
}

it('keeps a single draft across tabs, protects dirty data and starts with an immutable project code', async () => {
  const { ui, click, form } = await render()
  expect(ui.get('[aria-selected=true]').text()).toContain('基本信息')
  expect(ui.get('input[readonly]').element).toMatchObject({ value: 'orders' })
  expect(ui.get('footer button.el-button--primary').attributes('disabled')).toBeDefined()
  await ui.get('[aria-label="复制项目编码"]').trigger('click')
  expect(ui.emitted('copyCode')).toEqual([['orders']])
  await ui.get('input[placeholder="项目名称"]').setValue('采购订单')
  await click('项目背景')
  await click('AI 起草')
  await click('基本信息')
  expect(form).toMatchObject({ name: '采购订单', projectBackground: '起草的内容' })
  await click('取消')
  expect(ui.emitted('update:modelValue')).toBeUndefined()
  await click('继续编辑')
  expect(form.name).toBe('采购订单')
  await click('取消')
  await click('放弃更改')
  expect(ui.emitted('update:modelValue')).toEqual([[false]])
})

it('opens the connection tab directly, keeps the secret masked, and moves to the failing tab after validation', async () => {
  const { ui, credentials, save, click } = await render('connect')
  expect(ui.get('[aria-selected=true]').text()).toContain('系统连接')
  expect(ui.get('input[type=password]').element).toMatchObject({ value: '' })
  await ui.get('input[type=password]').setValue('secret')
  expect(credentials.appSecret).toBe('secret')
  save.mockResolvedValueOnce('basic')
  await click('保存更改')
  expect(save).toHaveBeenCalledOnce()
  expect(ui.get('[aria-selected=true]').text()).toContain('基本信息')
})

it('keeps background editing and AI drafting unavailable if the project detail failed to load', async () => {
  const { ui } = await render('background', {}, true)
  expect(ui.text()).toContain('已保留原背景')
  expect(ui.get('textarea').attributes('disabled')).toBeDefined()
  expect(ui.text()).not.toContain('AI 起草')
})

it('offers OpenAPI replacement and Context Path on hybrid projects without exposing SDK credentials', async () => {
  const { ui, upload } = await render('connect', { projectKind: 'HYBRID', openapiDocumentUploaded: true, specFile: 'api.yaml' })
  expect(ui.text()).toContain('已上传：api.yaml')
  expect(ui.text()).toContain('Context Path')
  expect(ui.text()).not.toContain('App Secret')
  await ui.get('input[type=file]').trigger('change')
  expect(upload).toHaveBeenCalledOnce()
})

it('does not present SDK credentials before registration completes', async () => {
  const { ui } = await render('connect', { sdkRegistrationStatus: 'PENDING' })
  expect(ui.text()).toContain('首次注册完成后可管理对接凭据')
  expect(ui.find('input[type=password]').exists()).toBe(false)
})
