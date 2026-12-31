<script setup lang="ts">
import { onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { AssetReferences } from '@/types/assetReferences'
import type { BusinessResource } from '@/api/projectBusinessResources'
import { getBusinessMethod, getBusinessMethodReferences } from '@/api/businessMethod'
import { getHttpApiReferences } from '@/api/httpApi'
import { referenceKindLabel, referenceStage, usageRoute } from '@/views/capability/referenceUsage'

const props = defineProps<{ resource: BusinessResource; projectCode: string; projectId: number }>()
const router = useRouter()
const loading = ref(false)
const references = shallowRef<AssetReferences>()
const failed = ref(false)
let sequence = 0
watch(() => [props.projectCode, props.projectId, props.resource.subjectType, props.resource.subjectId,
  props.resource.qualifiedName, props.resource.revision], () => {
  sequence++
  loading.value = failed.value = false
  references.value = undefined
}, { flush: 'sync' })
onBeforeUnmount(() => { sequence++ })
async function inspect() {
  if (loading.value) return
  const token = ++sequence
  loading.value = true
  failed.value = false
  references.value = undefined
  const { resource, projectCode, projectId } = props
  try {
    let result: AssetReferences
    if (resource.subjectType === 'BUSINESS_METHOD') {
      const method = (await getBusinessMethod(resource.qualifiedName)).data
      if (token !== sequence) return
      if (method.status === 'REMOVED' || method.projectCode !== projectCode || method.projectId !== projectId || method.assetId !== resource.subjectId ||
          method.qualifiedName !== resource.qualifiedName) throw new Error('Resource changed')
      result = (await getBusinessMethodReferences(projectCode, method.name)).data
    } else if (resource.subjectType === 'HTTP_API') {
      result = (await getHttpApiReferences(resource.subjectId)).data
    } else return
    if (!Array.isArray(result?.references)) throw new Error('Unknown usage')
    if (token === sequence) references.value = result
  } catch { if (token === sequence) failed.value = true }
  finally { if (token === sequence) loading.value = false }
}
</script>

<template>
  <div class="usage">
    <LiquidGlassButton link type="primary" :loading="loading" @click="inspect">
      {{ loading ? '查询引用中' : references ? '刷新影响范围' : '查看可能受影响的助手与工作流' }}
    </LiquidGlassButton>
    <p v-if="failed" role="alert">未能核实使用位置，请核对访问权限与资源版本后重试。</p>
    <template v-if="references">
      <p>当前为能力级引用，仅表示可能受影响。尚无直接引用此字段的证据。</p>
      <p v-if="references.runtimeEvidence !== 'COMPLETE' || references.publicationEvidence !== 'COMPLETE'">部分使用位置未知。</p>
      <p v-else-if="!references.references.length">未发现引用。</p>
      <div v-for="(usage, index) in references.references" :key="index">
        {{ referenceKindLabel(usage.kind) }} · {{ usage.name || usage.id }} · {{ referenceStage(usage.stage) }} {{ usage.version || '' }}
        <LiquidGlassButton v-if="usageRoute(usage)" link type="primary" @click="router.push(usageRoute(usage)!)">查看</LiquidGlassButton>
      </div>
    </template>
  </div>
</template>

<style scoped>
.usage { display: grid; justify-items: start; gap: 7px; padding-block: 10px; border-top: 1px solid var(--border-divider); }
.usage p { margin: 0; color: var(--text-secondary); font-size: 12px; line-height: 1.65; }
.usage :deep(.el-button) { white-space: normal; text-align: start; }
</style>
