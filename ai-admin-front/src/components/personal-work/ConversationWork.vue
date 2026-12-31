<script setup lang="ts">
import { ref, watch } from 'vue'
import { listPersonalWork, type PersonalWorkItem } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'
import WorkRows from './WorkRows.vue'
const props = defineProps<{ sessionId: string }>()
const work = usePersonalWork()
const rows = ref<PersonalWorkItem[]>([])
const failed = ref(false)
watch(() => [props.sessionId, work.version, work.actor], async (_, __, cleanup) => {
  rows.value = []
  failed.value = false
  if (!props.sessionId || !work.actor) return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  try {
    const { data } = await listPersonalWork({ sessionId: props.sessionId }, controller.signal)
    if (!controller.signal.aborted) {
      rows.value = data.items
      failed.value = !!data.unavailable.length
    }
  } catch { if (!controller.signal.aborted) failed.value = true }
}, { immediate:true })
</script>
<template>
  <aside v-if="rows.length || failed" aria-label="关联工作">
    <strong>关联工作</strong>
    <WorkRows :items="rows" compact />
    <small v-if="failed">部分关联工作暂时无法加载</small>
  </aside>
</template>
