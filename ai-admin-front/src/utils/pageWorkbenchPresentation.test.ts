import { describe, expect, it } from 'vitest'
import type { ProjectPage } from '@/types/pageWorkbench'
import {
  pageWorkbenchHumanText,
  pageWorkbenchPageName,
  pageWorkbenchReadinessStatusLabel,
  pageWorkbenchRiskLabel,
} from './pageWorkbenchPresentation'

const page = {
  id: 1,
  projectId: 7,
  projectCode: 'orders',
  pageKey: 'assessment-scenarios',
  moduleKey: 'assessment',
  moduleName: 'Assessment Scenarios',
  name: 'Assessment Scenarios',
  description: 'Browse assessment scenarios.',
  routePattern: '/assessment-scenarios',
  sourceType: 'AI_SCAN',
  lifecycleStatus: 'ACTIVE',
  resources: [],
  actions: [],
} satisfies ProjectPage

describe('pageWorkbenchPresentation', () => {
  it('keeps Chinese human text and common technical acronyms', () => {
    expect(pageWorkbenchHumanText('评估场景', '兜底')).toBe('评估场景')
    expect(pageWorkbenchHumanText('AI / MCP', '兜底')).toBe('AI / MCP')
    expect(
      pageWorkbenchHumanText(
        '结果已回传，但 Runtime 验证仍是 PENDING',
        '兜底',
      ),
    ).toBe('结果已回传，但运行服务验证仍是待确认')
  })

  it('replaces English-only generated copy without hiding technical identity', () => {
    expect(pageWorkbenchPageName(page)).toBe('页面 · /assessment-scenarios')
  })

  it('localizes action risks and diagnostic statuses', () => {
    expect(pageWorkbenchRiskLabel('IRREVERSIBLE')).toBe('不可逆')
    expect(pageWorkbenchReadinessStatusLabel('WARN')).toBe('需注意')
    expect(pageWorkbenchReadinessStatusLabel('NOT_REQUIRED')).toBe('无需验收')
  })
})
