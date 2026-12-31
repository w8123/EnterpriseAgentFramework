<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformGlobalPermissionGrant, PLATFORM_PERMISSION_ADMIN } from '@/auth/platformAccess'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { LiquidGlassCard, LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import WorkHeader from '@/components/personal-work/WorkHeader.vue'
import WorkRows from '@/components/personal-work/WorkRows.vue'
import WorkTabs from '@/components/personal-work/WorkTabs.vue'
import { kinds, labels } from '@/components/personal-work/labels'
import { usePersonalWork } from '@/store/personalWork'
import { listPersonalWork, type PersonalWorkItem, type WorkTab } from '@/api/personalWork'
const WorkflowApprovalDialog = defineAsyncComponent(() => import('@/components/personal-work/WorkflowApprovalDialog.vue'))
const PlatformApprovalDialog = defineAsyncComponent(() => import('@/components/personal-work/PlatformApprovalDialog.vue'))
const CapabilityAdditionDialog = defineAsyncComponent(() => import('@/components/personal-work/CapabilityAdditionDialog.vue'))

const route = useRoute()
const router = useRouter()
const work = usePersonalWork()
const reviews = computed(() => typeof route.query.reviews === 'string' && !route.query.ref ? route.query.reviews : '')
const singleApproval = computed(() => /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(reviews.value))
const admin = computed(() => hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_ADMIN))
const manage = ref(false)
const tab = ref<WorkTab>('todo')
const all = ref(false)
const q = ref('')
const project = ref('')
const kind = ref('')
const items = ref<PersonalWorkItem[]>([])
const projectCodes = ref<string[]>([])
const unreadVersion = ref<string>()
const next = ref<string | null>()
const busy = ref(false)
const reading = ref(false)
const warning = ref('')
let request: AbortController | undefined
let focus: string | undefined
let step: string | undefined

watch(() => route.query, query => {
  tab.value = Object.prototype.hasOwnProperty.call(labels,String(query.tab)) ? query.tab as WorkTab : 'todo'
  all.value = query.tab === 'all'
  q.value = String(query.q || '')
  project.value = String(query.projectCode || '')
  kind.value = String(query.kind || '')
  focus = typeof query.ref === 'string' ? query.ref : undefined
  step = typeof query.step === 'string' ? query.step : undefined
}, { immediate:true })

async function load(more = false) {
  request?.abort()
  request = new AbortController()
  const signal = request.signal
  const reference = focus
  busy.value = true
  warning.value = ''
  try {
    const { data } = await listPersonalWork({
      tab: all.value || reference ? undefined : tab.value,
      kind: kind.value || undefined, q: q.value.trim() || undefined, projectCode: project.value || undefined,
      cursor: more ? next.value || undefined : undefined, ref: reference, step: reference ? step : undefined,
    },signal)
    if (signal.aborted) return
    if (reference) {
      focus = undefined
      const selected = data.items[0]
      if (selected && data.items.length === 1) work.open(selected)
      else warning.value = '无法唯一定位该事项，请从当前列表中选择。'
      await router.replace({path:'/me/work',query:{ tab:selected?.state || 'todo', kind:kind.value || undefined }})
      return
    }
    const known = new Set(more ? items.value.map(item => item.id) : [])
    items.value = more ? [...items.value, ...data.items.filter(item => !known.has(item.id))] : data.items
    projectCodes.value = data.projectCodes || []
    unreadVersion.value = data.unreadVersion || undefined
    next.value = data.nextCursor
    if (data.unavailable.length) warning.value = '部分来源暂不可用，当前只显示已核对的工作。'
  } catch {
    if (!signal.aborted) {
      if (!more) items.value = []
      warning.value = '暂时无法加载工作，请重试。'
    }
  } finally {
    if (!signal.aborted) busy.value = false
  }
}
watch([tab,all,q,project,kind,() => route.fullPath,() => work.version,() => work.actor], (v,old,cleanup) => {
  request?.abort()
  const changed = old && v.slice(0,6).some((value,i) => value !== old[i])
  if (old?.[7] !== work.actor) { projectCodes.value = []; manage.value = false }
  if (changed || !work.actor || old?.[7] !== work.actor) { items.value = []; next.value = null; unreadVersion.value = undefined }
  if (!work.actor) return
  busy.value = true
  const timer = window.setTimeout(() => void load(), q.value && changed ? 250 : 0)
  cleanup(() => clearTimeout(timer))
}, { immediate: true })
onBeforeUnmount(() => request?.abort())
const unread = computed(() => items.value.filter(item => item.report && !item.read))
async function readPage() {
  reading.value = true
  try { await work.markRead(unread.value.slice(0,300), unreadVersion.value) }
  catch { warning.value = '部分汇报已变化，请刷新后重试。' }
  finally { reading.value = false }
}
function changeTab(value: WorkTab) {
  tab.value = value
  all.value = false
  void router.replace({ path: '/me/work', query: { tab:value, kind:kind.value || undefined, projectCode:project.value || undefined, q:q.value || undefined } })
}
</script>
<template>
  <WorkbenchPage class="personal-work-page">
    <WorkHeader title="消息与待办" />
    <PlatformApprovalDialog v-if="singleApproval && work.actor" :key="work.actor + reviews" :id="reviews"
      @changed="work.invalidate()" @close="changeTab('todo')" />
    <CapabilityAdditionDialog v-else-if="reviews && work.actor" :references="reviews" :actor="work.actor"
      @changed="work.invalidate()" @close="changeTab('todo')" />
    <LiquidGlassCard source="wallpaper" class="work-list">
      <WorkTabs :model-value="all ? undefined : tab" @update:model-value="changeTab" />
      <div class="tools">
        <LiquidGlassInput v-model="q" placeholder="搜索标题或关键词" clearable maxlength="100" aria-label="搜索工作" />
        <LiquidGlassSelect v-model="kind" placeholder="全部来源" clearable aria-label="工作来源">
          <el-option v-for="(name,key) in kinds" :key="key" :value="key" :label="name" />
        </LiquidGlassSelect>
        <LiquidGlassSelect v-model="project" filterable clearable placeholder="全部系统" aria-label="业务系统">
          <el-option v-for="code in projectCodes" :key="code" :value="code" :label="work.systemName(code)" />
        </LiquidGlassSelect>
        <LiquidGlassButton v-if="!all && tab === 'report' && (unreadVersion || unread.length)" link :disabled="reading || busy" @click="readPage">
          {{ unreadVersion ? '全部已读' : '标记已加载的 ' + Math.min(300,unread.length) + ' 份为已读' }}
        </LiquidGlassButton>
        <LiquidGlassButton v-if="admin" link @click="manage=true">全部工作流审批</LiquidGlassButton>
        <LiquidGlassButton link :disabled="busy" @click="work.invalidate()">刷新</LiquidGlassButton>
      </div>
      <p v-if="warning" role="alert">{{ warning }} <LiquidGlassButton link @click="load()">重试</LiquidGlassButton></p>
      <p v-if="all">正在查看所有分类的搜索结果</p>
      <WorkRows :items="items" :tab="all ? undefined : tab" />
      <p v-if="!items.length && !warning" class="empty">{{ busy ? '正在加载…' : q || kind || project ? '没有符合条件的工作' : '暂无' + labels[tab] }}</p>
      <LiquidGlassButton v-if="next" :disabled="busy" @click="load(true)">加载更多</LiquidGlassButton>
    </LiquidGlassCard>
    <WorkflowApprovalDialog v-if="manage && admin" @changed="work.invalidate()" @close="manage=false" />
  </WorkbenchPage>
</template>
<style scoped>
.work-list { padding:12px clamp(15px,2vw,32px) 20px; }
.tools { display:flex; align-items:center; flex-wrap:wrap; gap:12px; margin:16px 0; }
.tools > :nth-child(-n+3) { min-width:120px; flex:1; max-width:220px; }
.tools > :first-child { max-width:340px; flex:1.7; }
p { color:var(--text-muted); font-size:14px; }
.empty { text-align:center; padding:64px 0; }
p[role="alert"] { color:var(--status-danger); }
</style>
