<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter, type LocationQuery } from 'vue-router'
import DocumentHome from './DocumentHome.vue'
import { controlRequest } from '@/api/request'
import { listAgents } from '@/api/workflow'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformPermission, PLATFORM_PERMISSION_AGENT_READ } from '@/auth/platformAccess'
import type { Answer, Command, WorkspaceClient, ResponseBody } from '@/documents/client'

const router = useRouter()
const route = useRoute()
const Workspace = defineAsyncComponent(() => import('@/documents/Workspace.vue'))
function initialSelection(query: LocationQuery) {
  const id = (v: unknown) => typeof v === 'string' && v.length > 0 && v.length <= 128 ? v : undefined
  return { documentId: id(query.documentId), agentId: id(query.agentId) }
}
const initial = computed(() => initialSelection(route.query))
const workspace = ref<{ dirty: boolean; documentId?: string }>()
const selectionKey = ref(0)
// The file menu already loaded this draft. Reflect it in the URL without
// remounting the editor, fetching the file twice or resetting the assistant.
watch(() => workspace.value?.documentId, (id) => {
  if (id && initial.value.documentId && id !== initial.value.documentId)
    void router.replace({ query: { ...route.query, documentId: id }, hash: route.hash })
})
function needsReload(next: typeof initial.value, previous: typeof initial.value) {
  return next.agentId !== previous.agentId ||
    (next.documentId !== previous.documentId && (!next.documentId || next.documentId !== workspace.value?.documentId))
}
watch(initial, (next, previous) => {
  if (needsReload(next, previous)) selectionKey.value++
})
function open(id: string) {
  void router.push({ name: 'DocumentWorkspace', query: { ...route.query, documentId: id } })
}
function back() {
  void router.replace({ name: 'DocumentWorkspace', query: { ...route.query, documentId: undefined } })
}
const canLeave = () => !workspace.value?.dirty || window.confirm('仍有未保存的更改，确认离开？')
onBeforeRouteLeave(canLeave)
onBeforeRouteUpdate((to) => !needsReload(initialSelection(to.query), initial.value) || canLeave())
const client: WorkspaceClient = {
  defaultAssistant: {
    name: '通用文档助手',
    description: '使用平台默认模型和文档工具，可以起草、修改、润色或临时挂载 Skill。不会加载企业智能体的业务规则。',
  },
  async command<C extends Command>(cmd: C) {
    return (
      await controlRequest.post<ResponseBody<C>>('/api/me/documents/commands', cmd, {
        errorFeedback: 'local',
        timeout: 45000,
      })
    ).data
  },
  async agents() {
    if (!hasPlatformPermission(platformSessionUser.value?.permissions, PLATFORM_PERMISSION_AGENT_READ)) {
      return []
    }
    const agents = (await listAgents(undefined, { errorFeedback: 'local' })).data
    return agents
      .filter((a) => a.enabled !== false && a.activeConfigVersionId)
      .map((a) => ({ id: a.id, name: a.name, description: a.description || undefined }))
  },
  async run({ message, agentId, sessionId, workspace }, signal) {
    return (
      await controlRequest.post<Answer>(
        agentId ? '/api/runtime/agents/execute' : '/api/me/documents/execute',
        agentId ? { message, agentId, sessionId, workspace } : { message, sessionId, workspace },
        { signal, timeout: 300000, errorFeedback: 'local' },
      )
    ).data
  },
}
</script>
<template>
  <DocumentHome v-if="!initial.documentId" :client="client" @open="open" @back="router.push('/me')" />
  <Workspace
    v-else
    :key="selectionKey"
    ref="workspace"
    :client="client"
    :options="{}"
    :initial="initial"
    back
    @back="back"
  />
</template>
