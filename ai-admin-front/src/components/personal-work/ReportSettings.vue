<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Check } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { getReportSettings, saveReportSettings, type ReportSettings } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'

const work = usePersonalWork()
const form = ref<ReportSettings>()
const available = ref<string[]>([])
const partial = ref(false)
const busy = ref(false)
const error = ref('')
const stale = ref(false)
const controller = new AbortController()
const { signal } = controller
const modes = [
  { key:'milestones', title:'关键阶段', hint:'收到阶段进展和最终结果' },
  { key:'completed', title:'仅结束时', hint:'工作结束后再提醒' },
  { key:'daily', title:'每日汇总', hint:'每天首次打开时回看昨日未读汇报' },
] as const
const codes = computed(() => [...new Set([...available.value, ...work.systems.map(s => s.code), ...form.value?.projects || []])])
const invalid = computed(() => form.value?.projects.some(code => !/^[a-z0-9][a-z0-9_-]{0,95}$/.test(code)))

async function load() {
  error.value = ''
  form.value = undefined
  stale.value = false
  try {
    const { data } = await getReportSettings(signal)
    if (signal.aborted) return
    form.value = data.settings
    available.value = data.availableProjects
    partial.value = !!data.unavailable.length
  } catch {
    if (!signal.aborted) error.value = '暂时无法读取汇报设置。'
  }
}
async function save() {
  if (!form.value || invalid.value || busy.value || stale.value) return
  busy.value = true
  error.value = ''
  try {
    await saveReportSettings(form.value, signal)
    if (signal.aborted) return
    ElMessage.success('汇报设置已保存')
    work.settings = false
    void work.invalidate()
  } catch (e) {
    if (signal.aborted) return
    stale.value = (e as {response?:{status?:number}}).response?.status === 409
    error.value = stale.value ? '设置已在其他窗口更新，请重新加载后再调整。' : '未能确认设置已保存，请重新加载后核对。'
  } finally {
    busy.value = false
  }
}
void load()
onBeforeUnmount(() => controller.abort())
</script>
<template>
  <AppDialog :model-value="true" title="汇报设置" width="min(620px, 94vw)" :close-on-click-modal="false"
    :show-close="!busy" :close-on-press-escape="!busy" @update:model-value="work.settings=false">
    <div v-if="form" class="report-options">
      <p>只调整当前账号的站内提醒。待办角标、工作记录和未读状态始终保留。</p>
      <fieldset :disabled="busy">
        <legend>普通汇报</legend>
        <div class="modes">
          <label v-for="mode in modes" :key="mode.key" :class="{ chosen:form.mode===mode.key }">
            <input v-model="form.mode" type="radio" name="mode" :value="mode.key" />
            <b>{{ mode.title }}<Check v-if="form.mode===mode.key" /></b>
            <small>{{ mode.hint }}</small>
          </label>
        </div>
      </fieldset>
      <div class="projects">
        <b>关注项目</b>
        <LiquidGlassSelect v-model="form.projects" multiple filterable allow-create default-first-option clearable
          :disabled="busy" :multiple-limit="100" collapse-tags :max-collapse-tags="3" collapse-tags-tooltip
          placeholder="全部项目，可选择或输入项目编码" aria-label="关注项目">
          <el-option v-for="code in codes" :key="code" :value="code" :label="work.systemName(code)" />
        </LiquidGlassSelect>
        <small v-if="invalid" role="alert">项目编码需以小写字母或数字开头，可含短横线和下划线，最多 96 个字符。</small>
        <small v-else>留空接收全部提醒。指定项目后，异常提醒也仅限所选项目。{{ partial ? '部分来源暂不可用。' : '' }}</small>
      </div>
      <div class="option">
        <div><b>普通消息免打扰</b><small>暂停普通汇报的弹窗、提示点和每日汇总。</small></div>
        <el-switch v-model="form.quiet" aria-label="普通消息免打扰" :disabled="busy" />
      </div>
      <div class="option">
        <div><b>异常优先提醒</b><small>页面打开时尽快提醒失败或中断，不受免打扰影响。</small></div>
        <el-switch v-model="form.immediateExceptions" aria-label="异常优先提醒" :disabled="busy" />
      </div>
    </div>
    <p v-else-if="!error" role="status">正在读取汇报设置…</p>
    <p v-if="error" role="alert">{{ error }} <LiquidGlassButton link @click="load">重新加载</LiquidGlassButton></p>
    <template #footer>
      <LiquidGlassButton :disabled="busy" @click="work.settings=false">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="busy" :disabled="!form || invalid || stale" @click="save">保存设置</LiquidGlassButton>
    </template>
  </AppDialog>
</template>
<style scoped>
.report-options { display:grid; gap:20px; color:var(--text-primary); font-size:14px; }
p,small { margin:0; color:var(--text-secondary); line-height:1.6; }
small { display:block; margin-top:5px; font-size:12px; }
[role=alert] { color:var(--status-danger); margin-top:10px; }
fieldset,legend { border:0; padding:0; margin:0; min-width:0; }
legend,b { font-weight:600; }
.modes { display:grid; grid-template-columns:repeat(3,1fr); gap:9px; margin-top:10px; }
label { cursor:pointer; border:1px solid var(--border-divider); background:var(--surface-glass-inset); border-radius:var(--radius-lg); padding:13px; position:relative; }
label:focus-within { outline:2px solid var(--brand-primary); outline-offset:2px; }
input { position:absolute; inset:0; width:100%; height:100%; opacity:0; cursor:pointer; margin:0; }
.chosen { color:var(--brand-on-surface); background:var(--surface-glass-selected); border-color:var(--brand-primary); }
label b,.option { display:flex; align-items:center; justify-content:space-between; gap:8px; }
svg { width:16px; }
.projects { min-width:0; }
.projects b { display:block; margin-bottom:9px; }
.option { border-top:1px solid var(--border-divider); padding-top:15px; }
@media(max-width:540px) {
  .modes { grid-template-columns:1fr; }
  label { padding:9px 13px; }
  .report-options { gap:14px; }
}
</style>
