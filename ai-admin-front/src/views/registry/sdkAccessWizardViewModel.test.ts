import { existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import type { AiCodingTaskEvent } from '@/types/aiCodingTask'
import {
  buildOfflineSdkActivity,
  isClosedLoopInProgress,
  resolveSdkAccessOverview,
  resolveSdkAccessWorkbenchPanels,
  sdkGuideUrls,
  shouldShowSdkDiagnosticPanels,
} from './sdkAccessWizardViewModel'

it.each(Object.entries(sdkGuideUrls))('links the %s onboarding guide to its SDK README', (_, url) => {
  const path = new URL(url).pathname.split('/blob/main/')[1]
  expect(path).toMatch(/^sdks\/.+\/README\.md$/)
  expect(existsSync(resolve(process.cwd(), '..', path))).toBe(true)
})

function taskEvent(id: number, createdAt: string): AiCodingTaskEvent {
  return { id, createdAt, actorType: 'REACHAI', eventType: 'PROGRESS', message: `Task event ${id}` }
}

describe('buildOfflineSdkActivity', () => {
  const callback = {
    key: 'SDK_CALLBACK_READY', status: 'PASS',
    evidence: { scope: 'PROJECT', timeKind: 'LAST_SUCCESSFUL_CALLBACK', observedAt: '2026-11-30T11:00:00+08:00' },
  }

  it('shows instance and signed callback observations without an AI task', () => {
    const instance = { instanceId: 'erp-instance', lastHeartbeatAt: '2026-11-30T11:20:00+08:00' }

    expect(buildOfflineSdkActivity(instance, [callback], [])).toEqual([
      { id: 'instance:erp-instance', createdAt: instance.lastHeartbeatAt, title: '最近实例记录', message: 'erp-instance' },
      { id: 'sdk:callback', createdAt: callback.evidence.observedAt, title: '业务能力同步已验证' },
    ])
  })

  it('preserves real task events and returns the three latest observations by time', () => {
    const instance = { instanceId: 'erp-instance', lastHeartbeatAt: '2026-11-30T11:20:00+08:00' }
    const old = taskEvent(1, '2026-11-30T01:00:00Z')
    const latest = taskEvent(2, '2026-11-30T03:30:00Z')

    expect(buildOfflineSdkActivity(instance, [callback], [old, latest]).map(item => item.id))
      .toEqual([latest.id, 'instance:erp-instance', 'sdk:callback'])
    expect(buildOfflineSdkActivity(instance, [callback], [old, latest])[0]).toBe(latest)
  })

  it('ignores missing dates and callback evidence without a verified project observation', () => {
    const { scope, ...unscoped } = callback.evidence
    const readiness = [
      { ...callback, status: 'WARN' },
      { ...callback, evidence: 'ReachAI 已完成签名回调，验证时间：2026-11-30T11:00:00' },
      { ...callback, evidence: { ...callback.evidence, scope: 'TASK_WINDOW' } },
      { ...callback, evidence: unscoped },
      { ...callback, evidence: { ...callback.evidence, timeKind: 'LAST_HEARTBEAT' } },
      { ...callback, evidence: { ...callback.evidence, observedAt: '2026-11-30' } },
    ]

    expect(buildOfflineSdkActivity({ instanceId: 'erp-instance' }, readiness, [taskEvent(1, 'not a date')])).toEqual([])
  })

  it('uses only the latest verified callback when several observations are available', () => {
    const newer = { ...callback, evidence: { ...callback.evidence, observedAt: '2026-11-30T03:10:00Z' } }

    expect(buildOfflineSdkActivity(undefined, [callback, newer], [])).toEqual([
      { id: 'sdk:callback', createdAt: newer.evidence.observedAt, title: '业务能力同步已验证' },
    ])
  })
})

type OverviewInput = Parameters<typeof resolveSdkAccessOverview>[0]

const unregisteredProject: OverviewInput = {
  loading: false,
  sdkState: 'unregistered',
  businessConnectionState: 'disconnected',
  hasTask: false,
  taskAction: 'start',
  taskInterrupted: false,
  taskLoadFailed: false,
}

function resolveOverview(input: Partial<OverviewInput> = {}) {
  return resolveSdkAccessOverview({ ...unregisteredProject, ...input })
}

describe('resolveSdkAccessOverview', () => {
  it('has no action while the project is loading', () => {
    expect(resolveOverview({ loading: true }).action).toBe('none')
  })

  it('offers to check an integrated project with an offline service even if its AI task timed out', () => {
    expect(resolveOverview({
      sdkState: 'connected',
      hasTask: true,
      taskInterrupted: true,
    })).toMatchObject({ title: 'SDK 已接通 · 业务服务离线', action: 'check' })
  })

  it.each(['connected', 'unknown'] as const)(
    'offers to check an integrated project when its business connection is %s',
    (businessConnectionState) => {
      expect(resolveOverview({
        sdkState: 'connected',
        businessConnectionState,
        taskLoadFailed: true,
      }).action).toBe('check')
    },
  )

  it('shows a heartbeat read failure instead of a previous offline observation for an integrated SDK', () => {
    expect(resolveOverview({ sdkState: 'connected', heartbeatReadFailed: true })).toMatchObject({
      title: 'SDK 已接通 · 业务服务状态暂不可用',
      action: 'check',
    })
  })

  it('keeps the project check primary when an integrated project still has a task awaiting acceptance', () => {
    expect(resolveOverview({
      sdkState: 'connected',
      businessConnectionState: 'connected',
      hasTask: true,
      taskAction: 'acceptance',
    }).action).toBe('check')
  })

  it('offers to check when SDK evidence is unavailable even if a task can be resumed', () => {
    expect(resolveOverview({
      sdkState: 'unknown',
      businessConnectionState: 'connected',
      hasTask: true,
      taskInterrupted: true,
    }).action).toBe('check')
  })

  it('offers to check an incomplete project if the business service is offline', () => {
    expect(resolveOverview({
      sdkState: 'incomplete',
      hasTask: true,
      taskInterrupted: true,
    }).action).toBe('check')
  })

  it('offers to check an incomplete project without an AI task even when the service is online', () => {
    expect(resolveOverview({
      sdkState: 'incomplete',
      businessConnectionState: 'connected',
    }).action).toBe('check')
  })

  it('offers to resume interrupted AI work when the business service is online and integration is incomplete', () => {
    expect(resolveOverview({
      sdkState: 'incomplete',
      businessConnectionState: 'connected',
      hasTask: true,
      taskInterrupted: true,
    }).action).toBe('resume')
  })

  it.each(['question', 'acceptance', 'verify', 'detail'] as const)(
    'opens the existing task for %s when integration is incomplete and the service is online',
    (taskAction) => {
      expect(resolveOverview({
        sdkState: 'incomplete',
        businessConnectionState: 'connected',
        hasTask: true,
        taskAction,
      }).action).toBe('task')
    },
  )

  it('offers to resume an interrupted onboarding task before any instance is registered', () => {
    expect(resolveOverview({ hasTask: true, taskInterrupted: true }).action).toBe('resume')
  })

  it('opens a task awaiting an answer before any instance is registered', () => {
    expect(resolveOverview({ hasTask: true, taskAction: 'question' }).action).toBe('task')
  })

  it('offers to start onboarding if no instance or task exists', () => {
    expect(resolveOverview().action).toBe('start')
  })

  it('offers to start an unregistered project again when its only AI task is historical', () => {
    expect(resolveOverview({ hasTask: true, hasActionableTask: false, taskInterrupted: true }).action).toBe('start')
  })

  it('prioritizes checking an incomplete project over opening a historical AI task', () => {
    expect(resolveOverview({
      sdkState: 'incomplete', businessConnectionState: 'connected', hasTask: true,
      hasActionableTask: false, taskAction: 'detail',
    }).action).toBe('check')
  })

  it('opens an actionable unregistered task awaiting platform verification', () => {
    expect(resolveOverview({ hasTask: true, hasActionableTask: true, taskAction: 'verify' }).action).toBe('task')
  })

  it('reloads the task status before offering to start an onboarding task', () => {
    expect(resolveOverview({ taskAction: 'none', taskLoadFailed: true }).action).toBe('reload-task')
  })

  it('reloads the task status before starting again even when it has a historical task', () => {
    expect(resolveOverview({ hasTask: true, hasActionableTask: false, taskLoadFailed: true }).action).toBe('reload-task')
  })
})

type PanelsInput = Parameters<typeof resolveSdkAccessWorkbenchPanels>[0]

function resolvePanels(input: Partial<PanelsInput> = {}) {
  return resolveSdkAccessWorkbenchPanels({
    sdkState: 'unregistered',
    hasTask: false,
    taskNeedsAttention: false,
    businessConnectionState: 'disconnected',
    hasInstanceRecord: false,
    heartbeatReadFailed: false,
    ...input,
  })
}

describe('resolveSdkAccessWorkbenchPanels', () => {
  it('hides task and heartbeat panels before registration and without a task', () => {
    expect(resolvePanels()).toEqual({ task: 'hidden', heartbeat: 'hidden' })
  })

  it('shows work in progress before the first instance is registered', () => {
    expect(resolvePanels({ hasTask: true, taskNeedsAttention: true }))
      .toEqual({ task: 'expanded', heartbeat: 'hidden' })
  })

  it('shows both an actionable unfinished task and an observed online heartbeat', () => {
    expect(resolvePanels({
      sdkState: 'incomplete', hasTask: true, taskNeedsAttention: true,
      businessConnectionState: 'connected', hasInstanceRecord: true,
    })).toEqual({ task: 'expanded', heartbeat: 'online' })
  })

  it('reduces integrated projects to a task record even when an older task still needs attention', () => {
    expect(resolvePanels({
      sdkState: 'connected', hasTask: true, taskNeedsAttention: true,
      businessConnectionState: 'disconnected', hasInstanceRecord: true,
    })).toEqual({ task: 'record', heartbeat: 'offline' })
  })

  it('shows a task record when the SDK is unfinished but the task has no active work', () => {
    expect(resolvePanels({
      sdkState: 'incomplete', hasTask: true,
      businessConnectionState: 'disconnected', hasInstanceRecord: true,
    })).toEqual({ task: 'record', heartbeat: 'offline' })
  })

  it('does not treat unknown SDK readiness as unfinished work', () => {
    expect(resolvePanels({
      sdkState: 'unknown', hasTask: true, taskNeedsAttention: true,
      businessConnectionState: 'connected', hasInstanceRecord: true,
    })).toEqual({ task: 'record', heartbeat: 'online' })
  })

  it('distinguishes a failed heartbeat read from an observed offline service', () => {
    expect(resolvePanels({
      sdkState: 'connected', hasTask: true, hasInstanceRecord: true, heartbeatReadFailed: true,
    })).toEqual({ task: 'record', heartbeat: 'unavailable' })
  })

  it('shows a failed heartbeat read before any registration records are available', () => {
    expect(resolvePanels({ sdkState: 'unknown', businessConnectionState: 'unknown', heartbeatReadFailed: true }))
      .toEqual({ task: 'hidden', heartbeat: 'unavailable' })
  })

  it('shows an unavailable heartbeat for an integrated project without a current instance record', () => {
    expect(resolvePanels({ sdkState: 'connected', businessConnectionState: 'unknown' }))
      .toEqual({ task: 'hidden', heartbeat: 'unavailable' })
  })

  it.each(['connected', 'incomplete'] as const)('shows the %s project heartbeat without a task', (sdkState) => {
    expect(resolvePanels({ sdkState, businessConnectionState: 'connected', hasInstanceRecord: true }))
      .toEqual({ task: 'hidden', heartbeat: 'online' })
  })

  it('recedes duplicate task and online heartbeat cards while closed-loop module onboarding is active', () => {
    expect(resolvePanels({
      sdkState: 'incomplete',
      hasTask: true,
      taskNeedsAttention: true,
      businessConnectionState: 'connected',
      hasInstanceRecord: true,
      closedLoopStage: 'SELECTING_MODULES',
    })).toEqual({ task: 'record', heartbeat: 'hidden' })

    // If the business service drops offline mid-onboarding, surface the heartbeat panel as an alert
    expect(resolvePanels({
      sdkState: 'incomplete',
      hasTask: true,
      taskNeedsAttention: true,
      businessConnectionState: 'disconnected',
      hasInstanceRecord: true,
      closedLoopStage: 'RETROFITTING',
    })).toEqual({ task: 'record', heartbeat: 'offline' })
  })
})

describe('shouldShowSdkDiagnosticPanels', () => {
  it('hides diagnostic panels when unregistered with no task or active onboarding', () => {
    expect(shouldShowSdkDiagnosticPanels({
      loading: false,
      sdkState: 'unregistered',
      panels: { task: 'hidden', heartbeat: 'hidden' },
      closedLoopStage: null,
    })).toBe(false)
  })

  it('hides diagnostic panels during healthy CONNECTING / SELECTING_MODULES / RETROFITTING stages', () => {
    for (const stage of ['CONNECTING', 'SELECTING_MODULES', 'RETROFITTING', 'AWAITING_RISK_CONFIRM'] as const) {
      expect(isClosedLoopInProgress(stage)).toBe(true)
      expect(shouldShowSdkDiagnosticPanels({
        loading: false,
        sdkState: 'incomplete',
        panels: { task: 'record', heartbeat: 'hidden' },
        closedLoopStage: stage,
      })).toBe(false)
    }
  })

  it('surfaces diagnostic panels if service drops offline during active onboarding', () => {
    expect(shouldShowSdkDiagnosticPanels({
      loading: false,
      sdkState: 'incomplete',
      panels: { task: 'record', heartbeat: 'offline' },
      closedLoopStage: 'RETROFITTING',
    })).toBe(true)
  })

  it('shows diagnostic panels in READY_TO_OPEN, OPENED, and operational connected stages', () => {
    expect(shouldShowSdkDiagnosticPanels({
      loading: false,
      sdkState: 'incomplete',
      panels: { task: 'record', heartbeat: 'online' },
      closedLoopStage: 'READY_TO_OPEN',
    })).toBe(true)

    expect(shouldShowSdkDiagnosticPanels({
      loading: false,
      sdkState: 'connected',
      panels: { task: 'hidden', heartbeat: 'online' },
      closedLoopStage: 'OPENED',
    })).toBe(true)

    expect(shouldShowSdkDiagnosticPanels({
      loading: false,
      sdkState: 'connected',
      panels: { task: 'hidden', heartbeat: 'online' },
      closedLoopStage: null,
    })).toBe(true)
  })
})
