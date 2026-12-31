<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { getWorkDetail, type PersonalWorkItem, type WorkEvent } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'
import { sourceTarget } from '@/utils/personalWorkTargets'
import { kinds } from './labels'
import SystemIcon from './SystemIcon.vue'
import { useWorkNotifications } from './notifications'

const PersonalBrief = defineAsyncComponent(() => import('./PersonalBrief.vue'))
const ReportSettings = defineAsyncComponent(() => import('./ReportSettings.vue'))

const ApprovalAction = defineAsyncComponent(() => import('./ApprovalAction.vue'))
const WorkSearch = defineAsyncComponent(() => import('./WorkSearch.vue'))
const work = usePersonalWork()
const route = useRoute()
const router = useRouter()
const item = ref<PersonalWorkItem>()
const events = ref<WorkEvent[]>([])
const error = ref('')
const processing = ref(false)
const reload = ref(0)
const target = computed(() => item.value?.kind === 'memory' ? '/me/memories' : item.value && sourceTarget(item.value))
const actionable = computed(() => item.value && (['workflow','business'].includes(item.value.kind) ||
  (item.value.state === 'todo' && ['mcp','platform','review'].includes(item.value.kind))))
useWorkNotifications(work)
const stop = work.start()
onBeforeUnmount(stop)

function close() { work.active = '' }
watch(() => route.path, () => work.closePanels())
watch([() => work.active, reload], async ([id],_,cleanup) => {
  error.value = ''
  processing.value = false
  item.value = undefined
  events.value = []
  if (!id) return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  try {
    const { data } = await getWorkDetail(id,controller.signal)
    if (controller.signal.aborted) return
    item.value = data.item
    events.value = data.events
    if (data.item.report && !data.item.read) {
      try { await work.markRead([data.item]) }
      catch { if (!controller.signal.aborted) error.value = '汇报可能已更新，未标记为已读。' }
    }
  } catch {
    if (!controller.signal.aborted) error.value = '工作已更新、不可见或来源暂不可用。'
  }
}, { immediate:true })
function changed() {
  close()
  void work.invalidate()
}
</script>
<template>
  <PersonalBrief v-if="work.brief" />
  <ReportSettings v-if="work.settings" />
  <WorkSearch v-if="work.searching" />
  <AppDrawer v-if="work.active" :model-value="true" :title="item?.report ? 'AI 汇报' : '工作详情'"
    size="min(500px, 100vw)" @update:model-value="!$event && close()">
    <p v-if="error" role="alert">{{ error }}<LiquidGlassButton link @click="reload++">刷新</LiquidGlassButton></p>
    <template v-if="item">
      <div class="source"><SystemIcon :code="item.projectCode" />{{ work.systemName(item.projectCode) }} · {{ kinds[item.kind] || '工作' }}</div>
      <h2>{{ item.title }}</h2>
      <p>{{ item.description }}</p>
      <strong>{{ item.status }}</strong>
      <section v-if="events.length" class="history">
        <h3>工作进展</h3>
        <p v-for="(event,n) in events" :key="n"><time>{{ new Date(event.time).toLocaleString('zh-CN',{ hour12:false }) }}</time> {{ event.status }}</p>
      </section>
      <ApprovalAction v-if="processing && actionable" :item="item" @changed="changed" @close="processing=false" />
    </template>
    <p v-else-if="!error">正在核对最新状态…</p>
    <template #footer>
      <template v-if="item">
        <LiquidGlassButton v-if="item.sessionId && item.kind !== 'delegation'" @click="router.push({ path:'/me/conversations', query:{ sessionId:item.sessionId,projectCode:item.projectCode || undefined } }); close()">关联对话</LiquidGlassButton>
        <LiquidGlassButton v-if="target" :type="actionable ? 'default' : 'primary'" @click="router.push(target); close()">{{ item.kind === 'memory' ? '核对记忆' : item.kind === 'delegation' ? '关联对话' : '查看原任务' }}</LiquidGlassButton>
        <LiquidGlassButton v-if="actionable" type="primary" @click="processing=true">{{ item.state === 'todo' ? '去处理' : '查看办理详情' }}</LiquidGlassButton>
      </template>
    </template>
  </AppDrawer>
</template>
<style scoped>
.source { display:flex; gap:10px; align-items:center; color:var(--text-muted); font-size:13px; }
h2 { font-size:21px; margin-top:20px; overflow-wrap:anywhere; }
p { color:var(--text-secondary); font-size:14px; line-height:1.8; overflow-wrap:anywhere; }
strong { color:var(--brand-on-surface); font-size:14px; }
.history { border-top:1px solid var(--border-divider); margin-top:24px; }
time { display:block; color:var(--text-muted); font-size:12px; }
p[role="alert"] { color:var(--status-danger); }
</style>
