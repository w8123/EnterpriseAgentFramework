import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { routeLocationKey } from 'vue-router'
import SandboxManagement from './SandboxManagement.vue'
import { routes } from '@/router'
import { platformSessionNavigation } from '@/auth/platformNavigation'
import { filterSidebarMenu, resolveActiveMenu, sidebarMenu } from '@/components/common/sidebarMenu'
import {
  buildSandboxManifest,
  computeEnvironmentDiff,
  computePhysicalSlotPool,
  computeTaskTrend,
  evaluateEnvironmentDependencies,
  evaluatePublishedEnvironmentStatus,
  evaluateSandboxServiceHealth,
  formatSandboxImageRef,
  parseSandboxChangeMessage,
} from './sandboxModel'
import type { SandboxBuildManifest, SandboxOverview } from '@/types/sandbox'

const apiMocks = vi.hoisted(() => ({
  getOverview: vi.fn(),
  runCheck: vi.fn(),
  probe: vi.fn(),
  updatePolicy: vi.fn(),
  saveEnvironment: vi.fn(),
  deleteEnvironment: vi.fn(),
  listSkills: vi.fn(),
}))

vi.mock('@/api/sandbox', () => ({
  getSandboxOverview: apiMocks.getOverview,
  runSandboxCheck: apiMocks.runCheck,
  probeSandboxImage: apiMocks.probe,
  updateSandboxPolicy: apiMocks.updatePolicy,
  saveSandboxEnvironment: apiMocks.saveEnvironment,
  deleteSandboxEnvironment: apiMocks.deleteEnvironment,
}))

vi.mock('@/api/skill', () => ({
  listAgentSkills: apiMocks.listSkills,
}))

function createOverviewFixture(overrides: Partial<SandboxOverview> = {}): SandboxOverview {
  const now = Date.now()
  return {
    backend: 'sidecar',
    workflowMode: 'subprocess',
    officeStorage: 's3',
    revision: 7,
    policy: {
      limit: 2,
      queue: true,
      wait: 60,
      calls: 6,
    },
    environments: [
      {
        id: 'default',
        name: '基础执行环境',
        worker: 'default',
        version: 1,
        max: 4,
        timeout: 30,
        out: 256,
        lang: ['python', 'shell'],
        skills: [],
        required: ['dayjs'],
      },
      {
        id: 'office',
        name: '办公报表环境',
        worker: 'default',
        version: 3,
        max: 6,
        timeout: 45,
        out: 512,
        lang: ['python'],
        skills: ['finance/monthly-report'],
        required: ['openpyxl', 'pandas'],
      },
    ],
    workers: [
      {
        id: 'default',
        status: 'UP',
        profile: 'standard-2c4g',
        activeExecutions: 1,
        maxConcurrency: 4,
        allowedRuntimes: ['python', 'node', 'shell'],
        components: [
          { id: 'python', name: 'Python', kind: 'language', version: '3.12.8', available: true, description: 'Python 运行时' },
          { id: 'node', name: 'Node.js', kind: 'language', version: '22.14.0', available: true, description: 'Node 运行时' },
          { id: 'shell', name: 'Shell', kind: 'language', version: '5.2.15', available: true, description: 'Shell 运行时' },
          { id: 'dayjs', name: 'dayjs', kind: 'node', version: '1.11.13', available: true, description: '日期处理' },
          { id: 'openpyxl', name: 'openpyxl', kind: 'python', version: '3.1.5', available: true, description: 'Excel 读写' },
          { id: 'pandas', name: 'pandas', kind: 'python', version: '3.0.1', available: true, description: '数据分析' },
          { id: 'python-docx', name: 'python-docx', kind: 'python', version: '1.2.0', available: true, description: 'Word 文档' },
          { id: 'libreoffice', name: 'LibreOffice', kind: 'system', version: '24.8.5', available: false, description: '文档格式转换' },
          { id: 'ffmpeg', name: 'FFmpeg', kind: 'system', version: '7.1', available: false, description: '音视频处理' },
        ],
      },
    ],
    tasks: [
      {
        id: 'task-running-1',
        envId: 'office',
        version: 3,
        name: '生成财务月报',
        user: '林晓',
        source: 'Skill',
        file: 'report.py',
        startedAt: now - 5_000,
        durationMs: 4_200,
        state: 'RUNNING',
      },
      {
        id: 'task-ok-1',
        envId: 'default',
        version: 1,
        name: '清洗采购台账',
        user: '陈晨',
        source: 'Skill',
        file: 'clean.py',
        startedAt: now - 120_000,
        durationMs: 1_800,
        state: 'SUCCESS',
      },
      {
        id: 'task-fail-1',
        envId: 'office',
        version: 3,
        name: '导出合同 PDF',
        user: '王磊',
        source: 'Skill',
        file: 'export_pdf.py',
        startedAt: now - 300_000,
        durationMs: 900,
        state: 'FAILED',
        errorCode: 'MISSING_LIBREOFFICE',
      },
    ],
    changes: [
      {
        at: now - 600_000,
        actor: 'admin',
        message: '更新沙箱环境「办公报表环境」（env-8c0c454a v3，Worker=default，镜像=127.0.0.1:15051/reachai/upload@sha256:23f537274393c7ffb147709b3853c82465d7f861112bb98526f4a757d4d8568，最大并发=6，超时=45s）',
      },
    ],
    checks: [
      { name: 'Worker 连通性', ok: true, message: 'default 节点 HMAC 握手通过' },
      { name: '工作区隔离', ok: true, message: '临时目录读写与销毁验证通过' },
    ],
    ...overrides,
  }
}

let wrapper: VueWrapper | null = null
const downloadedBlobs: Blob[] = []

function mountPage() {
  wrapper = mount(SandboxManagement, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus],
      provide: { [routeLocationKey as symbol]: { query: {} } },
      stubs: { RouterLink: true },
    },
  })
  return wrapper
}

function queryTestId(testId: string): HTMLElement | null {
  return document.body.querySelector(`[data-testid="${testId}"]`)
}

async function clickTestId(testId: string) {
  const el = queryTestId(testId)
  expect(el, `missing element [data-testid="${testId}"]`).not.toBeNull()
  el!.click()
  await flushPromises()
}

async function setInputByTestId(testId: string, value: string) {
  const host = queryTestId(testId)
  expect(host, `missing input host [data-testid="${testId}"]`).not.toBeNull()
  const input = (host instanceof HTMLInputElement ? host : host!.querySelector('input')) as HTMLInputElement
  expect(input, `missing <input> inside [data-testid="${testId}"]`).not.toBeNull()
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  downloadedBlobs.length = 0
  vi.spyOn(URL, 'createObjectURL').mockImplementation((obj: Blob | MediaSource) => {
    if (obj instanceof Blob) downloadedBlobs.push(obj)
    return 'blob:reachai-sandbox-manifest'
  })
  vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})

  apiMocks.listSkills.mockResolvedValue({
    data: [
      {
        id: 1,
        publisher: 'finance',
        name: 'monthly-report',
        displayName: '财务月报',
        description: '汇总各部门月度预算执行情况',
        visibility: 'SHARED',
        status: 'ACTIVE',
        versionCount: 1,
        hasScripts: true,
        packageManifest: {
          sandbox: { required: ['openpyxl', 'pandas'], entrypoints: [{ path: 'scripts/report.py' }] },
        },
      },
      {
        id: 2,
        publisher: 'hr',
        name: 'attendance-audit',
        displayName: '考勤核对',
        description: '核对排班表与打卡导出记录',
        visibility: 'SHARED',
        status: 'ACTIVE',
        versionCount: 1,
        hasScripts: true,
        packageManifest: {
          sandbox: { required: ['python-docx'], entrypoints: [{ path: 'scripts/audit.py' }] },
        },
      },
      {
        id: 3,
        publisher: 'reachai',
        name: 'writing-guide',
        displayName: '公文写作规范',
        description: '仅包含说明文档，不含脚本',
        visibility: 'PUBLIC',
        status: 'ACTIVE',
        versionCount: 1,
        hasScripts: false,
      },
    ],
  })
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = null
  document.body.replaceChildren()
  vi.restoreAllMocks()
})

describe('sandbox route and admin-only navigation', () => {
  it('registers /sandbox under MainLayout with platform:admin permission and 平台资源 breadcrumb', () => {
    const mainRoute = routes.find((r) => r.path === '/')
    const sandboxRoute = mainRoute?.children?.find((r) => r.path === 'sandbox')
    expect(sandboxRoute).toBeDefined()
    expect(sandboxRoute?.meta?.requiredPermissions).toEqual(['platform:admin'])
    expect(sandboxRoute?.meta?.layoutMode).toBe('standard')
    expect(sandboxRoute?.meta?.breadcrumb).toEqual([{ title: '平台资源' }, { title: '沙箱管理' }])
    expect(resolveActiveMenu('/sandbox')).toBe('/sandbox')

    expect(
      platformSessionNavigation(
        { fullPath: '/sandbox', meta: sandboxRoute!.meta! },
        'AUTHENTICATED',
        ['platform:admin'],
      ),
    ).toBe(true)
    expect(
      platformSessionNavigation(
        { fullPath: '/sandbox', meta: sandboxRoute!.meta! },
        'AUTHENTICATED',
        ['platform:read', 'model:read', 'agent:read'],
      ),
    ).toEqual({ path: '/access-denied', query: { redirect: '/sandbox' } })
  })

  it('exposes 沙箱管理 under 平台资源 only to platform admins', () => {
    const adminVisible = filterSidebarMenu(sidebarMenu, ['platform:admin'])
    const developerVisible = filterSidebarMenu(sidebarMenu, ['platform:read', 'model:read', 'agent:read', 'skill:read'])
    const managerVisible = filterSidebarMenu(sidebarMenu, ['runops:read', 'mcp-hub:read', 'tool-acl:read'])

    expect(adminVisible.some((e) => e.kind === 'item' && e.index === '/sandbox' && e.label === '沙箱管理')).toBe(true)
    expect(developerVisible.some((e) => e.kind === 'item' && e.index === '/sandbox')).toBe(false)
    expect(managerVisible.some((e) => e.kind === 'item' && e.index === '/sandbox')).toBe(false)
  })
})

describe('sandboxModel domain rules', () => {
  it('识别只移除依赖的版本变化，忽略编码大小写', () => {
    const original = { ...createOverviewFixture().environments[0]!, required: ['NumPy', 'Pandas'] }
    expect(computeEnvironmentDiff({ ...original, required: ['numpy'] }, original)).toEqual(['移除依赖要求 · pandas'])
  })

  it('uses physical worker maxConcurrency rather than summing shared logical env max', () => {
    const fixture = createOverviewFixture()
    const pool = computePhysicalSlotPool(fixture)
    expect(pool.logicalConcurrencySum).toBe(10)
    expect(pool.physicalCapacity).toBe(4)
    expect(pool.slots).toHaveLength(4)
    expect(pool.busyCount).toBe(1)
    expect(pool.freeCount).toBe(3)
    expect(pool.sharedWorkerIds).toEqual(['default'])
  })

  it('marks physical capacity as unverified or unavailable instead of fabricating from env.max', () => {
    const unknownOverview = createOverviewFixture({
      workers: [{ id: 'default', status: 'UNKNOWN' }],
    })
    const unknownPool = computePhysicalSlotPool(unknownOverview)
    expect(unknownPool.capacityKnown).toBe(false)
    expect(unknownPool.physicalCapacity).toBeNull()
    expect(unknownPool.slots).toHaveLength(0)

    const downOverview = createOverviewFixture({
      workers: [{ id: 'default', status: 'DOWN', maxConcurrency: 4, message: '连接拒绝' }],
    })
    const downPool = computePhysicalSlotPool(downOverview)
    expect(downPool.capacityKnown).toBe(false)
    expect(downPool.unavailableReason).toBe('down')
  })

  it('formats long OCI image digests and parses backend change messages without leaking internal env-xxx IDs', () => {
    const img = formatSandboxImageRef(
      '127.0.0.1:15051/reachai/upload@sha256:23f537274393c7ffb147709b3853c82465d7f861112bb98526f4a757d4d8568',
    )
    expect(img.baseRef).toBe('127.0.0.1:15051/reachai/upload')
    expect(img.shortDigest).toBe('sha256:23f5372743…')

    const parsed = parseSandboxChangeMessage(
      '更新沙箱环境「镜像切换验证」（env-8c0c454a v2，Worker=default，镜像=127.0.0.1:15051/reachai/upload@sha256:23f537274393c7ffb147709b3853c82465d7f861112bb98526f4a757d4d8568，最大并发=4，超时=15s）',
      'opensandbox',
    )
    expect(parsed.actionLabel).toBe('更新环境')
    expect(parsed.title).toBe('镜像切换验证')
    expect(parsed.versionTag).toBe('v2')
    expect(parsed.metaItems).toEqual(['底座: default', '并发上限 4', '超时 15s'])
    expect(parsed.metaItems.join(' ')).not.toContain('env-8c0c454a')
    expect(parsed.imageRef?.shortDigest).toBe('sha256:23f5372743…')
  })

  it('does not raise false 部分异常 or 待验证 on published OpenSandbox environments when 15-min probe cache expires', () => {
    const coldCacheOsb = createOverviewFixture({
      backend: 'opensandbox',
      workers: [{ id: 'default', status: 'UP', maxConcurrency: 4, image: 'ghcr.io/w8123/reachai-sandbox-office:dev' }],
      imageInspections: [],
      checks: [
        { name: 'OpenSandbox 控制面', ok: true, message: '控制面已连接' },
        { name: '环境组件依赖：基础执行环境', ok: false, message: '请先检测环境，尚未确认所需组件和语言：python' },
      ],
    })
    const health = evaluateSandboxServiceHealth(coldCacheOsb, false, '')
    expect(health.label).toBe('服务正常')

    const pubStatus = evaluatePublishedEnvironmentStatus(coldCacheOsb, coldCacheOsb.environments[0]!)
    expect(pubStatus.label).toBe('按需复检')
  })

  it('aggregates trend strictly from recent recorded tasks and marks empty stats as 待验证', () => {
    const now = Date.UTC(2026, 11, 13, 12, 0, 0)
    const emptyTrend = computeTaskTrend([], '24h', now)
    expect(emptyTrend.periodTaskCount).toBe(0)
    expect(emptyTrend.totalText).toBe('0')
    expect(emptyTrend.successRateText).toBe('待验证')
    expect(emptyTrend.avgDurationText).toBe('待验证')
    expect(emptyTrend.curvePath).toBe('')

    const realTrend = computeTaskTrend(
      [
        {
          id: 't1',
          envId: 'default',
          version: 1,
          name: '任务1',
          user: 'u1',
          source: 'Skill',
          file: 'a.py',
          startedAt: now - 10_000,
          durationMs: 2_000,
          state: 'SUCCESS',
        },
        {
          id: 't2',
          envId: 'default',
          version: 1,
          name: '任务2',
          user: 'u2',
          source: 'Skill',
          file: 'b.py',
          startedAt: now - 20_000,
          durationMs: 4_000,
          state: 'FAILED',
        },
      ],
      '24h',
      now,
    )
    expect(realTrend.periodTaskCount).toBe(2)
    expect(realTrend.totalText).toBe('2')
    expect(realTrend.successRateText).toBe('50.0%')
    expect(realTrend.avgDurationText).toBe('3.0 s')
    expect(realTrend.curvePath).toContain('M0 ')

    const hourlyTrend = computeTaskTrend([], '7d', now, [
      {
        hourEpochMs: now - 3 * 86_400_000,
        total: 120,
        settled: 100,
        success: 95,
        totalDurationMs: 250_000,
      },
      {
        hourEpochMs: now - 3_600_000,
        total: 80,
        settled: 80,
        success: 80,
        totalDurationMs: 110_000,
      },
    ])
    expect(hourlyTrend.periodTaskCount).toBe(200)
    expect(hourlyTrend.totalText).toBe('200')
    expect(hourlyTrend.successRateText).toBe('97.2%')
    expect(hourlyTrend.avgDurationText).toBe('2.0 s')
  })

  it('merges existing and newly added lowercase component IDs into reachai.sandbox.v1 manifest', () => {
    const manifest = buildSandboxManifest({
      lang: ['Python'],
      existingRequired: ['openpyxl', 'pandas'],
      draftRequired: ['openpyxl', 'pandas'],
      addedPicks: ['LibreOffice', 'pandas'],
    })
    expect(manifest).toEqual<SandboxBuildManifest>({
      schema: 'reachai.sandbox.v1',
      components: ['python', 'openpyxl', 'pandas', 'libreoffice'],
    })

    const worker = createOverviewFixture().workers[0]
    const readiness = evaluateEnvironmentDependencies({
      worker,
      lang: ['python'],
      required: ['openpyxl', 'libreoffice'],
    })
    expect(readiness.state).toBe('missing_deps')
    expect(readiness.label).toBe('缺依赖')
    expect(readiness.canEnable).toBe(false)
    expect(readiness.pendingBuildIds).toEqual(['libreoffice'])
  })
})

describe('SandboxManagement UI behavior', () => {
  it('lists installed packages shared across environments and refreshes status', async () => {
    apiMocks.getOverview.mockResolvedValueOnce({
      data: createOverviewFixture({
        backend: 'disabled',
        workers: [{ id: 'default', status: 'UNKNOWN' }],
        tasks: [],
        checks: [
          { name: 'Skill 沙箱后端', ok: false, message: 'Skill 脚本沙箱未启用（backend=disabled），已审核脚本不会执行' },
          { name: '持久配置存储', ok: true, message: '当前使用默认初始配置' },
        ],
      }),
    })
    mountPage()
    await flushPromises()
    expect(queryTestId('sandbox-service-status')?.textContent).toContain('未启用')
    expect(queryTestId('sandbox-check-hint')?.textContent?.trim()).toBe('沙箱未启用')
    expect(queryTestId('sandbox-check-hint')?.classList.contains('is-neutral')).toBe(true)
    expect(queryTestId('sandbox-physical-unknown')?.textContent?.trim()).toBe('未启用')
    expect(queryTestId('sandbox-overview-env-row-default')).toBeNull()
    expect(document.body.querySelector('#pane-overview')?.textContent).not.toContain('管理环境')
    expect(document.body.querySelector('.app-page-header [data-testid="sandbox-create-env-btn"]')).toBeNull()
    expect(queryTestId('sandbox-create-env-btn')?.closest('#pane-environments')).not.toBeNull()
    expect(queryTestId('sandbox-trend-stats')?.textContent).not.toContain('待验证')
    expect(
      queryTestId('sandbox-refresh')?.closest('.liquid-glass-control')?.classList.contains('liquid-glass-control--circle'),
    ).toBe(true)

    await clickTestId('sandbox-check-hint')
    expect(queryTestId('sandbox-drawer-check')).not.toBeNull()
    expect(queryTestId('sandbox-drawer-check')?.textContent).not.toContain('自检发现 1 项异常')
    expect(queryTestId('sandbox-drawer-check')?.textContent).toContain('未启用')
    expect(apiMocks.runCheck).not.toHaveBeenCalled()

    const tabs = wrapper!.findComponent({ name: 'ElTabs' })
    tabs.vm.$emit('update:modelValue', 'environments')
    await flushPromises()
    expect(queryTestId('sandbox-env-row-default')?.textContent).toContain('未启用')

    apiMocks.getOverview.mockResolvedValueOnce({ data: createOverviewFixture() })
    await clickTestId('sandbox-refresh')
    await clickTestId('sandbox-env-row-default')
    const drawer = queryTestId('sandbox-drawer-env')!
    expect(drawer.textContent).toContain('openpyxl')
    expect(drawer.textContent).toContain('3.1.5')
    expect(drawer.textContent).not.toContain('LibreOffice')
  })

  it('handles initial loading, load error, retry, and renders real overview without demo task controls', async () => {
    let rejectFirst!: (reason?: unknown) => void
    apiMocks.getOverview.mockImplementationOnce(
      () => new Promise((_, reject) => { rejectFirst = reject }),
    )

    mountPage()
    expect(queryTestId('sandbox-loading-state')).not.toBeNull()

    rejectFirst({ response: { data: { message: 'Runtime 沙箱管理接口超时' } } })
    await flushPromises()

    expect(queryTestId('sandbox-error-state')?.textContent).toContain('Runtime 沙箱管理接口超时')

    apiMocks.getOverview.mockResolvedValueOnce({ data: createOverviewFixture() })
    await clickTestId('sandbox-retry-btn')

    expect(queryTestId('sandbox-service-status')?.textContent?.trim()).toBe('服务正常')
    expect(queryTestId('sandbox-physical-count')?.textContent?.replace(/\s+/g, ' ').trim()).toBe('1 / 4')
    expect(queryTestId('sandbox-shared-capacity-note')?.textContent).toContain('各环境并发上限合计 10')
    expect(document.body.querySelectorAll('.sandbox-cube')).toHaveLength(4)
    expect(document.body.textContent).not.toContain('模拟任务')

    await clickTestId('sandbox-cube-01')
    expect(queryTestId('sandbox-drawer-task')?.textContent).toContain('生成财务月报')

    await clickTestId('sandbox-cube-02')
    expect(queryTestId('sandbox-drawer-env')?.textContent).toContain('基础执行环境')
  })

  it('runs self-check via POST /api/sandbox/check and displays check results and failure retry', async () => {
    apiMocks.getOverview.mockResolvedValueOnce({
      data: createOverviewFixture({ checks: [] }),
    })
    mountPage()
    await flushPromises()

    expect(queryTestId('sandbox-check-hint')?.textContent).toContain('自检待验证')

    apiMocks.runCheck.mockRejectedValueOnce({
      response: { data: { message: 'Worker HMAC 校验失败' } },
    })
    await clickTestId('sandbox-run-check-btn')
    expect(apiMocks.runCheck).toHaveBeenCalledTimes(1)
    expect(queryTestId('sandbox-drawer-check')?.textContent).toContain('Worker HMAC 校验失败')

    apiMocks.runCheck.mockResolvedValueOnce({
      data: createOverviewFixture({
        checks: [
          { name: '服务连接', ok: true, message: 'Runtime 与节点已连通' },
          { name: 'LibreOffice 转换', ok: false, message: 'soffice 未安装' },
        ],
      }),
    })
    const retryBtn = Array.from(queryTestId('sandbox-drawer-check')!.querySelectorAll('button')).find(
      (b) => b.textContent?.includes('重试自检'),
    )!
    retryBtn.click()
    await flushPromises()

    expect(apiMocks.runCheck).toHaveBeenCalledTimes(2)
    expect(queryTestId('sandbox-drawer-check')?.textContent).toContain('自检发现 1 项异常')
    expect(queryTestId('sandbox-service-status')?.textContent?.trim()).toBe('部分异常')
  })

  it('picks script-enabled Skills via modal dialog (auto-syncing required components), blocks publish while missing libreoffice, and creates directly once ready', async () => {
    const baseOverview = createOverviewFixture()
    apiMocks.getOverview.mockResolvedValueOnce({ data: baseOverview })
    mountPage()
    await flushPromises()

    const tabs = wrapper!.findComponent({ name: 'ElTabs' })
    tabs.vm.$emit('update:modelValue', 'environments')
    await flushPromises()
    await clickTestId('sandbox-create-env-btn')
    const editDrawer = queryTestId('sandbox-drawer-env-edit')!
    expect(editDrawer).not.toBeNull()
    expect(editDrawer.querySelector('input[type="url"]')).toBeNull()
    expect(editDrawer.textContent).not.toContain('http://')

    await setInputByTestId('sandbox-env-name-input', '合同识别与转换环境')

    // Open Skill Picker Modal: pure prompt skill (reachai/writing-guide) is filtered out by default
    await clickTestId('sandbox-open-skill-picker')
    expect(queryTestId('sandbox-skill-picker-dialog')).not.toBeNull()
    expect(queryTestId('sandbox-skill-option-hr/attendance-audit')).not.toBeNull()
    expect(queryTestId('sandbox-skill-option-reachai/writing-guide')).toBeNull()

    // Switching to "全部 Skill" reveals the non-script skill as disabled "纯说明 · 无需沙箱"
    await clickTestId('sandbox-skill-filter-all')
    const docOnlyCheck = queryTestId('sandbox-skill-check-reachai/writing-guide') as HTMLInputElement
    expect(docOnlyCheck.disabled).toBe(true)

    // Pick hr/attendance-audit (declares python-docx) -> confirm syncs python-docx into draftEnv.required!
    ;(queryTestId('sandbox-skill-check-hr/attendance-audit') as HTMLInputElement).click()
    await flushPromises()
    await clickTestId('sandbox-confirm-skills')
    expect(queryTestId('sandbox-bound-skill-item')?.textContent).toContain('考勤核对')
    expect(queryTestId('sandbox-remove-comp-python-docx')).not.toBeNull()

    // Open Component Picker Modal to also require uninstalled libreoffice
    await clickTestId('sandbox-open-add-components')
    expect(queryTestId('sandbox-drawer-add')).not.toBeNull()
    expect(queryTestId('sandbox-pending-tag-libreoffice')?.textContent?.trim()).toBe('缺失')

    const pickLibre = queryTestId('sandbox-pick-libreoffice') as HTMLInputElement
    pickLibre.click()
    await flushPromises()

    expect(queryTestId('sandbox-add-manifest-notice')?.textContent).toContain('libreoffice')
    await clickTestId('sandbox-download-manifest-add')
    expect(downloadedBlobs).toHaveLength(1)
    const manifestJson = JSON.parse(await downloadedBlobs[0].text()) as SandboxBuildManifest
    expect(manifestJson).toEqual({
      schema: 'reachai.sandbox.v1',
      components: ['python', 'shell', 'dayjs', 'openpyxl', 'pandas', 'node', 'python-docx', 'libreoffice'],
    })

    await clickTestId('sandbox-confirm-picks')
    expect(queryTestId('sandbox-manifest-notice')).not.toBeNull()

    // 1-step Create & Publish is blocked while libreoffice is missing
    await clickTestId('sandbox-publish-btn')
    expect(apiMocks.saveEnvironment).not.toHaveBeenCalled()
    expect(queryTestId('sandbox-drawer-error')?.textContent).toContain('libreoffice')

    // Simulate operator deploying the image and clicking 重新检测 inside edit drawer
    const postDeployOverview = createOverviewFixture({
      revision: 8,
      workers: [
        {
          ...baseOverview.workers[0],
          components: baseOverview.workers[0].components!.map((c) =>
            c.id === 'libreoffice' ? { ...c, available: true } : c,
          ),
        },
      ],
    })
    apiMocks.runCheck.mockResolvedValueOnce({ data: postDeployOverview })
    await clickTestId('sandbox-check-from-edit')
    expect(queryTestId('sandbox-manifest-notice')).toBeNull()

    const savedOverview = createOverviewFixture({
      revision: 9,
      environments: [
        ...postDeployOverview.environments,
        {
          id: 'contract-ocr',
          name: '合同识别与转换环境',
          worker: 'default',
          version: 1,
          max: 4,
          timeout: 30,
          out: 256,
          lang: ['python', 'shell'],
          skills: ['hr/attendance-audit'],
          required: ['dayjs', 'python-docx', 'libreoffice'],
        },
      ],
      workers: postDeployOverview.workers,
    })
    apiMocks.saveEnvironment.mockResolvedValueOnce({ data: savedOverview })
    await clickTestId('sandbox-publish-btn')

    expect(apiMocks.saveEnvironment).toHaveBeenCalledWith({
      revision: postDeployOverview.revision,
      environment: {
        id: '',
        name: '合同识别与转换环境',
        worker: 'default',
        version: 1,
        max: 4,
        timeout: 30,
        out: 256,
        lang: ['python', 'shell'],
        skills: ['hr/attendance-audit'],
        required: ['dayjs', 'python-docx', 'libreoffice'],
      },
    })
    expect(queryTestId('sandbox-env-row-contract-ocr')).not.toBeNull()

    // Idle custom environment can be deleted; default environment has no delete button
    expect(queryTestId('sandbox-env-delete-default')).toBeNull()
    apiMocks.deleteEnvironment.mockResolvedValueOnce({ data: postDeployOverview })
    await clickTestId('sandbox-env-delete-contract-ocr')
    await clickTestId('sandbox-confirm-delete-env')
    expect(apiMocks.deleteEnvironment).toHaveBeenCalledWith('contract-ocr', 9)
    expect(queryTestId('sandbox-env-row-contract-ocr')).toBeNull()
  }, 15_000)

  it('filters execution records, views failed task errorCode, and updates allocation policy inline with revision', async () => {
    const initial = createOverviewFixture()
    apiMocks.getOverview.mockResolvedValueOnce({ data: initial })
    mountPage()
    await flushPromises()

    const tabs = wrapper!.findComponent({ name: 'ElTabs' })
    tabs.vm.$emit('update:modelValue', 'tasks')
    await flushPromises()

    expect(queryTestId('sandbox-task-row-task-fail-1')).not.toBeNull()
    await setInputByTestId('sandbox-task-search', 'MISSING_LIBREOFFICE')
    expect(queryTestId('sandbox-task-row-task-fail-1')).not.toBeNull()
    expect(queryTestId('sandbox-task-row-task-ok-1')).toBeNull()

    await clickTestId('sandbox-task-detail-task-fail-1')
    expect(queryTestId('sandbox-drawer-task')?.textContent).toContain('MISSING_LIBREOFFICE')
    expect(queryTestId('sandbox-drawer-task')?.textContent).toContain('已释放并发名额')

    // Switch to 分配策略 tab and update policy directly inline
    tabs.vm.$emit('update:modelValue', 'policy')
    await flushPromises()

    expect(queryTestId('sandbox-policy-card')?.textContent).toContain('每人并发 2 个任务')
    expect(queryTestId('sandbox-policy-card')?.textContent).toContain('最长等待 60 秒')
    expect(document.body.textContent).toContain('对话成果保留说明')

    apiMocks.getOverview.mockResolvedValueOnce({
      data: createOverviewFixture({ revision: 8, policy: { limit: 3, queue: true, wait: 60, calls: 6 } }),
    })
    await clickTestId('sandbox-refresh')
    expect(queryTestId('sandbox-policy-card')?.textContent).toContain('每人并发 3 个任务')
    expect(queryTestId('sandbox-save-policy-btn')?.hasAttribute('disabled')).toBe(true)

    await setInputByTestId('sandbox-policy-limit', '4')
    await setInputByTestId('sandbox-policy-wait', '120')
    await setInputByTestId('sandbox-policy-calls', '10')

    // Simulate 409 version conflict -> clicking 刷新最新策略 advances base revision while preserving dirty draft
    apiMocks.updatePolicy.mockRejectedValueOnce({
      response: { status: 409, data: { message: '沙箱配置版本已变更，请刷新后重试' } },
    })
    await clickTestId('sandbox-save-policy-btn')
    expect(queryTestId('sandbox-policy-error')?.textContent).toContain('沙箱配置版本已变更')

    apiMocks.getOverview.mockResolvedValueOnce({
      data: createOverviewFixture({ revision: 9 }),
    })
    const reloadPolicyBtn = Array.from(queryTestId('sandbox-policy-error')!.querySelectorAll('button'))[0]!
    reloadPolicyBtn.click()
    await flushPromises()

    const updatedOverview = createOverviewFixture({
      revision: 10,
      policy: { limit: 4, queue: true, wait: 120, calls: 10 },
    })
    apiMocks.updatePolicy.mockResolvedValueOnce({ data: updatedOverview })
    await clickTestId('sandbox-save-policy-btn')

    expect(apiMocks.updatePolicy).toHaveBeenLastCalledWith({
      revision: 9,
      policy: { limit: 4, queue: true, wait: 120, calls: 10 },
    })
    expect(queryTestId('sandbox-policy-card')?.textContent).toContain('每人并发 4 个任务')
    expect(queryTestId('sandbox-policy-card')?.textContent).toContain('最长等待 120 秒')
    expect(queryTestId('sandbox-policy-card')?.textContent).toContain('10 次')
  })

  it('locks default environment to default node without skill bindings, shows review modal on existing env edit, protects dirty close, and handles high-capacity boundaries', async () => {
    const highCapEmptyOverview = createOverviewFixture({
      workers: [
        {
          id: 'default',
          status: 'UP',
          activeExecutions: 0,
          maxConcurrency: 28,
          allowedRuntimes: ['python', 'shell'],
          components: [
            { id: 'python', name: 'Python', kind: 'language', version: '3.12.8', available: true, description: 'Python' },
            { id: 'shell', name: 'Shell', kind: 'language', version: '5.2.15', available: true, description: 'Shell' },
            { id: 'dayjs', name: 'dayjs', kind: 'node', version: '1.11.13', available: true, description: '日期' },
            { id: 'openpyxl', name: 'openpyxl', kind: 'python', version: '3.1.5', available: true, description: 'Excel' },
            { id: 'pandas', name: 'pandas', kind: 'python', version: '3.0.1', available: true, description: '表格' },
          ],
        },
      ],
      tasks: [],
      changes: [],
    })
    apiMocks.getOverview.mockResolvedValueOnce({ data: highCapEmptyOverview })
    mountPage()
    await flushPromises()

    expect(queryTestId('sandbox-caprows')?.textContent).toContain('执行节点 default')
    expect(queryTestId('sandbox-trend-empty')).not.toBeNull()
    expect(queryTestId('sandbox-no-live-tasks')).not.toBeNull()

    const tabs = wrapper!.findComponent({ name: 'ElTabs' })
    tabs.vm.$emit('update:modelValue', 'environments')
    await flushPromises()
    expect(queryTestId('sandbox-no-changes')).not.toBeNull()

    await clickTestId('sandbox-env-edit-default')
    expect(queryTestId('sandbox-default-skill-note')?.textContent).toContain('默认环境无需关联特定 Skill')
    expect(queryTestId('sandbox-open-skill-picker')).toBeNull()

    await setInputByTestId('sandbox-env-timeout-input', '45')
    // Editing an existing environment shows diff confirmation dialog before publishing
    await clickTestId('sandbox-preview-btn')
    expect(queryTestId('sandbox-drawer-review')?.textContent).toContain('30 → 45')

    const cancelBtn = Array.from(queryTestId('sandbox-drawer-env-edit')!.closest('.el-drawer')!.querySelectorAll('button')).find(
      (b) => b.textContent?.trim() === '取消',
    )!
    cancelBtn.click()
    await flushPromises()

    expect(document.body.textContent).toContain('放弃未保存的修改？')
    await clickTestId('sandbox-confirm-discard')
    expect(queryTestId('sandbox-drawer-env-edit')).toBeNull()
  })

  async function openNewImageEnvironment() {
    const osbOverview = createOverviewFixture({
      backend: 'opensandbox',
      allowedImagePrefixes: ['ghcr.io/w8123/reachai-sandbox', 'harbor.internal/ai/'],
      workers: [
        {
          ...createOverviewFixture().workers[0],
          id: 'default',
          profile: 'office',
          image: 'ghcr.io/w8123/reachai-sandbox-office:dev',
        },
        {
          ...createOverviewFixture().workers[0],
          id: 'full',
          profile: 'full',
          image: 'ghcr.io/w8123/reachai-sandbox-full:dev',
          components: createOverviewFixture().workers[0].components!.map((c) => ({ ...c, available: true })),
        },
      ],
    })
    osbOverview.imageInspections = osbOverview.workers.map(w => ({
      worker: w.id, image: w.image!, components: w.components!, expiresAt: Date.now() + 900000,
    }))
    apiMocks.getOverview.mockResolvedValueOnce({ data: osbOverview })
    mountPage()
    await flushPromises()

    const tabs = wrapper!.findComponent({ name: 'ElTabs' })
    tabs.vm.$emit('update:modelValue', 'environments')
    await flushPromises()
    expect(queryTestId('sandbox-env-row-default')?.textContent).toContain('ghcr.io/w8123/reachai-sandbox-office:dev')

    await clickTestId('sandbox-create-env-btn')
    await setInputByTestId('sandbox-env-name-input', '无头渲染与导出环境')
    return osbOverview
  }

  it('filters available components in modal and suggests a verified matching base', async () => {
    await openNewImageEnvironment()

    await clickTestId('sandbox-open-add-components')
    expect(queryTestId('sandbox-pick-libreoffice')).not.toBeNull()
    await clickTestId('sandbox-filter-ready-only')
    expect(queryTestId('sandbox-pick-libreoffice')).toBeNull()
    await clickTestId('sandbox-filter-ready-only')
    ;(queryTestId('sandbox-pick-libreoffice') as HTMLInputElement).click()
    await flushPromises()
    await clickTestId('sandbox-confirm-picks')

    expect(queryTestId('sandbox-match-full')).not.toBeNull()
    expect(queryTestId('sandbox-manifest-notice')).not.toBeNull()
    await clickTestId('sandbox-strip-pending-btn')
    expect(queryTestId('sandbox-manifest-notice')).toBeNull()
  })

  it('keeps probe bar visible across image source modes and requires a successful probe for the exact selected image before publishing', async () => {
    const osbOverview = await openNewImageEnvironment()

    // Archive mode keeps the image probe bar visible inside the same card
    await clickTestId('sandbox-source-archive')
    expect(queryTestId('sandbox-probe-image')).not.toBeNull()

    await clickTestId('sandbox-source-custom')
    await setInputByTestId('sandbox-env-image-input', 'docker.io/evil/custom:latest')
    await clickTestId('sandbox-publish-btn')
    expect(queryTestId('sandbox-drawer-error')?.textContent).toContain('前缀白名单')

    const image = 'harbor.internal/ai/render-sandbox:v2'
    await setInputByTestId('sandbox-env-image-input', image)
    await clickTestId('sandbox-publish-btn')
    expect(apiMocks.saveEnvironment).not.toHaveBeenCalled()
    expect(queryTestId('sandbox-drawer-error')?.textContent).toContain('检测镜像')

    const inspected = {
      worker: 'default', image, components: osbOverview.workers[0].components!, expiresAt: Date.now() + 900000,
    }
    apiMocks.probe.mockResolvedValueOnce({ data: { ...osbOverview, imageInspections: [inspected] } })
    await clickTestId('sandbox-probe-image')
    expect(apiMocks.probe).toHaveBeenCalledWith('default', image)

    // Changing the image URI invalidates probe readiness until re-probed
    await setInputByTestId('sandbox-env-image-input', image + '-new')
    await clickTestId('sandbox-publish-btn')
    expect(apiMocks.saveEnvironment).not.toHaveBeenCalled()

    await setInputByTestId('sandbox-env-image-input', image)
    apiMocks.probe.mockRejectedValueOnce(new Error('镜像启动失败'))
    await clickTestId('sandbox-probe-image')
    await clickTestId('sandbox-publish-btn')
    expect(apiMocks.saveEnvironment).not.toHaveBeenCalled()

    apiMocks.probe.mockResolvedValueOnce({ data: { ...osbOverview, imageInspections: [inspected] } })
    await clickTestId('sandbox-probe-image')

    apiMocks.saveEnvironment.mockResolvedValueOnce({ data: { ...osbOverview, revision: 8 } })
    await clickTestId('sandbox-publish-btn')
    expect(apiMocks.saveEnvironment).toHaveBeenCalledWith(
      expect.objectContaining({
        revision: osbOverview.revision,
        environment: expect.objectContaining({
          name: '无头渲染与导出环境',
          image: 'harbor.internal/ai/render-sandbox:v2',
        }),
      }),
    )
  })
})
