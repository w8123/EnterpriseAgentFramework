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

  it('matches both SDK business methods and HTTP APIs to catalog tools for MCP publication', () => {
    const tools: ToolInfo[] = [
      {
        id: 1,
        name: 'newbee_erpReceivablePage',
        qualifiedName: 'newbee-mall:erpReceivablePage',
        assetType: 'BUSINESS_METHOD',
        projectCode: 'newbee-mall',
      } as unknown as ToolInfo,
      {
        id: 2,
        name: 'order_refund_apply',
        qualifiedName: 'newbee-mall:order_refund_apply',
        assetType: 'HTTP_API',
        projectCode: 'newbee-mall',
      } as unknown as ToolInfo,
    ]

    const matchedBm = matchCatalogToolForCapability(
      {
        name: 'erpReceivablePage',
        kind: 'BUSINESS_METHOD',
        qualifiedName: 'newbee-mall:erpReceivablePage',
        catalogToolName: null,
      },
      tools,
      'newbee-mall',
    )
    expect(matchedBm?.name).toBe('newbee_erpReceivablePage')

    const matchedApi = matchCatalogToolForCapability(
      {
        name: 'order_refund_apply',
        kind: 'HTTP_API',
        qualifiedName: null,
        catalogToolName: 'order_refund_apply',
      },
      tools,
      'newbee-mall',
    )
    expect(matchedApi?.name).toBe('order_refund_apply')
  })
})
