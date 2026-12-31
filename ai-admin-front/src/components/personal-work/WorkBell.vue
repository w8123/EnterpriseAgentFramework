<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Bell, Close, Right } from '@element-plus/icons-vue'
import { useRoute } from 'vue-router'
import type { WorkTab } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'
import { footerPopoverOptions } from '@/components/common/useSidebarFooterPopover'
import { labels, workRoute } from './labels'
import WorkRows from './WorkRows.vue'
import WorkTabs from './WorkTabs.vue'
defineProps<{ collapsed?: boolean; mobile?: boolean }>()
const route = useRoute()
const work = usePersonalWork()
const show = ref(false)
const trigger = ref<HTMLButtonElement>()
const closeButton = ref<HTMLButtonElement>()
function dismiss() {
  show.value = false
  void nextTick(() => trigger.value?.focus())
}
function focusPanel() {
  if (show.value) closeButton.value?.focus({ preventScroll: true })
}
const tab = ref<WorkTab>('todo')
const count = computed(() => work.summary?.counts.todo || 0)
const notify = computed(() => {
  const signals = work.summary?.signals
  return signals && (signals.count || signals.dailyCount)
})
const rows = computed(() => work.summary?.preview[tab.value] || [])
watch(() => route.fullPath, () => { show.value=false })
function opened() {
  tab.value = count.value || !work.summary?.counts.unread ? 'todo' : 'report'
  void work.refresh()
}
</script>
<template>
  <el-popover v-model:visible="show" trigger="click" :placement="mobile ? 'bottom-end' : 'right-end'" :offset="mobile ? 10 : 28"
    :popper-options="footerPopoverOptions"
    width="min(410px, calc(100vw - 24px))" popper-class="work-popover" :persistent="false" @show="opened" @after-enter="focusPanel">
    <template #reference>
      <button type="button" ref="trigger" class="work-bell" aria-haspopup="dialog" :class="{ mini: mobile || collapsed, selected: show || route.path === '/me/work' }"
          :aria-expanded="show" :aria-label="`消息与待办，${count} 条待处理，${work.summary?.counts.unread || 0} 份未读汇报`">
        <Bell /><span v-if="!collapsed && !mobile">消息与待办</span>
        <b v-if="count">{{ count > 99 ? '99+' : count }}</b>
        <i v-else-if="notify || work.warning" />
      </button>
    </template>
    <section class="quick app-frosted-overlay" role="dialog" aria-label="消息与待办" @keydown.esc.stop.prevent="dismiss">
      <header>消息与待办<button type="button" class="brief-link" @click="show=false;work.showBrief()">今日简报</button><button type="button" ref="closeButton" aria-label="关闭消息与待办" @click="dismiss"><Close /></button></header>
      <WorkTabs v-model="tab" compact />
      <p v-if="work.warning" role="status">{{ work.warning }}<button type="button" @click="work.refresh()">重试</button></p>
      <WorkRows compact :items="rows" :tab="tab" @select="show=false" />
      <p v-if="!rows.length && !work.warning">{{ work.loading ? '正在加载…' : '暂无' + labels[tab] }}</p>
      <RouterLink :to="workRoute(tab)" @click="show=false">查看全部消息与待办 <Right /></RouterLink>
    </section>
  </el-popover>
</template>
<style scoped>
:global(.el-popper.work-popover.el-popover) { padding:0; border:none; border-radius:var(--radius-xl); background:transparent; }
:global(.work-popover .el-popper__arrow) { display:none; }
.work-bell, .quick button { background:none; border:none; color:inherit; cursor:pointer; font:inherit; }
.work-bell { position:relative; min-height:42px; width:100%; display:flex; align-items:center; gap:12px; padding:0 12px; border-radius:var(--radius-lg); color:var(--text-primary); font-size:14px; font-weight:600; }
.work-bell:hover,.work-bell.selected { background:var(--surface-glass-selected); box-shadow:var(--glass-rim-double); }
.work-bell.mini { width:38px; min-height:36px; justify-content:center; padding:0; }
svg { width:18px; flex:none; }
b,i { margin-left:auto; display:grid; place-items:center; min-width:20px; padding:0 4px; height:20px; font-size:11px; color:var(--text-on-brand); background:var(--status-danger); border-radius:99px; }
i { width:8px; min-width:8px; height:8px; background:var(--brand-primary); }
.mini b,.mini i { position:absolute; right:-2px; top:0; }
.quick { padding:20px 21px 0; max-height:min(70dvh,580px); overflow:auto; color:var(--text-primary); border-radius:var(--radius-xl); }
header { display:flex; justify-content:space-between; align-items:center; font-weight:650; font-size:16px; margin-bottom:5px; }
.quick button { color:var(--text-muted); }
.quick .brief-link { color:var(--brand-on-surface); margin-left:auto; font-size:13px; margin-right:12px; }
.quick a { display:flex; justify-content:center; gap:6px; font-size:13px; font-weight:600; color:var(--brand-on-surface); border-top:1px solid var(--border-divider); padding:16px 0; text-decoration:none; }
.quick p { font-size:13px; color:var(--text-secondary); padding:16px 0; }
.work-bell:focus-visible, .quick :is(button,a):focus-visible { outline:2px solid var(--border-focus); outline-offset:2px; }
</style>
