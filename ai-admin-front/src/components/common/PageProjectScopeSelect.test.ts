import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent, h, nextTick } from 'vue'
import {
  createMemoryHistory,
  createRouter,
  RouterView,
  type RouteRecordRaw,
} from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import PageProjectScopeSelect from './PageProjectScopeSelect.vue'
import ProjectScopeState from './ProjectScopeState.vue'
import {
  acknowledgePlatformExplorationNotice,
  markPlatformSessionAnonymous,
  markPlatformSessionAuthenticated,
  type PlatformSessionView,
} from '@/auth/platformSession'
import { PLATFORM_PERMISSION_AGENT_READ } from '@/auth/platformAccess'
import { providePageProjectScope, usePageProjectScope } from '@/composables/usePageProjectScope'
import { useProjectStore } from '@/store/project'
import type { ScanProject } from '@/types/scanProject'

const mocks = vi.hoisted(() => ({
  getScanProjects: vi.fn(),
}))

vi.mock('@/api/scanProject', () => ({
  getScanProjects: mocks.getScanProjects,
}))

function createProject(id: number, projectCode: string | null): ScanProject {
  return {
    id,
    name: `项目 ${id}`,
    projectCode: projectCode ?? undefined,
    baseUrl: '',
    contextPath: '',
    toolCount: 0,
    status: 'created',
  }
}

function createSession(
  sessionId: string,
  projectCodes: string[],
  globalRead = false,
): PlatformSessionView {
  const permissionGrants: PlatformSessionView['principal']['permissionGrants'] = projectCodes.map((projectCode) => ({
    permissionCode: PLATFORM_PERMISSION_AGENT_READ,
    scopeType: 'PROJECT',
    scopeValue: projectCode,
  }))
  if (globalRead) {
    permissionGrants.push({
      permissionCode: PLATFORM_PERMISSION_AGENT_READ,
      scopeType: 'GLOBAL',
      scopeValue: '*',
    })
  }
  return {
    sessionId,
    expiresAt: '2030-01-01T00:00:00.000Z',
    principal: {
      userId: 7,
      username: 'page-scope-select-test',
      permissions: ['*'],
      permissionGrants,
    },
  }
}

const ElSelectStub = defineComponent({
  name: 'ElSelect',
  props: {
    modelValue: { type: [Number, String], default: null },
    loading: Boolean,
    placeholder: { type: String, default: '' },
  },
  emits: ['update:modelValue', 'change', 'visible-change'],
  setup: (props, { attrs, slots }) => () => h(
    'div',
    { ...attrs, class: ['el-select-stub', attrs.class] },
    [slots.default?.(), h('span', { class: 'select-state' }, String(props.modelValue ?? ''))],
  ),
})

const ElOptionStub = defineComponent({
  name: 'ElOption',
  props: {
    label: { type: String, default: '' },
    value: { type: [Number, String], default: null },
    disabled: Boolean,
  },
  setup: (props, { slots }) => () => h(
    'div',
    {
      class: 'el-option-stub',
      'data-label': props.label,
      'data-value': String(props.value ?? ''),
      'data-disabled': String(props.disabled),
    },
    slots.default?.() || props.label,
  ),
})

const wrappers: VueWrapper[] = []
let sessionSequence = 0

async function mountScopeSelect(
  path: string,
  {
    requiresProjectCode = false,
    globalRead = false,
    allowAll = true,
    quickPick = false,
    projectCodes = ['project-a', 'project-b'],
    pinia = createPinia(),
    authenticateSession = true,
  }: {
    requiresProjectCode?: boolean
    globalRead?: boolean
    allowAll?: boolean
    quickPick?: boolean
    projectCodes?: string[]
    pinia?: ReturnType<typeof createPinia>
    authenticateSession?: boolean
  } = {},
) {
  if (authenticateSession) {
    sessionSequence += 1
    markPlatformSessionAuthenticated(createSession(`page-scope-${sessionSequence}`, projectCodes, globalRead))
    expect(acknowledgePlatformExplorationNotice()).toBe(true)
  }
  setActivePinia(pinia)
  const Page = defineComponent({
    setup: () => {
      const scope = usePageProjectScope({ required: true })
      return () => scope.canLoadData.value
        ? h('section', { class: 'filter-bar' }, [h(PageProjectScopeSelect)])
        : h(ProjectScopeState, {
          title: '需要确认项目范围',
          message: scope.feedbackMessage.value,
          status: scope.status.value,
          allowAll,
          quickPick,
        })
    },
  })
  const routes: RouteRecordRaw[] = [
    {
      path: '/agent',
      name: 'AgentList',
      component: Page,
      meta: {
        projectScope: {
          permission: PLATFORM_PERMISSION_AGENT_READ,
          resourceLabel: 'Agent',
          requiresProjectCode,
        },
      },
    },
  ]
  const router = createRouter({ history: createMemoryHistory(), routes })
  await router.push(path)
  await router.isReady()
  const Host = defineComponent({
    setup: () => {
      providePageProjectScope()
      return () => h(RouterView)
    },
  })
  const wrapper = mount(Host, {
    global: {
      plugins: [pinia, router],
      stubs: {
        ElIcon: { template: '<i><slot /></i>' },
        ElSelect: ElSelectStub,
        ElOption: ElOptionStub,
        LiquidGlassLayer: true,
        LiquidGlassDropdownSurface: true,
      },
    },
  })
  wrappers.push(wrapper)
  await flushPromises()
  await nextTick()
  await flushPromises()
  return { wrapper, router }
}

describe('PageProjectScopeSelect & ProjectScopeState integration', () => {
  beforeEach(() => {
    markPlatformSessionAnonymous(false)
    localStorage.clear()
    sessionStorage.clear()
    vi.clearAllMocks()
    mocks.getScanProjects.mockResolvedValue({
      data: [createProject(1, 'project-a'), createProject(2, 'project-b')],
    })
  })

  afterEach(() => {
    wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
    markPlatformSessionAnonymous(false)
    localStorage.clear()
    sessionStorage.clear()
  })

  it('reflects the URL project scope in the filter bar even when projectStore previously held another project', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    sessionSequence += 1
    markPlatformSessionAuthenticated(createSession(`page-scope-${sessionSequence}`, ['project-a', 'project-b']))
    expect(acknowledgePlatformExplorationNotice()).toBe(true)
    useProjectStore().selectCurrentProject(1)

    const { wrapper, router } = await mountScopeSelect('/agent?projectId=2', {
      pinia,
      authenticateSession: false,
    })
    const select = wrapper.findComponent(ElSelectStub)
    const options = wrapper.findAllComponents(ElOptionStub)

    expect(select.props('modelValue')).toBe(2)
    expect(options.map((option) => option.attributes('data-label'))).toEqual([
      '全部项目',
      '项目 1',
      '项目 2',
    ])
    expect(options[0].props('disabled')).toBe(true)

    select.vm.$emit('update:modelValue', 1)
    await flushPromises()
    await nextTick()
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ projectId: '1', projectCode: 'project-a' })
    expect(useProjectStore().currentProjectId).toBe(1)
  })

  it('disables projects without projectCode when requiresProjectCode is true and lets global users switch to all', async () => {
    mocks.getScanProjects.mockResolvedValue({
      data: [createProject(1, 'project-a'), createProject(2, null)],
    })
    const { wrapper, router } = await mountScopeSelect('/agent?projectId=1&projectCode=project-a', {
      requiresProjectCode: true,
      globalRead: true,
    })
    const select = wrapper.findComponent(ElSelectStub)
    const options = wrapper.findAllComponents(ElOptionStub)

    expect(options.map((option) => ({
      label: option.attributes('data-label'),
      disabled: option.attributes('data-disabled'),
    }))).toEqual([
      { label: '全部项目', disabled: 'false' },
      { label: '项目 1', disabled: 'false' },
      { label: '项目 2（未配置项目编码）', disabled: 'true' },
    ])

    select.vm.$emit('update:modelValue', 'all')
    await flushPromises()
    await nextTick()
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ scope: 'all' })
  })

  it('renders an inline project selector inside ProjectScopeState when a project-only user opens an unspecified route', async () => {
    const { wrapper, router } = await mountScopeSelect('/agent')
    expect(wrapper.find('.project-scope-state').exists()).toBe(true)
    const inlineSelect = wrapper.find('.project-scope-state__picker').findComponent(ElSelectStub)
    expect(inlineSelect.exists()).toBe(true)

    inlineSelect.vm.$emit('update:modelValue', 2)
    await flushPromises()
    await nextTick()
    await flushPromises()

    expect(router.currentRoute.value.query).toMatchObject({ projectId: '2', projectCode: 'project-b' })
    expect(wrapper.find('.project-scope-state').exists()).toBe(false)
    expect(wrapper.find('.filter-bar').exists()).toBe(true)
  })

  it('renders quick-pick project buttons inside ProjectScopeState when quickPick is enabled for a short list', async () => {
    const { wrapper, router } = await mountScopeSelect('/agent', { allowAll: false, quickPick: true })
    const buttons = wrapper.findAll('.project-scope-state__quick-item')
    expect(buttons).toHaveLength(2)
    expect(wrapper.find('.project-scope-state__picker').exists()).toBe(false)

    await buttons[1].trigger('click')
    await flushPromises()
    await nextTick()
    await flushPromises()

    expect(router.currentRoute.value.query).toMatchObject({ projectId: '2', projectCode: 'project-b' })
    expect(wrapper.find('.project-scope-state').exists()).toBe(false)
  })
})
