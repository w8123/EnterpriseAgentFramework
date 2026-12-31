import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import RegistryProjectList from './RegistryProjectList.vue'
import AiHandoffPanel from '@/components/ai-access/AiHandoffPanel.vue'
import ProjectBackgroundCard from '@/views/registry/components/ProjectBackgroundCard.vue'
import ProjectBackgroundField from '@/views/registry/components/ProjectBackgroundField.vue'
import {
  PROJECT_BACKGROUND_MAX_LENGTH,
  PROJECT_BACKGROUND_TEMPLATE,
  applyProjectBackgroundTemplate,
} from '@/views/registry/projectBackground'
import { ElMessage } from 'element-plus'
import type { ScanProject, ScanProjectUpsertRequest } from '@/types/scanProject'
import type { RegistryEnrollmentToken, RegistryEnrollmentRequest, RegistrySdkLanguage } from '@/types/registry'

const mocks = vi.hoisted(() => ({
  getScanProjects: vi.fn(),
  getScanProjectDetail: vi.fn(),
  createScanProject: vi.fn(),
  getSdkArtifactManifest: vi.fn(),
  issueRegistryEnrollment: vi.fn(),
  push: vi.fn(),
  query: {} as Record<string, string>,
  copy: vi.fn(),
  projectStore: undefined as any,
  sessionUser: {
    value: {
      userId: 1,
      username: 'admin',
      displayName: 'Admin',
      roles: ['PLATFORM_ADMIN'],
      permissions: ['*'],
      permissionGrants: [{ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' }],
    } as any,
  },
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: mocks.push, currentRoute: { value: { query: mocks.query } } }),
}))

vi.mock('@/api/scanProject', () => ({
  getScanProjects: mocks.getScanProjects,
  getScanProjectDetail: mocks.getScanProjectDetail,
  createScanProject: mocks.createScanProject,
  getSdkArtifactManifest: mocks.getSdkArtifactManifest,
}))

vi.mock('@/api/registry', () => ({
  issueRegistryEnrollment: mocks.issueRegistryEnrollment,
}))

vi.mock('element-plus', () => ({
  ElMessage: {
    error: vi.fn(),
    success: vi.fn(),
    warning: vi.fn(),
  },
}))

vi.mock('@/store/project', () => ({
  useProjectStore: () => mocks.projectStore,
}))

vi.mock('@/composables/useTheme', () => ({
  useTheme: () => ({ theme: 'light' }),
}))

vi.mock('@/auth/platformSession', () => ({ platformSessionUser: mocks.sessionUser }))

vi.mock('@/composables/useCollapsiblePageHeader', () => ({
  useCollapsiblePageHeader: () => ({
    collapsed: false,
    refreshScrollTargets: vi.fn(),
  }),
}))

function createProject(id: number, projectCode: string): ScanProject {
  return {
    id,
    name: `项目 ${id}`,
    projectCode,
    baseUrl: '',
    contextPath: '',
    apiCount: 0,
    status: 'created',
  }
}

function mountProjectList() {
  return shallowMount(RegistryProjectList, {
    global: {
      directives: {
        loading: () => {},
      },
      stubs: {
        AppDialog: {
          name: 'AppDialog',
          props: ['modelValue'],
          emits: ['close', 'update:modelValue'],
          template: '<section v-if="modelValue"><slot name="header" title-id="dialog-title" /><slot /><slot name="footer" /></section>',
        },
        CollapsibleHeaderRegion: { template: '<div><slot /></div>' },
        MetricIconBg: true,
        PageHeader: { template: '<header><slot name="actions" /></header>' },
        LiquidGlassNotice: true,
        LiquidGlassButton: true,
        LiquidGlassTabs: true,
        ElAvatar: true,
        ElButton: true,
        ElCard: true,
        ElCol: true,
        ElForm: { template: '<form><slot /></form>' },
        ElFormItem: true,
        ElInput: true,
        ElLink: true,
        ElOption: true,
        ElPagination: true,
        ElRadio: true,
        ElRadioGroup: true,
        ElRow: true,
        ElSelect: true,
        ElTable: true,
        ElTableColumn: true,
        ElTabs: true,
        ElTabPane: true,
        ElTag: true,
      },
    },
  })
}

describe('RegistryProjectList project catalog boundary', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.query = {}
    mocks.projectStore = {
      projects: [createProject(1, 'project-a'), createProject(2, 'project-b')],
      currentProjectId: 1,
    }
    mocks.sessionUser.value = {
      userId: 1,
      username: 'admin',
      displayName: 'Admin',
      roles: ['PLATFORM_ADMIN'],
      permissions: ['*'],
      permissionGrants: [{ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' }],
    }
    mocks.getScanProjects.mockResolvedValue({ data: [createProject(1, 'project-a')] })
  })

  it('does not offer market integration through project selection', async () => {
    mocks.query = { pickApiMarket: 'integrations' }
    const wrapper = mountProjectList()
    await flushPromises()
    expect(wrapper.text()).not.toContain('API 市场')
    expect(mocks.push).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('keeps server-filtered page results local and does not overwrite the global catalog', async () => {
    const wrapper = mountProjectList()
    await flushPromises()

    const loadProjects = (wrapper.vm as unknown as {
      loadProjects: (query: { keyword?: string }) => Promise<void>
    }).loadProjects
    await loadProjects({ keyword: 'project-a' })

    expect(mocks.getScanProjects).toHaveBeenLastCalledWith({ keyword: 'project-a' }, { errorFeedback: 'local' })
    expect(mocks.projectStore.projects).toHaveLength(2)
    expect(mocks.projectStore.projects.map((project: ScanProject) => project.projectCode)).toEqual([
      'project-a',
      'project-b',
    ])
    wrapper.unmount()
  })

  it('keeps the global catalog and current selection when a search returns no rows', async () => {
    const wrapper = mountProjectList()
    await flushPromises()
    const catalogBeforeSearch = mocks.projectStore.projects
    const currentProjectIdBeforeSearch = mocks.projectStore.currentProjectId
    mocks.getScanProjects.mockResolvedValueOnce({ data: [] })

    const loadProjects = (wrapper.vm as unknown as {
      loadProjects: (query: { keyword?: string }) => Promise<void>
    }).loadProjects
    await loadProjects({ keyword: 'missing' })

    expect(mocks.projectStore.projects).toBe(catalogBeforeSearch)
    expect(mocks.projectStore.currentProjectId).toBe(currentProjectIdBeforeSearch)
    wrapper.unmount()
  })

  it('keeps the global catalog and current selection when the page request fails', async () => {
    const wrapper = mountProjectList()
    await flushPromises()
    const catalogBeforeFailure = mocks.projectStore.projects
    const currentProjectIdBeforeFailure = mocks.projectStore.currentProjectId
    mocks.getScanProjects.mockRejectedValueOnce(new Error('project page unavailable'))

    const loadProjects = (wrapper.vm as unknown as {
      loadProjects: (query: { keyword?: string }) => Promise<void>
    }).loadProjects
    await loadProjects({ keyword: 'project-a' })

    expect(mocks.projectStore.projects).toBe(catalogBeforeFailure)
    expect(mocks.projectStore.currentProjectId).toBe(currentProjectIdBeforeFailure)
    wrapper.unmount()
  })

  it('requires global platform:write grant for creating new projects rather than project-only write', async () => {
    mocks.sessionUser.value = {
      userId: 2,
      username: 'dev',
      displayName: 'Dev',
      roles: ['PROJECT_DEVELOPER'],
      permissions: ['platform:read', 'platform:write'],
      permissionGrants: [
        { permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'project-a' },
      ],
    }
    const wrapper = mountProjectList()
    await flushPromises()
    expect(wrapper.find('header').findAllComponents({ name: 'LiquidGlassButton' })).toHaveLength(0)
    wrapper.unmount()
  })
})

interface EnrollmentState {
  sdkForm: RegistryEnrollmentRequest & { name: string; baseUrl: string; sdkLanguage: RegistrySdkLanguage; projectBackground: string }
  scanForm: ScanProjectUpsertRequest
  projects: ScanProject[]
  saving: boolean
  accessDialogVisible: boolean
  accessDialogMode: 'ai' | 'manual'
  accessDialogTab: 'sdk' | 'scan'
  enrollmentDialogVisible: boolean
  enrollmentDialogMode: 'ai' | 'manual'
  enrollmentRegistered: boolean
  issuedEnrollment: RegistryEnrollmentToken | null
  enrollmentProject: RegistryEnrollmentRequest | null
  enrollmentLanguage: RegistrySdkLanguage
  enrollmentTokenVisible: boolean
  enrollmentSnippet: string
  enrollmentError: string
  retryEnrollmentError: string
  openAccessDialog: () => void
  switchAccessDialogMode: (mode: 'ai' | 'manual', tab?: 'sdk' | 'scan') => void
  saveSdkProject: () => Promise<void>
  saveScanProject: () => Promise<void>
  projectDescription: (project: ScanProject) => string
  goDetail: (project: ScanProject) => void
  regenerateEnrollment: () => Promise<void>
  copyEnrollmentSnippet: () => Promise<void>
  copyEnrollmentToken: () => Promise<void>
  statusLabel: (project: ScanProject) => string
  loadProjects: (query: { sdkRegistrationStatus: 'PENDING' }) => Promise<boolean>
}

describe('RegistryProjectList SDK enrollment handoff', () => {
  const enrollment: RegistryEnrollmentToken = {
    enrollmentToken: 'test-only-enrollment-token',
    projectCode: 'bzjs21',
    expiresAt: '2026-10-12T08:00:00Z',
    ttlHours: 72,
  }
  const pendingProject: ScanProject = {
    ...createProject(21, enrollment.projectCode),
    name: '班组建设21',
    projectKind: 'REGISTERED',
    sdkRegistrationStatus: 'PENDING',
    sdkLanguage: 'java',
    baseUrl: 'http://127.0.0.1:8080',
    contextPath: '/teams',
  }

  beforeEach(() => {
    vi.clearAllMocks()
    mocks.sessionUser.value = {
      userId: 1,
      username: 'admin',
      displayName: 'Admin',
      roles: ['PLATFORM_ADMIN'],
      permissions: ['*'],
      permissionGrants: [{ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' }],
    }
    mocks.getScanProjects.mockResolvedValue({ data: [] })
    mocks.issueRegistryEnrollment.mockResolvedValue({ data: enrollment })
    mocks.getSdkArtifactManifest.mockResolvedValue({
      data: { sdkArtifacts: [], skillPackageUrl: '/api/ai-assist/skills/reachai-onboarding/latest.zip' },
    })
    mocks.copy.mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: mocks.copy },
    })
  })

  function prepareForm() {
    const wrapper = mountProjectList()
    const state = wrapper.vm as unknown as EnrollmentState
    state.openAccessDialog()
    state.switchAccessDialogMode('manual', 'sdk')
    Object.assign(state.sdkForm, {
      projectCode: ' bzjs21 ',
      name: ' 班组建设21 ',
      environment: ' test ',
      owner: ' 项目负责人 ',
      visibility: 'PROJECT',
      baseUrl: ' http://127.0.0.1:8080 ',
      contextPath: ' /teams ',
    })
    return { wrapper, state }
  }

  it('submits project metadata with issuance and loads the pending project before registration', async () => {
    const { wrapper, state } = prepareForm()
    mocks.getScanProjects.mockResolvedValue({ data: [pendingProject] })
    await state.saveSdkProject()

    expect(mocks.issueRegistryEnrollment).toHaveBeenCalledWith({
      projectCode: 'bzjs21',
      name: '班组建设21',
      environment: 'test',
      owner: '项目负责人',
      visibility: 'PROJECT',
      baseUrl: 'http://127.0.0.1:8080',
      contextPath: '/teams',
      sdkLanguage: 'java',
      createOnly: true,
    })
    expect(mocks.createScanProject).not.toHaveBeenCalled()
    expect(state.projects).toEqual([pendingProject])
    expect(state.statusLabel(state.projects[0])).toBe('待接入')
    expect(state.enrollmentSnippet).toContain(`url: \${REACHAI_REGISTRY_URL:${window.location.origin}}`)
    for (const line of [
      'code: "bzjs21"',
      'name: "班组建设21"',
      'environment: "test"',
      'owner: "项目负责人"',
      'visibility: "PROJECT"',
      'base-url: "http://127.0.0.1:8080"',
      'context-path: "/teams"',
      'scan-mode: ANNOTATED_ONLY',
      'sync-on-startup: false',
    ]) expect(state.enrollmentSnippet).toContain(line)
    expect(state.accessDialogVisible).toBe(false)
    expect(state.enrollmentDialogVisible).toBe(true)
    expect(state.enrollmentDialogMode).toBe('manual')
    wrapper.unmount()
  })

  it('keeps the submitted identity if the form changes while token issuance is pending', async () => {
    let finish: (result: { data: RegistryEnrollmentToken }) => void = () => {}
    mocks.issueRegistryEnrollment.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const { wrapper, state } = prepareForm()
    const pending = state.saveSdkProject()
    state.sdkForm.name = '另一个项目'
    state.sdkForm.baseUrl = 'http://localhost:9999'
    finish({ data: enrollment })
    await pending

    expect(state.enrollmentSnippet).toContain('name: "班组建设21"')
    expect(state.enrollmentSnippet).toContain('base-url: "http://127.0.0.1:8080"')
    expect(state.enrollmentSnippet).not.toContain('另一个项目')
    wrapper.unmount()
  })

  it('quotes colons, quotes and line breaks in user-entered metadata as YAML strings', async () => {
    const { wrapper, state } = prepareForm()
    state.sdkForm.name = '班组: "二十一"\n测试'
    await state.saveSdkProject()

    expect(state.enrollmentSnippet).toContain('name: "班组: \\"二十一\\"\\n测试"')
    wrapper.unmount()
  })

  it('loads installers before registration and copies the token separately from the configuration', async () => {
    const { wrapper, state } = prepareForm()
    await state.saveSdkProject()

    expect(mocks.copy).not.toHaveBeenCalled()
    await flushPromises()
    expect(mocks.getSdkArtifactManifest).toHaveBeenCalledOnce()
    expect(state.enrollmentTokenVisible).toBe(false)
    expect(state.enrollmentSnippet).toContain('enrollment-token: ${REACHAI_REGISTRY_ENROLLMENT_TOKEN}')
    expect(state.enrollmentSnippet).not.toContain(enrollment.enrollmentToken)
    await state.copyEnrollmentSnippet()
    expect(mocks.copy).toHaveBeenNthCalledWith(1, state.enrollmentSnippet)
    await state.copyEnrollmentToken()
    expect(mocks.copy).toHaveBeenNthCalledWith(2, enrollment.enrollmentToken)
    wrapper.unmount()
  })

  it('clears the token as soon as the dialog closes and keeps the pending project in the list', async () => {
    const { wrapper, state } = prepareForm()
    mocks.getScanProjects.mockResolvedValue({ data: [pendingProject] })
    await state.saveSdkProject()
    state.enrollmentTokenVisible = true
    wrapper.findAllComponents({ name: 'AppDialog' })[1].vm.$emit('close')

    expect(state.issuedEnrollment).toBeNull()
    expect(state.enrollmentProject).toBeNull()
    expect(state.enrollmentSnippet).toBe('')
    expect(state.enrollmentTokenVisible).toBe(false)
    expect(state.projects).toEqual([pendingProject])
    expect(mocks.issueRegistryEnrollment).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('resumes pending projects in AI mode by default and switches to manual token issuance on demand', async () => {
    const wrapper = mountProjectList()
    const state = wrapper.vm as unknown as EnrollmentState
    state.goDetail({ ...pendingProject, sdkLanguage: 'php' })
    await flushPromises()

    expect(state.enrollmentDialogVisible).toBe(true)
    expect(state.enrollmentDialogMode).toBe('ai')
    expect(state.enrollmentLanguage).toBe('php')
    expect(state.enrollmentProject?.baseUrl).toBe(pendingProject.baseUrl)
    expect(state.issuedEnrollment).toBeNull()
    expect(mocks.issueRegistryEnrollment).not.toHaveBeenCalled()
    expect(mocks.getSdkArtifactManifest).not.toHaveBeenCalled()
    expect(mocks.push).not.toHaveBeenCalled()

    const enrollmentDialog = wrapper.findAllComponents({ name: 'AppDialog' })[1]
    const handoffPanel = enrollmentDialog.findComponent(AiHandoffPanel)
    expect(handoffPanel.exists()).toBe(true)
    expect(handoffPanel.props('scenario')).toBe('project-onboarding')
    expect(handoffPanel.props('active')).toBe(true)
    expect(handoffPanel.props('context')).toEqual({ projectCode: 'bzjs21' })
    expect(enrollmentDialog.find('[data-testid="enrollment-switch-manual"]').exists()).toBe(true)

    state.enrollmentDialogMode = 'manual'
    await flushPromises()
    expect(mocks.getSdkArtifactManifest).toHaveBeenCalledOnce()

    await state.regenerateEnrollment()
    expect(mocks.issueRegistryEnrollment).toHaveBeenCalledWith({ projectCode: pendingProject.projectCode, projectId: pendingProject.id })
    expect(state.issuedEnrollment).toEqual(enrollment)
    expect(state.enrollmentTokenVisible).toBe(false)
    expect(enrollmentDialog.find('[data-testid="enrollment-switch-ai"]').exists()).toBe(true)
    expect(JSON.stringify(handoffPanel.props('context'))).not.toContain(enrollment.enrollmentToken)
    wrapper.unmount()
  })

  it('refreshes pending status when the page becomes visible and opens the registered project detail', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    mocks.getScanProjects.mockResolvedValue({ data: [pendingProject] })
    const wrapper = mountProjectList()
    const state = wrapper.vm as unknown as EnrollmentState
    await flushPromises()
    const registered = { ...pendingProject, sdkRegistrationStatus: 'REGISTERED' } satisfies ScanProject
    mocks.getScanProjects.mockResolvedValue({ data: [registered] })

    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()

    expect(state.statusLabel(state.projects[0])).toBe('已注册')
    expect(state.statusLabel({ ...registered, projectKind: 'REGISTERED', sdkRegistrationStatus: null,
      registryStatusSummary: 'REGISTERED' })).toBe('注册状态未知')
    state.goDetail(state.projects[0])
    expect(mocks.push).toHaveBeenCalledWith('/registry/projects/bzjs21')
    expect(state.enrollmentDialogVisible).toBe(false)
    wrapper.unmount()
    hidden.mockRestore()
  })

  it('confirms registration in an open dialog when its project leaves the pending-only list', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    mocks.getScanProjects.mockResolvedValue({ data: [pendingProject] })
    const wrapper = mountProjectList()
    const state = wrapper.vm as unknown as EnrollmentState
    await state.loadProjects({ sdkRegistrationStatus: 'PENDING' })
    state.goDetail(pendingProject)
    mocks.getScanProjects.mockResolvedValue({ data: [] })
    mocks.getScanProjectDetail.mockResolvedValue({ data: { ...pendingProject, sdkRegistrationStatus: 'REGISTERED' } })

    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()

    expect(state.enrollmentRegistered).toBe(true)
    expect(mocks.getScanProjectDetail).toHaveBeenCalledWith(pendingProject.id, { errorFeedback: 'local' })
    expect(state.projects).toEqual([])
    wrapper.unmount()
    hidden.mockRestore()
  })

  it('blocks duplicate issuance while pending and preserves the form for a failed request', async () => {
    let fail: (reason: Error) => void = () => {}
    mocks.issueRegistryEnrollment.mockReturnValueOnce(new Promise((_, reject) => { fail = reject }))
    const { wrapper, state } = prepareForm()
    const pending = state.saveSdkProject()
    await state.saveSdkProject()
    expect(mocks.issueRegistryEnrollment).toHaveBeenCalledTimes(1)
    expect(state.saving).toBe(true)
    fail(new Error('request failed'))
    await pending

    expect(state.saving).toBe(false)
    expect(state.accessDialogVisible).toBe(true)
    expect(state.enrollmentDialogVisible).toBe(false)
    expect(state.enrollmentError).toContain('填写的信息已保留')
    expect(state.sdkForm.name).toBe(' 班组建设21 ')
    expect(state.issuedEnrollment).toBeNull()
    wrapper.unmount()
  })

  it('opens project onboarding in AI mode by default with header switches to manual SDK and OpenAPI import', async () => {
    const wrapper = mountProjectList()
    const state = wrapper.vm as unknown as EnrollmentState
    await flushPromises()

    const headerActions = wrapper.find('header').findAllComponents({ name: 'LiquidGlassButton' })
    expect(headerActions).toHaveLength(1)

    state.openAccessDialog()
    await flushPromises()

    const accessDialog = wrapper.findAllComponents({ name: 'AppDialog' })[0]
    const aiPanel = accessDialog.findComponent(AiHandoffPanel)
    expect(aiPanel.exists()).toBe(true)
    expect(aiPanel.props('scenario')).toBe('project-onboarding')
    expect(aiPanel.props('active')).toBe(true)
    expect(accessDialog.find('[data-testid="project-access-manual"]').exists()).toBe(true)
    expect(accessDialog.find('[data-testid="project-access-openapi"]').exists()).toBe(true)
    expect(accessDialog.findComponent({ name: 'LiquidGlassTabs' }).exists()).toBe(false)

    state.switchAccessDialogMode('manual', 'scan')
    await flushPromises()
    expect(state.accessDialogMode).toBe('manual')
    expect(state.accessDialogTab).toBe('scan')
    expect(accessDialog.findComponent({ name: 'LiquidGlassTabs' }).exists()).toBe(true)
    expect(accessDialog.find('[data-testid="project-access-back-ai"]').exists()).toBe(true)
    expect(accessDialog.find('[aria-label="扫描项目接入方式"]').exists()).toBe(false)

    state.switchAccessDialogMode('manual', 'sdk')
    await flushPromises()
    expect(state.accessDialogTab).toBe('sdk')
    const accessButtons = accessDialog.findAllComponents({ name: 'LiquidGlassButton' })
    expect(accessButtons.length).toBeGreaterThanOrEqual(3)

    state.goDetail(pendingProject)
    await flushPromises()
    const enrollmentDialog = wrapper.findAllComponents({ name: 'AppDialog' })[1]
    const enrollmentHandoff = enrollmentDialog.findComponent(AiHandoffPanel)
    expect(enrollmentHandoff.exists()).toBe(true)
    expect(enrollmentHandoff.props('scenario')).toBe('project-onboarding')
    expect(enrollmentHandoff.props('context')).toEqual({ projectCode: 'bzjs21' })

    state.enrollmentDialogMode = 'manual'
    await flushPromises()
    expect(enrollmentDialog.findComponent(AiHandoffPanel).exists()).toBe(false)
    expect(enrollmentDialog.find('[data-testid="enrollment-switch-ai"]').exists()).toBe(true)
    const enrollmentButtons = enrollmentDialog.findAllComponents({ name: 'LiquidGlassButton' })
    expect(enrollmentButtons.length).toBeGreaterThanOrEqual(4)
    wrapper.unmount()
  })

  it('submits optional multi-line projectBackground on SDK and OpenAPI creation, omits blank, and enforces 3000 UTF-16 max', async () => {
    const { wrapper, state } = prepareForm()
    const background = '【系统用途】\n负责集团订单履约与逆向退款。\n【核心规则】\n退款金额超过 5000 元须走财务二级审批。'
    state.sdkForm.projectBackground = `  ${background}\r\n  `
    mocks.getScanProjects.mockResolvedValue({ data: [{ ...pendingProject, projectBackground: background, description: 'test 环境 · http://127.0.0.1:8080' }] })

    await state.saveSdkProject()
    expect(mocks.issueRegistryEnrollment).toHaveBeenCalledWith(expect.objectContaining({
      projectCode: 'bzjs21',
      projectBackground: background,
      createOnly: true,
    }))
    // Generated environment description stays untouched and separate from projectBackground
    expect(state.projectDescription(state.projects[0])).toBe('test 环境 · http://127.0.0.1:8080')

    // Reject >3000 UTF-16 code units on SDK creation
    mocks.issueRegistryEnrollment.mockClear()
    state.openAccessDialog()
    state.switchAccessDialogMode('manual', 'sdk')
    Object.assign(state.sdkForm, {
      projectCode: 'over-limit',
      name: '超长项目',
      baseUrl: 'http://127.0.0.1:8080',
      projectBackground: '中'.repeat(PROJECT_BACKGROUND_MAX_LENGTH + 1),
    })
    await state.saveSdkProject()
    expect(ElMessage.warning).toHaveBeenCalledWith(`项目背景不能超过 ${PROJECT_BACKGROUND_MAX_LENGTH} 个字符`)
    expect(mocks.issueRegistryEnrollment).not.toHaveBeenCalled()

    // OpenAPI creation: omit blank projectBackground
    mocks.createScanProject.mockResolvedValue({ data: createProject(30, 'legacy-crm') })
    state.openAccessDialog()
    state.switchAccessDialogMode('manual', 'scan')
    Object.assign(state.scanForm, {
      name: 'Legacy CRM',
      projectCode: 'legacy-crm',
      baseUrl: 'http://127.0.0.1:18602',
      specFile: 'openapi.json',
      specContent: '{"openapi":"3.0.0"}',
      projectBackground: '   \n  ',
    })
    await state.saveScanProject()
    expect(mocks.createScanProject).toHaveBeenCalledTimes(1)
    expect('projectBackground' in mocks.createScanProject.mock.calls[0][0]).toBe(false)

    // OpenAPI creation: include non-blank projectBackground
    mocks.createScanProject.mockClear()
    state.openAccessDialog()
    expect(state.scanForm).toMatchObject({ specFile: '', specContent: '', projectBackground: '' })
    state.switchAccessDialogMode('manual', 'scan')
    Object.assign(state.scanForm, {
      name: 'Legacy CRM 2',
      projectCode: 'legacy-crm-2',
      baseUrl: 'http://127.0.0.1:18602',
      specFile: 'openapi.json',
      specContent: '{"openapi":"3.0.0"}',
      projectBackground: background,
    })
    await state.saveScanProject()
    expect(mocks.createScanProject).toHaveBeenCalledWith(expect.objectContaining({
      name: 'Legacy CRM 2',
      projectBackground: background,
    }))
    wrapper.unmount()
  })
})

describe('ProjectBackgroundCard and ProjectBackgroundField contracts', () => {
  const buttonStub = {
    name: 'LiquidGlassButton',
    props: ['disabled'],
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>',
  }
  const cardStub = {
    name: 'LiquidGlassCard',
    template: '<section><slot /></section>',
  }
  const inputStub = {
    name: 'ElInput',
    props: ['modelValue', 'disabled', 'maxlength'],
    emits: ['update:modelValue'],
    template: '<textarea :value="modelValue" :disabled="disabled" :maxlength="maxlength" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  }

  it('renders plain text without interpreting HTML, supports expand/collapse, and resets on project switch', async () => {
    const unsafeLongText = [
      '<script>window.__xss = true</script><img src=x onerror="alert(1)">',
      ...Array.from({ length: 8 }, (_, idx) => `模块 ${idx + 1}：负责核心单据流转与权限校验规则说明`),
      '【末尾段落】采购结算最终一致性约束',
    ].join('\n')

    const card = shallowMount(ProjectBackgroundCard, {
      props: {
        projectBackground: unsafeLongText,
        canWrite: false,
        resetKey: '1:orders',
      },
      global: {
        stubs: {
          LiquidGlassCard: cardStub,
          LiquidGlassButton: buttonStub,
        },
      },
    })

    const content = card.find('[data-testid="project-background-content"]')
    expect(content.exists()).toBe(true)
    expect(content.find('script').exists()).toBe(false)
    expect(content.find('img').exists()).toBe(false)
    expect(content.text()).toContain('<script>window.__xss = true</script>')
    expect(content.text()).not.toContain('【末尾段落】')
    expect(card.find('[data-testid="project-background-edit"]').exists()).toBe(false)

    const toggle = card.find('[data-testid="project-background-toggle"]')
    expect(toggle.exists()).toBe(true)
    expect(toggle.attributes('aria-expanded')).toBe('false')
    expect(toggle.text()).toContain('展开全文')

    await toggle.trigger('click')
    expect(toggle.attributes('aria-expanded')).toBe('true')
    expect(toggle.text()).toContain('收起')
    expect(card.find('[data-testid="project-background-content"]').text()).toContain('【末尾段落】采购结算最终一致性约束')

    // Switching to another project resets expanded state immediately
    await card.setProps({ resetKey: '2:billing' })
    expect(card.find('[data-testid="project-background-toggle"]').attributes('aria-expanded')).toBe('false')
    expect(card.find('[data-testid="project-background-content"]').text()).not.toContain('【末尾段落】')
    card.unmount()
  })

  it('renders empty guidance and respects write permission and detail-unavailable state', async () => {
    const emptyWritable = shallowMount(ProjectBackgroundCard, {
      props: { projectBackground: '', canWrite: true, detailUnavailable: false },
      global: { stubs: { LiquidGlassCard: cardStub, LiquidGlassButton: buttonStub } },
    })
    expect(emptyWritable.find('[data-testid="project-background-empty"]').text()).toContain('介绍系统用途')
    const editBtn = emptyWritable.find('[data-testid="project-background-edit"]')
    expect(editBtn.exists()).toBe(true)
    expect(editBtn.text()).toContain('填写项目背景')
    await editBtn.trigger('click')
    expect(emptyWritable.emitted('edit')).toHaveLength(1)

    await emptyWritable.setProps({ canWrite: false })
    expect(emptyWritable.find('[data-testid="project-background-edit"]').exists()).toBe(false)

    await emptyWritable.setProps({ canWrite: true, detailUnavailable: true })
    expect(emptyWritable.find('[data-testid="project-background-empty"]').text()).toContain('项目扩展信息暂不可用')
    expect(emptyWritable.find('[data-testid="project-background-edit"]').exists()).toBe(false)
    emptyWritable.unmount()
  })

  it('inserts or appends template without overwriting existing user content and keeps undefined when untouched', async () => {
    const field = shallowMount(ProjectBackgroundField, {
      props: { modelValue: undefined },
      global: { stubs: { LiquidGlassButton: buttonStub, ElInput: inputStub } },
    })

    // Untouched field does not emit so undefined stays omitted
    expect(field.emitted('update:modelValue')).toBeUndefined()
    expect(field.find('[data-testid="project-background-guidance"]').text()).toContain('本项目智能体在对话中会参考')
    expect(field.find('[data-testid="project-background-guidance"]').text()).toContain('勿填写')

    // Clicking template on empty fills full editable template
    await field.find('[data-testid="project-background-template-btn"]').trigger('click')
    expect(field.emitted('update:modelValue')?.[0]).toEqual([PROJECT_BACKGROUND_TEMPLATE])

    // When user already wrote custom content, template appends missing sections without overwriting existing content
    const existing = '本项目是制造业 MES 生产执行系统，核心对接工单与质检。'
    await field.setProps({ modelValue: existing })
    expect(field.find('[data-testid="project-background-template-btn"]').text()).toContain('补充模板')
    await field.find('[data-testid="project-background-template-btn"]').trigger('click')
    const nextEmitted = field.emitted('update:modelValue')?.[1]?.[0] as string
    expect(nextEmitted.startsWith(existing)).toBe(true)
    expect(nextEmitted).toContain('【系统用途】')
    expect(nextEmitted).toContain('【核心模块】')
    expect(nextEmitted).toContain('【业务术语】')
    expect(nextEmitted).toContain('【核心规则】')

    // Never overwrites or exceeds 3000 UTF-16 code units when remaining room is insufficient
    const nearLimit = '业务规则说明'.repeat(495) // 2970 UTF-16 chars
    const guarded = applyProjectBackgroundTemplate(nearLimit)
    expect(guarded).toEqual({ applied: false, value: nearLimit, reason: 'exceeds_max_length' })
    field.unmount()
  })
})
