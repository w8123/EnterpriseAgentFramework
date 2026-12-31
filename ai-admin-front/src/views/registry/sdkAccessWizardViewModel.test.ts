import { existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import {
  resolveSdkAccessOverview,
  resolveSdkTaskEntry,
  sdkGuideUrls,
} from './sdkAccessWizardViewModel'

it.each(Object.entries(sdkGuideUrls))('links the %s onboarding guide to its SDK README', (_, url) => {
  const path = new URL(url).pathname.split('/blob/main/')[1]
  expect(path).toMatch(/^sdks\/.+\/README\.md$/)
  expect(existsSync(resolve(process.cwd(), '..', path))).toBe(true)
})

type OverviewInput = Parameters<typeof resolveSdkAccessOverview>[0]

const unregisteredProject: OverviewInput = {
  loading: false,
  sdkState: 'unregistered',
  businessConnectionState: 'disconnected',
  hasActionableTask: false,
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

  it('directs integrated projects to project details for health checks', () => {
    const overview = resolveOverview({ sdkState: 'connected', businessConnectionState: 'connected' })
    expect(overview.description).toContain('项目详情')
    expect(overview.description).not.toContain('下方')
  })

  it('offers to check an integrated project with an offline service even if its AI task timed out', () => {
    expect(resolveOverview({
      sdkState: 'connected',
      hasActionableTask: true,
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
      hasActionableTask: true,
      taskAction: 'acceptance',
    }).action).toBe('check')
  })

  it('offers to check when SDK evidence is unavailable even if a task can be resumed', () => {
    expect(resolveOverview({
      sdkState: 'unknown',
      businessConnectionState: 'connected',
      hasActionableTask: true,
      taskInterrupted: true,
    }).action).toBe('check')
  })

  it('offers to check an incomplete project if the business service is offline', () => {
    expect(resolveOverview({
      sdkState: 'incomplete',
      hasActionableTask: true,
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
      hasActionableTask: true,
      taskInterrupted: true,
    }).action).toBe('resume')
  })

  it.each(['question', 'acceptance', 'verify', 'detail'] as const)(
    'opens the existing task for %s when integration is incomplete and the service is online',
    (taskAction) => {
      expect(resolveOverview({
        sdkState: 'incomplete',
        businessConnectionState: 'connected',
        hasActionableTask: true,
        taskAction,
      }).action).toBe('task')
    },
  )

  it('offers to resume an interrupted onboarding task before any instance is registered', () => {
    expect(resolveOverview({ hasActionableTask: true, taskInterrupted: true }).action).toBe('resume')
  })

  it('opens a task awaiting an answer before any instance is registered', () => {
    expect(resolveOverview({ hasActionableTask: true, taskAction: 'question' }).action).toBe('task')
  })

  it('offers to start onboarding if no instance or task exists', () => {
    expect(resolveOverview().action).toBe('start')
  })

  it('offers to start an unregistered project again when its only AI task is historical', () => {
    expect(resolveOverview({ hasActionableTask: false, taskInterrupted: true }).action).toBe('start')
  })

  it('prioritizes checking an incomplete project over opening a historical AI task', () => {
    expect(resolveOverview({
      sdkState: 'incomplete', businessConnectionState: 'connected', hasActionableTask: false, taskAction: 'detail',
    }).action).toBe('check')
  })

  it('opens an actionable unregistered task awaiting platform verification', () => {
    expect(resolveOverview({ hasActionableTask: true, taskAction: 'verify' }).action).toBe('task')
  })

  it('reloads the task status before offering to start an onboarding task', () => {
    expect(resolveOverview({ taskAction: 'none', taskLoadFailed: true }).action).toBe('reload-task')
  })

  it('reloads the task status before starting again even when it has a historical task', () => {
    expect(resolveOverview({ hasActionableTask: false, taskLoadFailed: true }).action).toBe('reload-task')
  })
})

describe('resolveSdkTaskEntry', () => {
  it('omits task controls until the project has a task', () => {
    expect(resolveSdkTaskEntry()).toBe('hidden')
  })

  it.each(['WAITING_USER', 'ACCEPTANCE_READY', 'RESULT_APPLIED', 'READY', 'RUNNING'] as const)(
    'keeps unfinished tasks accessible regardless of SDK registration (%s)',
    status => expect(resolveSdkTaskEntry(status)).toBe('active'),
  )

  it.each(['COMPLETED', 'CANCELLED', 'FAILED'] as const)(
    'keeps %s tasks read-only even before the current SDK finishes setup',
    (status) => expect(resolveSdkTaskEntry(status)).toBe('record'),
  )
})
