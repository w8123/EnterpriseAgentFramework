import { vi } from 'vitest'
import type { RunOpsOverview } from '@/types/runops'
import { createEmptyRunOpsOverview } from './dashboardModel'

export const mocks = {
  getScanProjects: vi.fn(),
  listAgents: vi.fn(),
  getAgentStatistics: vi.fn(),
  listWorkflows: vi.fn(),
  getRunOpsOverview: vi.fn(),
  controlGet: vi.fn(),
  push: vi.fn(),
}

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: mocks.push }),
}))

vi.mock('@/api/scanProject', () => ({
  getScanProjects: () => mocks.getScanProjects(),
}))

vi.mock('@/api/workflow', () => ({
  listAgents: () => mocks.listAgents(),
  getAgentStatistics: () => mocks.getAgentStatistics(),
  listWorkflows: () => mocks.listWorkflows(),
}))

vi.mock('@/api/runops', () => ({
  getRunOpsOverview: (...args: unknown[]) => mocks.getRunOpsOverview(...args),
}))

vi.mock('@/api/request', () => ({
  controlRequest: { get: (...args: unknown[]) => mocks.controlGet(...args) },
}))

export function buildOverview(partial: Partial<RunOpsOverview> = {}): RunOpsOverview {
  return {
    ...createEmptyRunOpsOverview(1),
    totalRuns: 2,
    agentRuns: 2,
    completedRuns: 1,
    failedRuns: 1,
    distinctUsers: 2,
    identifiedRuns: 2,
    recordedTokens: 128,
    recordedTokenRuns: 1,
    trendBuckets: [
      { key: '2026-12-23T15:00', label: '15:00', runs: 1, tokens: 128, users: 1, completed: 1, terminal: 1 },
      { key: '2026-12-23T16:00', label: '16:00', runs: 1, tokens: 0, users: 1, completed: 0, terminal: 1 },
    ],
    topAgents: [
      {
        key: 'agent-1',
        agentId: 'agent-1',
        agentKeySlug: 'order-agent',
        agentName: '订单助手',
        projectCode: 'ORDER',
        runs: 2,
        completed: 1,
        terminal: 2,
      },
    ],
    projects: [
      {
        projectCode: 'ORDER',
        runs: 2,
        users: 2,
        tokens: 128,
        recordedTokenRuns: 1,
        completed: 1,
        terminal: 2,
        runSeries: [1, 1],
      },
    ],
    ...partial,
  }
}

export function mockAllReady(
  overview: Partial<RunOpsOverview> = {},
  knowledge: 'UP' | 'DOWN' = 'DOWN',
) {
  mocks.getScanProjects.mockResolvedValue({
    data: [
      {
        id: 1,
        name: '订单系统',
        projectCode: 'ORDER',
        baseUrl: '',
        contextPath: '',
        apiCount: 12,
        status: 'scanned',
      },
    ],
  })
  mocks.listAgents.mockResolvedValue({
    data: [
      {
        id: 'agent-1',
        keySlug: 'order-agent',
        name: '订单助手',
        projectCode: 'ORDER',
        enabled: true,
        activeConfigVersionId: 8,
      },
    ],
  })
  mocks.listWorkflows.mockResolvedValue({
    data: [{ id: 'w1', keySlug: 'order-sync', name: '订单同步', status: 'ACTIVE' }],
  })
  mocks.getAgentStatistics.mockResolvedValue({
    data: { totalAgents: 2, enabledAgents: 1, workflowToolAgents: 1, activeWorkflowTools: 1 },
  })
  mocks.getRunOpsOverview.mockResolvedValue({
    data: buildOverview(overview),
  })
  mocks.controlGet.mockResolvedValue({
    data: {
      services: {
        runtime: { status: 'UP' },
        capability: { status: 'UP' },
        model: { status: 'UP' },
        knowledge: { status: knowledge },
      },
    },
  })
}
