<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { platformSessionId } from '@/auth/platformSession'
import { resourceKindLabels } from '@/auth/independentResources'
import { getSubjectImpacts, type ResourceImpact, type SubjectImpacts } from '@/api/resourceAccess'
import ResourceAccessDialog from '@/components/common/ResourceAccessDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'

const props = defineProps<{ subjectType: 'USER' | 'TEAM'; subjectId: number }>()
const emit = defineEmits<{ checked: [clear: boolean] }>()
const selected = ref<ResourceImpact>()
const impacts = ref<SubjectImpacts>()
const failed = ref(false)
let generation = 0

async function refresh() {
  const current = ++generation
  emit('checked', false)
  selected.value = impacts.value = undefined
  failed.value = false
  if (!platformSessionId.value) { failed.value = true; return }
  try {
    const { data } = await getSubjectImpacts(props.subjectType, props.subjectId)
    if (current !== generation) return
    if (!Array.isArray(data?.resources) || typeof data.truncated !== 'boolean' || !data.resources.every(item =>
      item && Object.prototype.hasOwnProperty.call(resourceKindLabels, item.kind)
      && typeof item.id === 'string' && item.id.trim() && typeof item.title === 'string')) throw new Error()
    impacts.value = data
    emit('checked', data.resources.length === 0 && !data.truncated)
  } catch {
    if (current === generation) failed.value = true
  }
}
watch([platformSessionId, () => props.subjectId, () => props.subjectType], refresh, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { generation++ })
</script>

<template>
  <section class="impacts">
    <header>
      <strong>{{ subjectType === 'USER' ? '负责的独立资源' : '团队获授的独立资源' }}</strong>
      <LiquidGlassButton link :disabled="!failed && !impacts" @click="refresh">重新检查</LiquidGlassButton>
    </header>
    <p v-if="failed" role="alert">无法核对独立资源，请确认当前账号具有平台管理权限后重试。</p>
    <p v-else-if="!impacts" role="status">正在核对独立资源…</p>
    <p v-else-if="!impacts.resources.length && !impacts.truncated" role="status">没有需要处理的独立资源。</p>
    <template v-else>
      <p role="alert">{{ subjectType === 'USER'
        ? '停用前请逐项交接。原账号的业务身份、审批和运行记录不会转给接任人。'
        : '删除前请逐项撤销该团队的授权。需要其他团队接手时，请先另行授予必要权限。' }}</p>
      <ul>
        <li v-for="item in impacts.resources" :key="item.kind + '/' + item.id">
          <span>{{ resourceKindLabels[item.kind] }} · {{ item.title }} #{{ item.id }}</span>
          <LiquidGlassButton link @click="selected = item">查看授权</LiquidGlassButton>
        </li>
      </ul>
      <p v-if="impacts.truncated" role="alert">当前仅显示部分资源，处理后请重新检查。</p>
    </template>
    <ResourceAccessDialog v-if="selected" :kind="selected.kind" :resource-id="selected.id" :name="selected.title" @close="refresh" />
  </section>
</template>

<style scoped>
.impacts { display: grid; gap: var(--layout-control-gap); margin-block: 12px; }
header, li { display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; align-items: center; }
li span { flex: 1 1 180px; overflow-wrap: anywhere; }
ul { display: grid; gap: 6px; max-height: 30vh; overflow: auto; margin: 0; padding: 0; }
p { color: var(--text-secondary); margin: 0; line-height: 1.6; }
[role=alert] { color: var(--status-warning); }
</style>
