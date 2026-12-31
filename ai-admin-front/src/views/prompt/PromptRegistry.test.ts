import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent, h, nextTick } from 'vue'
import {
  createMemoryHistory,
  createRouter,
  RouterView,
  type RouteRecordRaw,
} from 'vue-router'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import PromptRegistry from './PromptRegistry.vue'
import {
  acknowledgePlatformExplorationNotice,
  markPlatformSessionAnonymous,
  markPlatformSessionAuthenticated,
  type PlatformSessionView,
} from '@/auth/platformSession'
import {
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WORKFLOW_READ,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
} from '@/auth/platformAccess'
import { providePageProjectScope } from '@/composables/usePageProjectScope'
import type { ScanProject } from '@/types/scanProject'

const apiMocks = vi.hoisted(() => ({
  getScanProjects: vi.fn(),
  listPromptTemplates: vi.fn(),
  listIndependentPromptTemplates: vi.fn(),
}))

vi.mock('@/api/scanProject', () => ({
  getScanProjects: apiMocks.getScanProjects,
}))

vi.mock('@/api/prompt', () => ({
  listPromptTemplates: (...args: unknown[]) => apiMocks.listPromptTemplates(...args),
  listIndependentPromptTemplates: apiMocks.listIndependentPromptTemplates,
  listPromptVersions: vi.fn(),
  diffPromptVersions: vi.fn(),
  publishPromptVersion: vi.fn(),
  assignPromptLabel: vi.fn(),
  renderPromptPreview: vi.fn(),
}))

const wrappers: VueWrapper[] = []
let sessionSeq = 0

function createProject(id: number, projectCode: string, name = `项目 ${id}`): ScanProject {
  return {
    id,
    name,
    projectCode,
    baseUrl: '',
    contextPath: '',
    apiCount: 0,
    status: 'created',
  }
}

function createSession(options: {
  projectCodes: string[]
  writableProjectCodes?: string[]
  globalRead?: boolean
  superAdmin?: boolean
  readPermission?: string
  flatWildcard?: boolean
}): PlatformSessionView {
  sessionSeq += 1
  const permissionGrants: PlatformSessionView['principal']['permissionGrants'] = options.projectCodes.map((projectCode) => ({
    permissionCode: options.readPermission || PLATFORM_PERMISSION_WORKFLOW_READ,
    scopeType: 'PROJECT',
    scopeValue: projectCode,
  }))
  if (options.superAdmin) permissionGrants.push({ scopeType: 'GLOBAL', scopeValue: '*', permissionCode: '*' })
  if (options.globalRead) {
    permissionGrants.push({
      permissionCode: PLATFORM_PERMISSION_WORKFLOW_READ,
      scopeType: 'GLOBAL',
      scopeValue: '*',
    })
  }
  for (const projectCode of options.writableProjectCodes ?? []) {
    permissionGrants.push({
      permissionCode: PLATFORM_PERMISSION_WORKFLOW_WRITE,
      scopeType: 'PROJECT',
      scopeValue: projectCode,
    })
  }
  return {
    sessionId: `prompt-registry-test-${sessionSeq}`,
    expiresAt: '2030-01-01T00:00:00.000Z',
    principal: {
      userId: 12,
      username: 'prompt-registry-tester',
      permissions: options.superAdmin || options.flatWildcard ? ['*'] : [options.readPermission || PLATFORM_PERMISSION_WORKFLOW_READ],
      permissionGrants,
    },
  }
}

async function mountPromptRegistry(
  path: string,
  sessionOptions: Parameters<typeof createSession>[0],
) {
  markPlatformSessionAuthenticated(createSession(sessionOptions))
  expect(acknowledgePlatformExplorationNotice()).toBe(true)

  const pinia = createPinia()
  setActivePinia(pinia)

  const routes: RouteRecordRaw[] = [
    {
      path: '/prompts',
      name: 'PromptRegistry',
      component: PromptRegistry,
      meta: {
        title: '提示词库',
        layoutMode: 'standard',
        projectScope: {
          permission: [PLATFORM_PERMISSION_WORKFLOW_READ, PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_READ],
          resourceLabel: '提示词库',
          authorizedCatalog: true,
          requiresProjectCode: true,
        },
      },
    },
  ]

  const router = createRouter({ history: createMemoryHistory(), routes })
  await router.push(path)
  await router.isReady()

  const Host = defineComponent({
    setup() {
      providePageProjectScope()
      return () => h(RouterView)
    },
  })

  const wrapper = mount(Host, {
    attachTo: document.body,
    global: {
      plugins: [pinia, router, ElementPlus],
      stubs: {
        LiquidGlassLayer: true,
        PromptDetailDrawer: true,
        PromptPublishDialog: defineComponent({
          name: 'PromptPublishDialog',
          props: { modelValue: Boolean, projectCode: String },
          emits: ['update:modelValue'],
          setup: (props) => () => h('div', {
            class: 'publish-dialog-stub',
            'data-open': String(props.modelValue),
            'data-project-code': props.projectCode || '',
          }),
        }),
      },
    },
  })
  wrappers.push(wrapper)
  await flushPromises()
  await nextTick()
  await flushPromises()
  return { wrapper, router }
}

beforeEach(() => {
  markPlatformSessionAnonymous(false)
  localStorage.clear()
  sessionStorage.clear()
  vi.clearAllMocks()
  apiMocks.getScanProjects.mockResolvedValue({
    data: [createProject(1, 'erp', 'ERP 系统'), createProject(2, 'crm', 'CRM 系统')],
  })
  apiMocks.listPromptTemplates.mockResolvedValue({ data: [] })
  apiMocks.listIndependentPromptTemplates.mockResolvedValue({ data: [] })
})

afterEach(() => {
  wrappers.splice(0).forEach((w) => w.unmount())
  markPlatformSessionAnonymous(false)
  localStorage.clear()
  sessionStorage.clear()
})

describe('PromptRegistry overview usage guidance and empty-state behavior', () => {
  it('lists standalone templates under all scope and loads only project templates after switching', async () => {
    const { wrapper, router } = await mountPromptRegistry('/prompts?scope=all', {
      projectCodes: ['erp', 'crm'],
      writableProjectCodes: ['erp'],
      globalRead: true,
      superAdmin: true,
    })

    const text = wrapper.text()
    expect(text).toContain('独立提示词按模板 ID 复用')
    expect(text).toContain('新建提示词')
    expect(apiMocks.listIndependentPromptTemplates).toHaveBeenCalledTimes(1)
    expect(apiMocks.listPromptTemplates).not.toHaveBeenCalled()

    await router.push('/prompts?projectId=1&projectCode=erp')
    await flushPromises()
    await nextTick()
    await flushPromises()

    expect(router.currentRoute.value.query).toMatchObject({ projectId: '1', projectCode: 'erp' })
    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
  })

  it('shows create button in header and empty state when a writable concrete project has no prompts', async () => {
    const { wrapper } = await mountPromptRegistry('/prompts?projectId=1&projectCode=erp', {
      projectCodes: ['erp'],
      writableProjectCodes: ['erp'],
      globalRead: false,
      superAdmin: false,
    })

    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
    const createButtons = wrapper.findAll('button').filter((btn) => btn.text().trim() === '新建提示词')
    expect(createButtons.length).toBeGreaterThanOrEqual(2)

    await createButtons[createButtons.length - 1].trigger('click')
    await nextTick()
    expect(wrapper.find('.publish-dialog-stub').attributes('data-open')).toBe('true')
    expect(wrapper.find('.publish-dialog-stub').attributes('data-project-code')).toBe('erp')
  })

  it.each([PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_READ])('uses project read grants for %s and rejects flat wildcard writes', async readPermission => {
    const { wrapper } = await mountPromptRegistry('/prompts?projectId=1&projectCode=erp', {
      projectCodes: ['erp'], readPermission, flatWildcard: true, writableProjectCodes: ['other'],
    })
    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
    expect(wrapper.findAll('button').some(btn => btn.text().trim() === '新建提示词')).toBe(false)
  })

  it('omits create action and misleading create copy when a concrete project is read-only', async () => {
    const { wrapper } = await mountPromptRegistry('/prompts?projectId=1&projectCode=erp', {
      projectCodes: ['erp'],
      writableProjectCodes: [],
      globalRead: false,
      superAdmin: false,
    })

    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
    const createButtons = wrapper.findAll('button').filter((btn) => btn.text().trim() === '新建提示词')
    expect(createButtons).toHaveLength(0)
    expect(wrapper.text()).toContain('当前项目暂无提示词模板')
    expect(wrapper.text()).toContain('当前账号仅有查看权限')
    expect(wrapper.text()).not.toContain('点击右上角「新建提示词」')
  })
})
