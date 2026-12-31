<script setup lang="ts">
import { ArrowRight } from '@element-plus/icons-vue'
import type { PersonalWorkItem, WorkTab } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'
import SystemIcon from './SystemIcon.vue'
import { formatTime, kinds } from './labels'
defineProps<{ items: PersonalWorkItem[]; tab?: WorkTab; compact?: boolean }>()
const emit = defineEmits<{ select: [] }>()
const work = usePersonalWork()
const actions: Record<string,string> = { onboarding:'去核对', review:'去审核', mcp:'去审核', workflow:'去审批', coding:'去处理' }
function select(item: PersonalWorkItem) {
  work.open(item)
  emit('select')
}
</script>
<template>
  <div class="work-rows" :class="[{ compact }, tab && `work-rows--${tab}`]">
    <button v-for="item in items" :key="item.id" type="button" class="work-row" @click="select(item)">
      <SystemIcon :code="item.projectCode" />
      <span class="copy">
        <strong :title="item.title">{{ item.title }}<i v-if="item.report && !item.read" aria-label="未读" /></strong>
        <span v-if="tab === 'report'" class="report-text"><b>{{ item.status }}</b><template v-if="item.description && item.description !== item.status"> · {{ item.description }}</template></span>
        <small>{{ work.systemName(item.projectCode) }} · <template v-if="item.progress && tab === 'follow'">已完成 {{ item.progress.completed }} / {{ item.progress.total }} 个模块</template><template v-else>{{ tab === 'report' ? kinds[item.kind] || item.status : item.description || item.status }}</template></small>
        <span v-if="item.progress && item.progress.total > 0 && tab !== 'report'" class="progress">
          <progress :max="item.progress.total" :value="item.progress.completed" :aria-label="item.title" />
          {{ Math.floor(100 * item.progress.completed / item.progress.total) }}%
        </span>
      </span>
      <time v-if="tab === 'report'">{{ formatTime(item.updatedAt) }}</time>
      <span v-else-if="item.state === 'todo'" class="act">{{ actions[item.kind] || '去确认' }}<ArrowRight /></span>
      <span v-else class="state" :class="{ done: item.state === 'done' }">{{ item.status }}</span>
    </button>
  </div>
</template>
<style scoped>
.work-row { display:flex; width:100%; gap:12px; align-items:center; min-height:73px; padding:12px 0; text-align:left; font:inherit; color:var(--text-primary); cursor:pointer; background:none; border:none; }
.work-row + .work-row { border-top:1px solid var(--border-divider); }
.work-row:hover strong, .work-row:focus-visible strong { color:var(--brand-on-surface); }
.copy { display:grid; gap:6px; flex:1; min-width:0; }
strong, small, .state { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; line-height:1.5; }
strong { font-size:14px; font-weight:600; }
small,time { font-size:12px; color:var(--text-muted); }
i { display:inline-block; width:7px; height:7px; background:var(--brand-primary); border-radius:50%; margin:0 6px; vertical-align:middle; }
.act,.state { flex:none; font-size:12px; font-weight:600; border-radius:999px; color:var(--brand-on-surface); }
.act { display:flex; gap:4px; align-items:center; padding:7px 11px; background:var(--surface-glass-control); border:1px solid color-mix(in srgb,var(--brand-on-surface) 18%,transparent); box-shadow:0 2px 5px var(--border-divider); }
.act svg { width:12px; }
.state { padding:3px 9px; max-width:29%; background:var(--surface-reading-current); }
.state.done { color:var(--status-success); background:var(--status-success-soft); }
.work-rows--report .work-row { min-height:105px; align-items:flex-start; padding:16px 0; }
time { line-height:1.8; }
.report-text { color:var(--text-secondary); font-size:13px; line-height:1.6; overflow:hidden; display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow-wrap:anywhere; }
.report-text b { font-weight:600; color:var(--text-primary); }
.work-rows--follow .work-row { min-height:90px; --icon-size:32px; }
.progress { display:flex; align-items:center; gap:9px; font-size:11px; color:var(--brand-on-surface); }
progress { width:0; flex:1; height:6px; background:var(--surface-reading-current); border:none; border-radius:6px; overflow:hidden; accent-color:var(--brand-primary); }
progress::-webkit-progress-bar { background:var(--surface-reading-current); }
progress::-webkit-progress-value { background:linear-gradient(100deg,var(--brand-hover),var(--brand-primary)); border-radius:6px; }
.compact .work-row { min-height:62px; --icon-size:28px; gap:9px; }
@media(max-width:540px){.work-row{gap:8px;--icon-size:30px}.act{padding:6px 9px}.act svg{display:none}}
</style>
