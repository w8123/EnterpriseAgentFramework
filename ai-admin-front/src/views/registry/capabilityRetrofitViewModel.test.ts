import { describe, expect, it } from 'vitest'
import {
  capabilitySummaryText,
  deliveryStatusLabel,
  deliveryStatusTagType,
  formatRecordTime,
  matchCatalogToolForCapability,
  modeLabel,
  platformStateLabel,
  sideEffectLabel,
  stageLabel,
  toolDisplayName,
} from './capabilityRetrofitViewModel'
import type { ToolInfo } from '@/types/tool'

describe('capabilityRetrofitViewModel (AI 改造记录)', () => {
  it('formats AI tool display names cleanly including WorkBuddy and custom connection labels', () => {
    expect(toolDisplayName('WORKBUDDY', '我的研发连接')).toBe('WorkBuddy')
    expect(toolDisplayName('CODEX', null)).toBe('Codex')
    expect(toolDisplayName('CLAUDE_CODE')).toBe('Claude Code')
    expect(toolDisplayName('MCP_CLIENT', '公司自研智能体')).toBe('公司自研智能体')
    expect(toolDisplayName(undefined, undefined)).toBe('AI 编程工具')
  })

  it('maps live delivery status labels, stages, modes, and side effects accurately', () => {
    expect(deliveryStatusLabel('PLAN_ONLY')).toBe('方案评估')
    expect(deliveryStatusLabel('WAITING_SYNC')).toBe('待同步')
    expect(deliveryStatusLabel('PENDING_REVIEW')).toBe('待核对')
    expect(deliveryStatusLabel('READY_TO_OPEN')).toBe('待开放')
    expect(deliveryStatusLabel('LIVE')).toBe('已上线')

    expect(deliveryStatusTagType('LIVE')).toBe('success')
    expect(deliveryStatusTagType('PENDING_REVIEW')).toBe('warning')
    expect(deliveryStatusTagType('READY_TO_OPEN')).toBe('info')

    expect(stageLabel('PLANNED')).toBe('方案评估')
    expect(stageLabel('IMPLEMENTED')).toBe('已实施')
    expect(modeLabel('OPENAPI_IMPORT')).toBe('OpenAPI 接口导入')
    expect(sideEffectLabel('IRREVERSIBLE')).toBe('不可逆')
    expect(platformStateLabel('ACCEPTED')).toBe('已接纳')
    expect(formatRecordTime('2026-12-08T17:30:45')).toBe('2026-12-08 17:30')
  })

  it('summarizes capability read/write counts concisely for timeline cards', () => {
    expect(capabilitySummaryText({ totalCapabilities: 0 }, 'PLANNED')).toBe('仅评估方案')
    expect(
      capabilitySummaryText(
        { totalCapabilities: 3, readCount: 2, writeCount: 1, irreversibleCount: 0 },
        'IMPLEMENTED',
      ),
    ).toBe('3 项能力 · 2 读 1 写')
  })

  it('resolves only unique active tools from the exact project, kind and qualified name', () => {
    const method = { kind: 'BUSINESS_METHOD', qualifiedName: 'mall:list', catalogToolName: 'mall_list' }
    const http = { kind: 'HTTP_API', qualifiedName: 'http-api:mall:list', catalogToolName: 'mall_http' }
    const tool: ToolInfo = { name: 'mall_list', title: '查询', source: 'sdk', description: '', parameters: [],
      projectId: 42, projectCode: 'mall', enabled: true, sourceAvailability: 'READY', assetType: method.kind, qualifiedName: method.qualifiedName }
    const api = { ...tool, name: 'mall_http', assetType: http.kind, qualifiedName: http.qualifiedName }
    const match = (tools: ToolInfo[], cap = method) => matchCatalogToolForCapability(cap, tools, 'mall', 42)
    expect(match([api, tool])).toEqual({ sourceKind: 'CAPABILITY', sourceRef: 'mall_list' })
    expect(match([tool, api], http)).toEqual({ sourceKind: 'HTTP_API', sourceRef: 'http-api:mall:list' })
    expect(match([tool, tool])).toBeUndefined()
    expect(match([api], { ...http, qualifiedName: '' })).toBeUndefined()
    for (const patch of [{ enabled: false }, { sourceAvailability: 'SOURCE_MISSING' }, { qualifiedName: 'other:list' }, { projectCode: null },
      { projectId: 7 }, { assetType: 'HTTP_API' }, { assetType: null }, { name: 'list' }]) {
      expect(match([{ ...tool, ...patch }])).toBeUndefined()
    }
  })
})
