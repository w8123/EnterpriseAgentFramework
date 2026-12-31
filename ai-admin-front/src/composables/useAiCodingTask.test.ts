import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { AiCodingHandoffPackage } from '@/types/aiCodingTask'
import { useAiCodingTask } from './useAiCodingTask'

const mocks = vi.hoisted(() => ({
  answerAiCodingQuestion: vi.fn(),
  cancelAiCodingTask: vi.fn(),
  finishAiCodingAcceptance: vi.fn(),
  listAiCodingTasks: vi.fn(),
  getAiCodingTask: vi.fn(),
  issueAiCodingHandoff: vi.fn(),
  post: vi.fn(),
}))

vi.mock('@/api/request', () => ({ controlRequest: { post: mocks.post } }))
vi.mock('@/auth/platformSession', () => ({ handlePlatformSessionFailure: vi.fn() }))

vi.mock('@/api/aiCodingTasks', () => ({
  answerAiCodingQuestion: mocks.answerAiCodingQuestion,
  cancelAiCodingTask: mocks.cancelAiCodingTask,
  finishAiCodingAcceptance: mocks.finishAiCodingAcceptance,
  getAiCodingTask: mocks.getAiCodingTask,
  issueAiCodingHandoff: mocks.issueAiCodingHandoff,
  listAiCodingTasks: mocks.listAiCodingTasks,
  verifyAiCodingAcceptanceReadiness: vi.fn(),
}))

function task(taskId: string) {
  return {
    taskId,
    executionStatus: 'CREATED',
    connection: {
      status: 'WAITING_CONNECT',
    },
  }
}

function handoff(taskId: string): AiCodingHandoffPackage {
  return {
    taskId,
    activationCode: `code-${taskId}`,
    activationExpiresAt: '2099-01-01T00:00:00Z',
  }
}

describe('useAiCodingTask', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('requests a one-time claim code without supplying an issuer or a body', async () => {
    const api = await vi.importActual<typeof import('@/api/aiCodingTasks')>('@/api/aiCodingTasks')
    const response = { data: handoff('task/1') }
    mocks.post.mockResolvedValueOnce(response)
    expect(await api.issueAiCodingHandoff('task/1')).toEqual(response)
    expect(mocks.post).toHaveBeenCalledWith('/api/ai-coding-console/tasks/task%2F1/claim-codes')
  })

  it('publishes background task and detail together without toggling loading', async () => {
    const kernel = useAiCodingTask()
    mocks.listAiCodingTasks.mockResolvedValueOnce({ data: [task('new-task')] })
    mocks.getAiCodingTask.mockResolvedValueOnce({ data: { task: task('new-task'), readiness: [], events: [], questions: [], artifacts: [] } })
    const polling = kernel.refreshTasksInBackground({ projectCode: 'demo' }, (rows) => rows[0] || null, () => true)
    expect(kernel.loading.value).toBe(false)
    await polling
    expect(kernel.tasks.value.map((item) => item.taskId)).toEqual(['new-task'])
    expect(kernel.selectedTaskDetail.value?.task.taskId).toBe('new-task')
  })

  it('keeps confirmed task state if a background detail fails or a user action intervenes', async () => {
    const kernel = useAiCodingTask()
    mocks.listAiCodingTasks.mockResolvedValueOnce({ data: [task('old-task')] })
    await kernel.loadTasks({ projectCode: 'demo' })
    mocks.getAiCodingTask.mockResolvedValueOnce({ data: { task: task('old-task'), readiness: [], events: [], questions: [], artifacts: [] } })
    await kernel.refreshTask('old-task')
    mocks.listAiCodingTasks.mockResolvedValueOnce({ data: [task('new-task')] })
    mocks.getAiCodingTask.mockRejectedValueOnce(new Error('offline'))
    await expect(kernel.refreshTasksInBackground({ projectCode: 'demo' }, (rows) => rows[0] || null, () => true)).rejects.toThrow('offline')
    expect(kernel.tasks.value[0]?.taskId).toBe('old-task')
    expect(kernel.selectedTaskDetail.value?.task.taskId).toBe('old-task')

    let resolveList!: (value: { data: ReturnType<typeof task>[] }) => void
    mocks.listAiCodingTasks.mockImplementationOnce(() => new Promise((resolve) => { resolveList = resolve }))
    const polling = kernel.refreshTasksInBackground({ projectCode: 'demo' }, (rows) => rows[0] || null, () => true)
    kernel.reset()
    resolveList({ data: [task('new-task')] })
    mocks.getAiCodingTask.mockResolvedValueOnce({ data: { task: task('new-task'), readiness: [], events: [], questions: [], artifacts: [] } })
    await polling
    expect(kernel.tasks.value).toEqual([])
    expect(kernel.selectedTaskDetail.value).toBeNull()
  })

  it('does not let an older task-list response overwrite the latest project', async () => {
    let resolveOlder:
      | ((value: { data: ReturnType<typeof task>[] }) => void)
      | undefined
    mocks.listAiCodingTasks
      .mockImplementationOnce(() => new Promise((resolve) => {
        resolveOlder = resolve
      }))
      .mockResolvedValueOnce({
        data: [task('latest-project-task')],
      })
    const kernel = useAiCodingTask()

    const olderLoad = kernel.loadTasks({ projectCode: 'older-project' })
    await kernel.loadTasks({ projectCode: 'latest-project' })
    resolveOlder?.({
      data: [task('older-project-task')],
    })
    await olderLoad

    expect(kernel.tasks.value.map((item) => item.taskId)).toEqual([
      'latest-project-task',
    ])
    expect(kernel.loading.value).toBe(false)
  })

  it('does not let an older detail response replace the task opened last', async () => {
    let resolveOlder:
      | ((value: {
          data: {
            task: ReturnType<typeof task>
            readiness: never[]
            events: never[]
            questions: never[]
            artifacts: never[]
          }
        }) => void)
      | undefined
    mocks.getAiCodingTask
      .mockImplementationOnce(() => new Promise((resolve) => {
        resolveOlder = resolve
      }))
      .mockResolvedValueOnce({
        data: {
          task: task('latest-task'),
          readiness: [],
          events: [],
          questions: [],
          artifacts: [],
        },
      })
    const kernel = useAiCodingTask()

    const olderLoad = kernel.refreshTask('older-task')
    await kernel.refreshTask('latest-task')
    resolveOlder?.({
      data: {
        task: task('older-task'),
        readiness: [],
        events: [],
        questions: [],
        artifacts: [],
      },
    })
    await olderLoad

    expect(kernel.selectedTaskDetail.value?.task.taskId).toBe('latest-task')
    expect(kernel.tasks.value.map((item) => item.taskId)).toEqual([
      'latest-task',
    ])
  })

  it('does not let an older handoff response replace the handoff issued last', async () => {
    let resolveOlder:
      | ((value: { data: ReturnType<typeof handoff> }) => void)
      | undefined
    mocks.issueAiCodingHandoff
      .mockImplementationOnce(() => new Promise((resolve) => {
        resolveOlder = resolve
      }))
      .mockResolvedValueOnce({
        data: handoff('latest-task'),
      })
    mocks.getAiCodingTask.mockResolvedValueOnce({
      data: {
        task: task('latest-task'),
        readiness: [],
        events: [],
        questions: [],
        artifacts: [],
      },
    })
    const kernel = useAiCodingTask()

    const olderIssue = kernel.reissueHandoff('older-task')
    await kernel.reissueHandoff('latest-task')
    expect(mocks.issueAiCodingHandoff).toHaveBeenLastCalledWith('latest-task')
    resolveOlder?.({
      data: handoff('older-task'),
    })
    await olderIssue

    expect(kernel.latestHandoff.value?.taskId).toBe('latest-task')
    expect(kernel.selectedTaskDetail.value?.task.taskId).toBe('latest-task')
    expect(mocks.getAiCodingTask).toHaveBeenCalledTimes(1)
    expect(mocks.getAiCodingTask).toHaveBeenCalledWith('latest-task')
  })

  it('invalidates in-flight requests when the owning workbench resets', async () => {
    let resolvePending:
      | ((value: { data: ReturnType<typeof task>[] }) => void)
      | undefined
    mocks.listAiCodingTasks.mockImplementationOnce(() => new Promise((resolve) => {
      resolvePending = resolve
    }))
    const kernel = useAiCodingTask()

    const pendingLoad = kernel.loadTasks({ projectCode: 'old-project' })
    kernel.reset()
    resolvePending?.({
      data: [task('old-project-task')],
    })
    await pendingLoad

    expect(kernel.tasks.value).toEqual([])
    expect(kernel.selectedTaskDetail.value).toBeNull()
    expect(kernel.latestHandoff.value).toBeNull()
    expect(kernel.loading.value).toBe(false)
  })

  it('does not publish a task refresh triggered by an action from a reset workbench', async () => {
    let resolvePending: (() => void) | undefined
    mocks.answerAiCodingQuestion.mockImplementationOnce(() => new Promise<void>((resolve) => {
      resolvePending = resolve
    }))
    mocks.getAiCodingTask.mockResolvedValueOnce({
      data: {
        task: task('old-project-task'),
        readiness: [],
        events: [],
        questions: [],
        artifacts: [],
      },
    })
    const kernel = useAiCodingTask()

    const pendingAnswer = kernel.answerQuestion(
      'old-project-task',
      'question-1',
      'answer',
    )
    kernel.reset()
    resolvePending?.()
    await pendingAnswer
    expect(mocks.answerAiCodingQuestion).toHaveBeenCalledExactlyOnceWith('old-project-task', 'question-1', 'answer')

    expect(kernel.tasks.value).toEqual([])
    expect(kernel.selectedTaskDetail.value).toBeNull()
  })

  it('does not upsert a task mutation completed after its workbench reset', async () => {
    let resolvePending:
      | ((value: { data: ReturnType<typeof task> }) => void)
      | undefined
    mocks.cancelAiCodingTask.mockImplementationOnce(() => new Promise((resolve) => {
      resolvePending = resolve
    }))
    mocks.getAiCodingTask.mockResolvedValueOnce({
      data: {
        task: task('old-project-task'),
        readiness: [],
        events: [],
        questions: [],
        artifacts: [],
      },
    })
    const kernel = useAiCodingTask()

    const pendingCancel = kernel.cancelTask('old-project-task')
    kernel.reset()
    resolvePending?.({
      data: task('old-project-task'),
    })
    await pendingCancel
    expect(mocks.cancelAiCodingTask).toHaveBeenCalledExactlyOnceWith('old-project-task')

    expect(kernel.tasks.value).toEqual([])
    expect(kernel.selectedTaskDetail.value).toBeNull()
  })

  it('does not let a list snapshot started before a local mutation erase it', async () => {
    let resolvePending:
      | ((value: { data: ReturnType<typeof task>[] }) => void)
      | undefined
    mocks.listAiCodingTasks.mockImplementationOnce(() => new Promise((resolve) => {
      resolvePending = resolve
    }))
    const kernel = useAiCodingTask()

    const pendingLoad = kernel.loadTasks({ projectCode: 'demo' })
    kernel.upsertTask(task('new-task') as never)
    resolvePending?.({ data: [] })
    await pendingLoad

    expect(kernel.tasks.value.map((item) => item.taskId)).toEqual(['new-task'])
  })

  it('does not keep an older activation code when reissuing fails', async () => {
    mocks.issueAiCodingHandoff
      .mockResolvedValueOnce({
        data: handoff('current-task'),
      })
      .mockRejectedValueOnce(new Error('handoff endpoint down'))
    mocks.getAiCodingTask.mockResolvedValueOnce({
      data: {
        task: task('current-task'),
        readiness: [],
        events: [],
        questions: [],
        artifacts: [],
      },
    })
    const kernel = useAiCodingTask()

    await kernel.reissueHandoff('current-task')
    expect(kernel.latestHandoff.value?.taskId).toBe('current-task')

    await expect(kernel.reissueHandoff('current-task')).rejects.toThrow(
      'handoff endpoint down',
    )
    expect(kernel.latestHandoff.value).toBeNull()
  })

  it('uses only the current session identity for acceptance', async () => {
    const current = task('current-task')
    mocks.finishAiCodingAcceptance.mockResolvedValueOnce({ data: current })
    mocks.getAiCodingTask.mockResolvedValueOnce({ data: { task: current } })
    await useAiCodingTask().finishAcceptance('current-task', true, 'reviewed')
    expect(mocks.finishAiCodingAcceptance).toHaveBeenCalledExactlyOnceWith('current-task', { passed: true, message: 'reviewed' })
  })
})
