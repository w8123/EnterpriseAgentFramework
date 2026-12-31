<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { getBusinessMethod } from '@/api/businessMethod'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import { platformSessionId } from '@/auth/platformSession'
import { isBusinessMethodInfo, type BusinessMethodInfo } from '@/types/businessMethod'
import BusinessMethodDetailDialog from '@/views/capability/components/BusinessMethodDetailDialog.vue'
import HttpApiDetailDialog from '@/views/api/components/HttpApiDetailDialog.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { projectError } from './resourceModel'

const props = defineProps<{ workspace: ResourceWorkspace; row?: BusinessResource; pendingChange?: boolean }>()
const emit = defineEmits<{ close: []; changed: []; 'semantic-saved': [] }>()
const route = useRoute()
const initialTab = computed(() => route.query.capabilityPanel === 'semantics' ? 'semantics' : 'contract')
const detail = shallowRef<{ method: BusinessMethodInfo; contextKey: string }>()
const error = ref('')
const retry = ref(0)
let generation = 0

watch([platformSessionId, () => props.workspace.projectId, () => props.workspace.projectCode,
  () => props.row?.subjectType, () => props.row?.qualifiedName, () => props.row?.subjectId, retry], async ([sessionId], _, cleanup) => {
  let active = true
  cleanup(() => { active = false })
  detail.value = undefined
  error.value = ''
  const { row, workspace } = props
  if (!row || row.subjectType !== 'BUSINESS_METHOD') return
  if (!sessionId) {
    error.value = '登录状态已失效，请重新登录。'
    return
  }
  const request = ++generation
  try {
    const { data } = await getBusinessMethod(row.qualifiedName)
    if (!active) return
    if (data?.status === 'REMOVED') {
      error.value = '这项业务方法已不存在，请刷新目录。'
      return
    }
    if (!isBusinessMethodInfo(data) || data.assetId !== row.subjectId || data.qualifiedName !== row.qualifiedName
      || data.projectId !== workspace.projectId || data.projectCode !== workspace.projectCode) {
      error.value = '该方法与当前项目的资产标识不一致，请刷新目录后重试。'
      return
    }
    detail.value = {
      method: data,
      contextKey: JSON.stringify([sessionId, data.projectId, data.projectCode, data.assetId, data.qualifiedName, request]),
    }
  } catch (cause) {
    if (active) error.value = projectError(cause, '读取业务方法失败，请稍后重试。')
  }
}, { immediate: true })
</script>

<template>
  <HttpApiDetailDialog v-if="row?.subjectType === 'HTTP_API'" :model-value="true" :api-id="row.subjectId"
    :key="'api:' + initialTab" :initial-tab="initialTab"
    :resource-owner="{ projectId: workspace.projectId, projectCode: workspace.projectCode, qualifiedName: row.qualifiedName }"
    @update:model-value="!$event && emit('close')" @updated="emit('changed')" @semantic-saved="emit('semantic-saved')">
    <template #relations><slot name="relations" /></template>
  </HttpApiDetailDialog>
  <BusinessMethodDetailDialog v-else-if="detail" :model-value="true" :method="detail.method"
    :context-key="detail.contextKey"
    :key="'method:' + initialTab" :initial-tab="initialTab" :pending-change="pendingChange"
    @update:model-value="!$event && emit('close')" @semantic-saved="emit('semantic-saved')">
    <template #relations><slot name="relations" /></template>
  </BusinessMethodDetailDialog>
  <AppDialog v-else-if="error || !row" :model-value="true" title="无法打开能力详情" width="min(460px, 92vw)"
    @update:model-value="!$event && emit('close')">
    <p role="alert">{{ error || '当前范围内没有唯一匹配的能力，请核对项目、模块及能力标识。' }}</p>
    <template #footer>
      <LiquidGlassButton @click="emit('close')">返回列表</LiquidGlassButton>
      <LiquidGlassButton v-if="row" type="primary" @click="retry++">重试</LiquidGlassButton>
    </template>
  </AppDialog>
  <div v-else class="method-loading" role="status">
    正在读取 {{ row.title || row.qualifiedName }}
    <LiquidGlassButton link @click="emit('close')">取消</LiquidGlassButton>
  </div>
</template>

<style scoped>
.method-loading { position: fixed; inset: 12px 0 auto; margin-inline: auto; width: fit-content; max-width: 90vw;
  background: var(--el-bg-color-overlay); box-shadow: var(--el-box-shadow-light); border-radius: var(--radius-md);
  z-index: 2000; padding: 10px 18px; overflow-wrap: anywhere; font-size: 14px; }
</style>
