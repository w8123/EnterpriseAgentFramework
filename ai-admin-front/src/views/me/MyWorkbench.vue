<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowRight, Calendar, ChatDotRound, Checked, DataAnalysis, DocumentChecked, MagicStick, Right, Aim } from '@element-plus/icons-vue'
import { platformSessionUser } from '@/auth/platformSession'
import { listPersonalConversations, type PersonalConversation } from '@/api/personalConversations'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { LiquidGlassCard, LiquidGlassButton } from '@/components/common/liquid-glass'
import WorkHeader from '@/components/personal-work/WorkHeader.vue'
import WorkRows from '@/components/personal-work/WorkRows.vue'
import ChatRows from '@/components/personal-work/ChatRows.vue'
import { labels, workRoute } from '@/components/personal-work/labels'
import { usePersonalWork } from '@/store/personalWork'
import SystemManager from './components/SystemManager.vue'
import { useMyWorkbench } from './useMyWorkbench'

const work = usePersonalWork()
const workspace = useMyWorkbench(false)
const { loading, loadError, connectionNotice, load, connections } = workspace
const displayName = computed(() => platformSessionUser.value?.displayName || platformSessionUser.value?.username)
const now = ref(new Date())
const clock = window.setInterval(() => { now.value = new Date() },60000)
onBeforeUnmount(() => clearInterval(clock))
const greeting = computed(() => {
  const hour = now.value.getHours()
  return hour < 6 ? '夜深了' : hour < 12 ? '上午好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好'
})
const date = computed(() => now.value.toLocaleDateString('zh-CN',{ month:'long', day:'numeric', weekday:'long' }))
const panels = [
  { tab:'todo', icon:DocumentChecked, limit:3, empty:'暂无需要你处理的事项' },
  { tab:'follow', icon:Aim, limit:2, empty:'你跟进的任务会显示在这里' },
  { tab:'report', icon:MagicStick, limit:2, empty:'暂无新的阶段汇报' },
] as const
const chats = ref<PersonalConversation[]>([])
const chatBusy = ref(false)
const chatFailed = ref(false)
const retry = ref(0)
watch([loading, () => work.actor, retry], async (_,__,cleanup) => {
  chats.value = []
  chatBusy.value = false
  chatFailed.value = false
  if (loading.value || !work.actor || !connections.value.length) return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  chatBusy.value = true
  try {
    const result = await listPersonalConversations({ limit:4 },controller.signal,connections.value)
    if (!controller.signal.aborted) chats.value = result.items
  } catch { if (!controller.signal.aborted) chatFailed.value = true }
  finally { if (!controller.signal.aborted) chatBusy.value = false }
}, { immediate:true })
</script>
<template>
  <WorkbenchPage class="my-workbench">
    <WorkHeader title="我的工作台" />
    <LiquidGlassCard source="wallpaper" class="greeting">
      <div class="welcome">
        <time><Calendar />{{ date }}</time>
        <h2>{{ greeting }}<template v-if="displayName">，{{ displayName }}</template></h2>
        <p v-if="work.summary">
          <template v-if="work.summary.counts.todo">有 <RouterLink to="/me/work">{{ work.summary.counts.todo }} 件事</RouterLink> 等你处理</template><template v-else>{{ work.warning ? '当前暂无可见待办' : '待办已处理完' }}</template>，<template v-if="work.summary.counts.unread"><RouterLink to="/me/work?tab=report">{{ work.summary.counts.unread }} 份 AI 汇报</RouterLink> 待查看</template><template v-else>暂无未读汇报</template>。
          <button type="button" class="brief" @click="work.showBrief()">查看今日简报 <Right /></button>
        </p>
        <p v-else>{{ work.failed ? '暂时无法核对工作进展' : '正在汇总你的工作…' }}</p>
      </div>
      <div class="cosmos" aria-hidden="true">
        <svg viewBox="0 0 510 170" preserveAspectRatio="none">
          <defs><linearGradient id="beam"><stop stop-color="currentColor" stop-opacity="0"/><stop offset=".32" stop-color="white"/><stop offset=".63" stop-color="currentColor"/><stop offset="1" stop-color="white"/></linearGradient></defs>
          <path d="M-50 132C210 175 240-3 535 42M-60 32C145 0 268 185 550 134" stroke="url(#beam)" stroke-width="2" fill="none" opacity=".55"/>
          <path d="M-20 144C230 155 270-8 505 34M-10 27C159 16 294 195 550 139" stroke="currentColor" opacity=".45" stroke-dasharray="3 5" fill="none"/>
          <ellipse transform="rotate(-13 286 83)" cx="286" cy="83" rx="159" ry="58" stroke="white" stroke-width="1.2" fill="none"/>
        </svg>
        <i></i><b><ChatDotRound /></b><b><DocumentChecked /></b><b><DataAnalysis /></b>
      </div>
    </LiquidGlassCard>
    <div v-if="work.warning" role="status">{{ work.warning }}<LiquidGlassButton link @click="work.refresh()">重试</LiquidGlassButton></div>
    <div v-if="loadError || connectionNotice" role="status">{{ loadError || connectionNotice }}<LiquidGlassButton link @click="load">重新检查</LiquidGlassButton></div>
    <div class="overview">
      <LiquidGlassCard v-for="panel in panels" :key="panel.tab" source="wallpaper" class="panel">
        <header>
          <component :is="panel.icon" /><h2>{{ labels[panel.tab] }}</h2>
          <span v-if="work.summary">{{ work.summary.counts[panel.tab === 'report' ? 'unread' : panel.tab] }}</span>
          <RouterLink :to="workRoute(panel.tab)" :aria-label="'查看全部' + labels[panel.tab]">查看全部 <ArrowRight /></RouterLink>
        </header>
        <WorkRows v-if="work.summary?.preview[panel.tab]?.length" :items="work.summary.preview[panel.tab].slice(0,panel.limit)" :tab="panel.tab" />
        <p v-else class="empty"><Checked v-if="panel.tab==='todo' && !work.warning && work.summary" />{{ work.warning ? '暂无可核对的事项' : !work.summary ? '加载中…' : panel.empty }}</p>
      </LiquidGlassCard>
      <LiquidGlassCard source="wallpaper" class="panel">
        <header><ChatDotRound /><h2>最近对话</h2><RouterLink to="/me/conversations" aria-label="查看全部对话">查看全部 <ArrowRight /></RouterLink></header>
        <ChatRows v-if="chats.length" :items="chats" />
        <p v-else-if="loading || chatBusy" class="empty">正在核对业务身份…</p>
        <p v-else-if="chatFailed" class="empty">对话暂不可用 <LiquidGlassButton link @click="retry++">重试</LiquidGlassButton></p>
        <p v-else-if="!connections.length" class="empty">尚未连接业务系统 <RouterLink to="/me?connectHelp=1">连接系统</RouterLink></p>
        <p v-else class="empty">暂无可查看的对话 <RouterLink to="/me/conversations?new=1">发起对话</RouterLink></p>
      </LiquidGlassCard>
    </div>
    <nav class="shortcuts" aria-label="工作台快捷入口">
      <RouterLink to="/me/apps">我的应用</RouterLink>
      <RouterLink to="/me?systems=1">我的业务系统</RouterLink>
      <RouterLink to="/me?connectHelp=1">连接系统</RouterLink>
      <RouterLink v-if="platformSessionUser?.permissions?.length" to="/me/ai-connections">平台 AI 接入</RouterLink>
      <RouterLink to="/me/documents">文档工作台</RouterLink>
      <RouterLink to="/me/memories">我的记忆</RouterLink>
    </nav>
    <SystemManager :workspace="workspace" />
  </WorkbenchPage>
</template>
<style scoped lang="scss" src="./myWorkbench.scss"></style>
