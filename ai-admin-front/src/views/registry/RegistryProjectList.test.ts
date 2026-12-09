import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import RegistryProjectList from './RegistryProjectList.vue'
import AiHandoffPanel from '@/components/ai-access/AiHandoffPanel.vue'
import type { ScanProject } from '@/types/scanProject'
import type { RegistryEnrollmentToken, RegistryProjectRegisterRequest, RegistrySdkLanguage } from '@/types/registry'

const mocks = vi.hoisted(() => ({
  getScanProjects: vi.fn(),
  getScanProjectDetail: vi.fn(),
  createScanProject: vi.fn(),
  getSdkArtifactManifest: vi.fn(),
  issueRegistryEnrollment: vi.fn(),
  push: vi.fn(),
  copy: vi.fn(),
  projectStore: undefined as any,
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: mocks.push }),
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

vi.mock('@/auth/usePlatformCan', () => ({ usePlatformCan: () => ({ can: () => true }) }))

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
    toolCount: 0,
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
    mocks.projectStore = {
      projects: [createProject(1, 'project-a'), createProject(2, 'project-b')],
      currentProjectId: 1,
    }
    mocks.getScanProjects.mockResolvedValue({ data: [createProject(1, 'project-a')] })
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
})

interface EnrollmentState {
  sdkForm: RegistryProjectRegisterRequest & { sdkLanguage: RegistrySdkLanguage }
  projects: ScanProject[]
  saving: boolean
  accessDialogVisible: boolean
  accessDialogMode: 'ai' | 'manual'
  accessDialogTab: 'sdk' | 'scan'
  enrollmentDialogVisible: boolean
  enrollmentDialogMode: 'ai' | 'manual'
  enrollmentRegistered: boolean
  issuedEnrollment: RegistryEnrollmentToken | null
  enrollmentProject: RegistryProjectRegisterRequest | null
  enrollmentLanguage: RegistrySdkLanguage
  enrollmentTokenVisible: boolean
  enrollmentSnippet: string
  enrollmentError: string
  retryEnrollmentError: string
  openAccessDialog: (target?: 'ai' | 'sdk' | 'scan') => void
  switchAccessDialogMode: (mode: 'ai' | 'manual', tab?: 'sdk' | 'scan') => void
  saveSdkProject: () => Promise<void>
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
    state.openAccessDialog('sdk')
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
    expect(handoffPanel.props('scenario')).toBe('project-workbench-onboarding')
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

    state.openAccessDialog('ai')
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
    expect(enrollmentHandoff.props('scenario')).toBe('project-workbench-onboarding')
    expect(enrollmentHandoff.props('context')).toEqual({ projectCode: 'bzjs21' })

    state.enrollmentDialogMode = 'manual'
    await flushPromises()
    expect(enrollmentDialog.findComponent(AiHandoffPanel).exists()).toBe(false)
    expect(enrollmentDialog.find('[data-testid="enrollment-switch-ai"]').exists()).toBe(true)
    const enrollmentButtons = enrollmentDialog.findAllComponents({ name: 'LiquidGlassButton' })
    expect(enrollmentButtons.length).toBeGreaterThanOrEqual(4)
    wrapper.unmount()
  })
})
