<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { MagicStick, Right, Setting } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { getWorkBrief, getBriefModels, generateWorkBrief, type BriefModel, type BriefPeriod,
  type BriefSuggestion, type WorkDigest, type WorkTab } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'
import WorkRows from './WorkRows.vue'

type Group = WorkTab | 'changed' | 'exceptions'
const work = usePersonalWork()
const periods = { today:'今日', yesterday:'昨日', week:'本周' } as const
const period = ref<BriefPeriod>(work.brief?.period || 'today')
const focused = ref(!!work.brief?.focused)
const reload = ref(0)
const digest = shallowRef<WorkDigest>()
const selected = ref<Group>('todo')
const labels = { todo:'待我处理', report:'未读汇报', follow:'我在跟进', done:'已结束', changed:'有更新', exceptions:'有异常' } as const
const stats = computed(() => {
  const d = digest.value
  return { todo:d?.counts.todo, report:d?.counts.unread, follow:d?.counts.follow,
    changed:d?.changed, done:d?.finished, exceptions:d?.exceptions }
})
const headline = computed(() => {
  const d = digest.value
  if (!d) return ''
  const when = periods[period.value]
  if (!d.changed) return when + '暂无可见更新。'
  const open = d.changed - d.finished
  return `${when}有 ${d.changed} 项工作更新，${d.finished} 项已结束`
    + (open ? `，${open} 项尚未结束` : '') + '。'
})
const priority = computed(() => {
  const d = digest.value
  if (!d) return
  if (d.attention.length) return { label:'留意异常', item:d.attention[0] }
  if (period.value === 'today' && d.preview.todo.length) return { label:'等你确认', item:d.preview.todo[0] }
  if (d.preview.changed.length) return { label:'最近更新', item:d.preview.changed[0] }
  if (d.preview.todo.length) return { label:'当前待办', item:d.preview.todo[0] }
})
const groups = [['changed','done','exceptions'],['todo','report','follow']] as const
const rows = computed(() => (selected.value === 'exceptions' ? digest.value?.attention : digest.value?.preview[selected.value]) || [])
const tab = computed(() => ['exceptions','changed'].includes(selected.value) ? undefined : selected.value as WorkTab)
const failed = ref(false)
const busy = ref(false)
const choosing = ref(false)
const models = ref<BriefModel[]>([])
const modelId = ref('')
const suggestion = ref<BriefSuggestion>()
const problem = ref('')
let controller: AbortController | undefined
function close() { work.brief = undefined }
function applyDigest(next: WorkDigest) {
  digest.value = next
  // The full workbench also owns notification and pagination state. Refresh it only
  // when a complete, unfiltered digest has found a change between polls.
  const snapshot = work.summary
  if (next.focused || next.unavailable.length || !snapshot) return
  const keys = Object.keys(next.counts) as (keyof WorkDigest['counts'])[]
  if (snapshot.unavailable.length || keys.some(key => snapshot.counts[key] !== next.counts[key])) {
    void work.refresh(true)
  }
}
function resetAdvice() {
  problem.value = ''
  suggestion.value = undefined
  choosing.value = false
  busy.value = false
  modelId.value = ''
  models.value = []
}
function nextRequest() {
  controller?.abort()
  controller = new AbortController()
  return controller.signal
}
watch([period, focused, reload], async () => {
  const signal = nextRequest()
  failed.value = false
  digest.value = undefined
  resetAdvice()
  try {
    const { data } = await getWorkBrief(period.value, focused.value, signal)
    if (signal.aborted) return
    applyDigest(data)
    selected.value = data.exceptions ? 'exceptions' : period.value !== 'today' && data.changed ? 'changed'
      : data.counts.todo ? 'todo' : data.counts.unread ? 'report' : data.changed ? 'changed' : 'follow'
  } catch {
    if (!signal.aborted) failed.value = true
  }
}, { immediate: true })
onBeforeUnmount(() => controller?.abort())

async function choose() {
  resetAdvice()
  const signal = nextRequest()
  busy.value = true
  choosing.value = true
  try {
    const { data } = await getBriefModels(signal)
    if (signal.aborted) return
    models.value = data
    if (!data.length) problem.value = '当前没有可用的授权模型，仍可查看原简报。'
  } catch {
    if (!signal.aborted) problem.value = '暂时无法查询模型，请稍后重试。'
  } finally {
    if (!signal.aborted) busy.value = false
  }
}
async function generate() {
  if (!modelId.value || busy.value) return
  const signal = nextRequest()
  busy.value = true
  problem.value = ''
  try {
    const { data } = await generateWorkBrief(period.value, focused.value, modelId.value, signal)
    if (signal.aborted) return
    applyDigest(data.digest)
    suggestion.value = data.suggestion
    if (data.suggestion.generated && data.suggestion.order.length) selected.value = data.suggestion.order[0]
    else problem.value = data.suggestion.reason || '暂时无法整理，已保留原简报。'
  } catch {
    if (!signal.aborted) problem.value = '整理失败，可刷新简报后再试。'
  } finally {
    if (!signal.aborted) {
      busy.value = false
      choosing.value = false
    }
  }
}
</script>
<template>
  <AppDialog :model-value="true" :title="periods[period]+'简报'" width="min(694px, 95vw)" top="6vh" @update:model-value="close">
    <div class="digest">
      <div class="tools">
        <div class="periods" aria-label="简报时间">
          <button v-for="(label,key) in periods" :key="key" type="button" :aria-pressed="period===key" @click="period=key">{{ label }}</button>
        </div>
        <label><el-switch v-model="focused" size="small" aria-label="只看关注项目" /> 只看关注项目</label>
      </div>
      <p v-if="failed" role="alert">暂时无法获取简报。<LiquidGlassButton link @click="reload++">重试</LiquidGlassButton></p>
      <p v-else-if="!digest" role="status">正在核对各系统的工作…</p>
      <template v-else>
        <p v-if="digest.unavailable.length" role="alert">部分来源暂不可用，仅统计已核对的工作。<LiquidGlassButton link @click="reload++">刷新</LiquidGlassButton></p>
        <p class="range">{{ digest.range.from }}<template v-if="digest.range.through!==digest.range.from"> 至 {{ digest.range.through }}</template> · {{ digest.range.zone }} · {{ digest.focused ? '已关注的 ' + digest.projectCount + ' 个项目' : focused ? '尚未指定项目，展示全部' : '全部可见工作' }}</p>
        <div class="lead">
          <strong>{{ headline }}</strong>
          <button v-if="priority" type="button" @click="work.open(priority.item)">
            <span>{{ priority.label }}</span>
            <span>{{ work.systemName(priority.item.projectCode) }} · {{ priority.item.title }} · {{ priority.item.status }}</span><Right />
          </button>
        </div>
        <div class="metrics">
          <div v-for="(keys,i) in groups" :key="i" class="metric-row">
            <span>{{ i ? '当前' : periods[period] }}</span>
            <button v-for="key in keys" :key="key" type="button" :aria-pressed="selected===key" @click="selected=key">
              {{ labels[key] }} <b>{{ stats[key] }}</b>
            </button>
          </div>
        </div>
        <p>按最后更新时间统计，已结束也包含失败或取消。当前状态不受日期筛选影响。</p>
        <div v-if="choosing" class="advice">
          <p>仅发送待办、未读、跟进和已结束的数量，由所选模型建议查看顺序。不会发送标题、对话或项目名称。</p>
          <div v-if="models.length" class="tools">
            <LiquidGlassSelect v-model="modelId" :disabled="busy" placeholder="选择授权模型" aria-label="简报模型">
              <el-option v-for="model in models" :key="model.id" :label="model.name" :value="model.id" />
            </LiquidGlassSelect>
            <LiquidGlassButton :loading="busy" type="primary" :disabled="!modelId" @click="generate">开始整理</LiquidGlassButton>
          </div>
          <p v-else-if="busy">查询可用模型中…</p>
        </div>
        <div v-if="suggestion?.generated" class="advice">
          <strong>AI 建议</strong> {{ suggestion.advice }}
          <nav><button v-for="(key,index) in suggestion.order" :key="key" type="button" @click="selected=key">{{ index+1 }}. {{ labels[key] }}</button></nav>
        </div>
        <p v-if="problem" role="status">{{ problem }}</p>
        <div class="details">
          <h3>{{ tab && tab!=='done' ? '当前' : periods[period] }} · {{ labels[selected] }} <small v-if="(stats[selected] || 0)>rows.length">最近 {{ rows.length }} 项</small></h3>
          <WorkRows v-if="rows.length" compact :items="rows" :tab="tab" />
          <p v-else>此范围内暂无相关工作。</p>
        </div>
      </template>
    </div>
    <template #footer>
      <div class="tools footer">
        <LiquidGlassButton link @click="close();work.settings=true"><Setting /> 汇报设置</LiquidGlassButton>
        <LiquidGlassButton v-if="digest && !digest.unavailable.length" :disabled="busy" @click="choosing ? resetAdvice() : choose()">
          <MagicStick />{{ choosing ? '收起' : 'AI 整理' }}
        </LiquidGlassButton>
        <RouterLink :to="{path:'/me/work',query:{tab:'all'}}" @click="close">全部工作 <Right /></RouterLink>
      </div>
    </template>
  </AppDialog>
</template>
<style scoped>
.digest { display:grid; grid-template-columns:minmax(0,1fr); gap:12px; color:var(--text-primary); }
.tools,.periods,.tools label,.tools a,.metric-row,nav { display:flex; align-items:center; gap:9px; }
.tools { justify-content:space-between; font-size:13px; }
.tools label { color:var(--text-secondary); }
p,.range { margin:0; font-size:12px; color:var(--text-secondary); line-height:1.6; }
[role=alert] { color:var(--status-danger); }
button { border:0; background:none; color:inherit; font:inherit; cursor:pointer; padding:7px 12px; border-radius:var(--radius-md); }
button:hover,button[aria-pressed=true] { color:var(--brand-on-surface); background:var(--surface-glass-selected); box-shadow:var(--glass-rim-double); }
.periods { background:var(--surface-glass-inset); border-radius:var(--radius-lg); padding:3px; gap:1px; }
.lead { font-size:16px; line-height:1.5; }
.lead strong { display:block; text-wrap:balance; }
.lead button { display:flex; width:100%; margin-top:5px; padding:2px 0; text-align:left; align-items:center; gap:7px; color:var(--text-secondary); font-size:13px; }
.lead button:hover { background:none; box-shadow:none; color:var(--brand-on-surface); }
.lead span:first-child { flex:none; font-weight:600; color:var(--brand-on-surface); }
.lead span+span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.lead svg { flex:none; }
.metrics { border-radius:var(--radius-lg); background:var(--surface-glass-inset); padding:6px 12px; box-shadow:var(--glass-rim-double); }
.metric-row { padding:5px 0; font-size:13px; }
.metric-row+.metric-row { border-top:1px solid var(--border-divider); }
.metric-row span { color:var(--text-muted); margin-right:6px; }
.metric-row button { flex:1; display:flex; align-items:center; justify-content:space-between; }
b { font-size:19px; font-variant-numeric:tabular-nums; }
.advice { background:var(--surface-glass-selected); font-size:13px; color:var(--text-primary); line-height:1.7; padding:13px 16px; border-radius:var(--radius-lg); }
.advice .tools,nav { margin-top:9px; flex-wrap:wrap; }
.advice .tools>:first-child { flex:1; min-width:145px; }
nav button { padding:2px 4px; color:var(--brand-on-surface); }
h3 { font-size:15px; margin:6px 0; }
small { color:var(--text-muted); font-weight:400; margin-left:8px; }
.footer>a { margin-left:auto; color:var(--brand-on-surface); font-weight:600; text-decoration:none; }
svg { width:16px; }
@media(max-width:535px) {
  .lead { font-size:15px; }
  .metric-row button { flex-direction:column; padding:6px 0; font-size:12px; gap:4px; }
  .metric-row,.tools { gap:3px; font-size:12px; }
  .metric-row span { margin-right:0; }
  .periods button { padding:7px; }
  .tools label { gap:4px; }
}
</style>
