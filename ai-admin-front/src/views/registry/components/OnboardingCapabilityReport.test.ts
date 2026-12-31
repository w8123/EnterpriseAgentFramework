import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { OnboardingModuleCard, ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'
import OnboardingCapabilityReport from './OnboardingCapabilityReport.vue'
import { moduleReport } from './onboardingCapabilityReport'

function card(moduleKey: string, moduleName: string, attrs: Partial<OnboardingModuleCard>): OnboardingModuleCard {
  return { moduleKey, moduleName, selected: true, status: 'DONE', pages: [], capabilities: [], ...attrs }
}
function checkpoint(): ProjectOnboardingCheckpointView {
  return {
    project: { projectId: 17, projectCode: 'demo', projectName: '协同' },
    stage: 'READY_TO_OPEN', hasCheckpoint: true, batchId: 'b1', revision: 1,
    disconnected: false, disconnectTimeoutMinutes: 5, progressPercent: 100, selectionConfirmed: true,
    repoContext: {}, pendingRiskItems: [], queueItems: [], recentLogs: [], workLogs: [],
    writeOperations: [], resumePrompt: '', startPrompt: '',
    excludedItems: [{ target: 'cancel', title: '撤回申请', reason: '跳过' }],
    coverage: {
      selectedModules: 2, unassessedModules: 0, required: 2, covered: 2, published: 1,
      excluded: 1, missing: 0, percent: 100, ready: true,
      items: [
        { moduleKey: 'work', moduleName: '协作', title: '列表', capability: 'list', status: 'PUBLISHED', reason: '已核实' },
        { moduleKey: 'work', moduleName: '协作', title: '发起', capability: 'create', status: 'ACCEPTED', reason: '已接纳' },
        { moduleKey: 'work', moduleName: '协作', title: '下载', status: 'EXCLUDED', reason: '文件操作' },
      ],
    },
    modules: [
      card('work', '协作', { capabilities: [
        { name: 'list', title: '查询申请', sideEffect: 'READ' },
        { name: 'create', title: '新增申请', sideEffect: 'WRITE' },
      ] }),
      card('hr', '人事', { pages: [
        { pageKey: 'leave', title: '请假单', actions: [{ actionKey: 'submitForm', title: '提交', riskLevel: 'READ' }] },
        { pageKey: 'time', title: '排班表', writeOperation: true },
      ] }),
      card('contract', '合同', { selected: false, status: 'SKIPPED' }),
    ],
  }
}

describe('OnboardingCapabilityReport', () => {
  it('shows only the five module columns and a project resource link, without details, preview or export', async () => {
    const modules = [
      { name: '协作', summary: '查询和发起申请', query: 4, write: 2, total: 6 },
      { name: '人事', summary: '', query: 0, write: 0, total: 0 },
    ]
    const view = mount(OnboardingCapabilityReport, { props: { modules }, global: { plugins: [ElementPlus] } })
    expect(view.findAll('thead th').map(c => c.text())).toEqual(['业务模块', '员工可以用 AI 做什么', '查询', '写入', '合计'])
    const rows = view.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0].findAll('th,td').map(c => c.text())).toEqual(['协作', '查询和发起申请', '4', '2', '6'])
    expect(rows[1].findAll('th,td').map(c => c.text())).toEqual(['人事', '暂无说明', '0', '0', '0'])
    expect(view.find('tbody button, [aria-expanded], input, footer').exists()).toBe(false)
    expect(view.findAll('button').map(b => b.text())).toEqual(['前往查看业务资源'])
    await view.get('button').trigger('click')
    expect(view.emitted('resources')).toHaveLength(1)
    await view.setProps({ modules: [] })
    expect(view.text()).toContain('本批暂无业务模块')
    view.unmount()
  })

  it('uses server counts without iterating methods for either a summary or review', () => {
    const data = checkpoint()
    const report = { total: 0, query: 0, write: 0, modules: [] }
    Object.defineProperty(data, 'modules', { get() { throw new Error('unexpected detail read') } })
    data.reportSummary = report
    expect(moduleReport(data)).toBe(report)
    data.reportSummary = undefined
    data.moduleReport = report
    expect(moduleReport(data)).toBe(report)
  })

  it('does not reconstruct a missing report from partially visible details', () => {
    const data = checkpoint()
    expect(moduleReport(data)).toBeUndefined()
    data.moduleReport = { total: 0, query: 0, write: 0, modules: [] }
    expect(moduleReport(data)).toBe(data.moduleReport)
  })
})
