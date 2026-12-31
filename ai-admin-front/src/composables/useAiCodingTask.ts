import { ref } from 'vue'
import {
  answerAiCodingQuestion,
  cancelAiCodingTask,
  finishAiCodingAcceptance,
  getAiCodingTask,
  issueAiCodingHandoff,
  listAiCodingTasks,
  verifyAiCodingAcceptanceReadiness,
} from '@/api/aiCodingTasks'
import type {
  AiCodingHandoffPackage,
  AiCodingTask,
  AiCodingTaskDetail,
} from '@/types/aiCodingTask'

type DetailView = 'full' | 'workbench'

async function readTaskDetail(taskId: string, view: DetailView) {
  if (view === 'workbench') return (await getAiCodingTask(taskId, view)).data
  return (await getAiCodingTask(taskId)).data
}

export function useAiCodingTask() {
  const tasks = ref<AiCodingTask[]>([])
  const selectedTaskDetail = ref<AiCodingTaskDetail | null>(null)
  const selectedDetailView = ref<DetailView>('full')
  const latestHandoff = ref<AiCodingHandoffPackage | null>(null)
  const loading = ref(false)
  const detailLoading = ref(false)
  let taskListLoadSequence = 0
  let taskDetailLoadSequence = 0
  let handoffIssueSequence = 0
  let stateGeneration = 0
  let taskMutationSequence = 0

  async function loadTasks(params: Parameters<typeof listAiCodingTasks>[0]) {
    const currentLoadSequence = ++taskListLoadSequence
    const currentMutationSequence = taskMutationSequence
    loading.value = true
    try {
      const response = await listAiCodingTasks(params)
      const rows = response.data || []
      if (
        currentLoadSequence !== taskListLoadSequence
        || currentMutationSequence !== taskMutationSequence
      ) {
        return tasks.value
      }
      tasks.value = rows
      if (
        selectedTaskDetail.value
        && !tasks.value.some(
          (task) => task.taskId === selectedTaskDetail.value?.task.taskId,
        )
      ) {
        selectedTaskDetail.value = null
      }
      return tasks.value
    } finally {
      if (currentLoadSequence === taskListLoadSequence) {
        loading.value = false
      }
    }
  }

  async function refreshTasksInBackground(
    params: Parameters<typeof listAiCodingTasks>[0],
    select: (tasks: AiCodingTask[]) => AiCodingTask | null,
    canApply: () => boolean,
    view: DetailView = 'full',
  ) {
    const listSequence = taskListLoadSequence
    const detailSequence = taskDetailLoadSequence
    const mutationSequence = taskMutationSequence
    const generation = stateGeneration
    const rows = (await listAiCodingTasks(params)).data || []
    const selected = select(rows)
    const detail = selected ? await readTaskDetail(selected.taskId, view) : null
    if (
      generation !== stateGeneration
      || listSequence !== taskListLoadSequence
      || detailSequence !== taskDetailLoadSequence
      || mutationSequence !== taskMutationSequence
      || !canApply()
    ) return false
    tasks.value = detail
      ? rows.map((task) => task.taskId === detail.task.taskId ? detail.task : task)
      : rows
    selectedDetailView.value = view
    selectedTaskDetail.value = detail
    return true
  }

  async function reissueHandoff(taskId: string) {
    const currentStateGeneration = stateGeneration
    const currentIssueSequence = ++handoffIssueSequence
    latestHandoff.value = null
    const handoff = (await issueAiCodingHandoff(taskId)).data
    if (
      currentStateGeneration !== stateGeneration
      || currentIssueSequence !== handoffIssueSequence
    ) {
      return handoff
    }
    latestHandoff.value = handoff
    await refreshTask(taskId, currentStateGeneration)
    return handoff
  }

  async function refreshTask(
    taskId: string,
    expectedStateGeneration = stateGeneration,
    view: DetailView = 'full',
  ) {
    const currentLoadSequence = ++taskDetailLoadSequence
    detailLoading.value = true
    try {
      const detail = await readTaskDetail(taskId, view)
      if (
        expectedStateGeneration !== stateGeneration
        || currentLoadSequence !== taskDetailLoadSequence
      ) {
        return detail
      }
      selectedDetailView.value = view
      selectedTaskDetail.value = detail
      upsertTask(detail.task)
      return detail
    } finally {
      if (currentLoadSequence === taskDetailLoadSequence) detailLoading.value = false
    }
  }

  async function answerQuestion(
    taskId: string,
    questionId: string,
    answer: string,
  ) {
    const currentStateGeneration = stateGeneration
    await answerAiCodingQuestion(
      taskId,
      questionId,
      answer,
    )
    return refreshTask(taskId, currentStateGeneration)
  }

  async function finishAcceptance(
    taskId: string,
    passed: boolean,
    message: string,
  ) {
    const currentStateGeneration = stateGeneration
    const task = (
      await finishAiCodingAcceptance(taskId, {
        passed,
        message,
      })
    ).data
    if (currentStateGeneration === stateGeneration) {
      upsertTask(task)
    }
    return refreshTask(taskId, currentStateGeneration)
  }

  async function verifyAcceptanceReadiness(taskId: string) {
    const currentStateGeneration = stateGeneration
    const verification = (
      await verifyAiCodingAcceptanceReadiness(taskId)
    ).data
    if (currentStateGeneration === stateGeneration) {
      upsertTask(verification.task)
    }
    await refreshTask(taskId, currentStateGeneration)
    return verification
  }

  async function cancelTask(taskId: string) {
    const currentStateGeneration = stateGeneration
    const task = (await cancelAiCodingTask(taskId)).data
    if (currentStateGeneration === stateGeneration) {
      upsertTask(task)
    }
    return refreshTask(taskId, currentStateGeneration)
  }

  function upsertTask(task: AiCodingTask) {
    taskMutationSequence += 1
    const index = tasks.value.findIndex((item) => item.taskId === task.taskId)
    if (index >= 0) tasks.value[index] = task
    else tasks.value.unshift(task)
  }

  function reset() {
    stateGeneration += 1
    taskMutationSequence += 1
    taskListLoadSequence += 1
    taskDetailLoadSequence += 1
    handoffIssueSequence += 1
    tasks.value = []
    selectedDetailView.value = 'full'
    selectedTaskDetail.value = null
    latestHandoff.value = null
    loading.value = false
    detailLoading.value = false
  }

  return {
    tasks,
    selectedTaskDetail,
    selectedDetailView,
    latestHandoff,
    loading,
    detailLoading,
    loadTasks,
    refreshTasksInBackground,
    reissueHandoff,
    refreshTask,
    refreshWorkbenchTask: (taskId: string) => refreshTask(taskId, stateGeneration, 'workbench'),
    answerQuestion,
    verifyAcceptanceReadiness,
    finishAcceptance,
    cancelTask,
    upsertTask,
    reset,
  }
}
