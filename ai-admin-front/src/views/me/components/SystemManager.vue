<script setup lang="ts">
import { computed,ref,watch } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { Right } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'
import WorkbenchSystemCard from './WorkbenchSystemCard.vue'
import type { useMyWorkbench } from '../useMyWorkbench'
const props = defineProps<{ workspace: ReturnType<typeof useMyWorkbench> }>()
const { systems, selectedCode, pinned, loading, busy, selectSystem, togglePinned } = props.workspace
const router = useRouter()
const route = useRoute()
const connectionHelp = ref(false)
const connectionTarget = ref('')
const selected = computed(() => systems.value.find(system => system.code === connectionTarget.value))
function showConnectionHelp(code = '') {
  connectionTarget.value = code
  connectionHelp.value = true
}
const allSystemsOpen = ref(false)
const systemSearch = ref('')
const filteredSystems = computed(() => systems.value.filter(system => system.name.toLocaleLowerCase('zh-CN').includes(systemSearch.value.trim().toLocaleLowerCase('zh-CN'))))
function chooseSystem(code: string) {
  if (loading.value || busy.value) return
  selectSystem(code)
  allSystemsOpen.value = false
  const connection = systems.value.find(system => system.code === code)?.connection
  if (!connection || connection.expired) showConnectionHelp(code)
  else void router.push({ path:'/me/conversations', query:{ projectCode:code,new:'1' } })
}
watch(() => route.query, query => {
  if (!query.connectHelp && !query.systems) return
  if (query.connectHelp) showConnectionHelp()
  else allSystemsOpen.value = true
  const rest = { ...query }
  delete rest.connectHelp
  delete rest.systems
  delete rest.connect
  void router.replace({ path:route.path, query:rest })
}, {immediate:true})
</script>
<template>
    <AppDialog v-model="connectionHelp" title="连接业务系统" width="min(520px, calc(100vw - 32px))">
      <p class="my-dialog-intro">在原业务系统确认你的身份后，就能回到这里对话办事。</p>
      <ol class="my-connection-steps">
        <li>在当前标签页打开{{ selected?.name || '要连接的业务系统' }}，登录你的账号。</li>
        <li>在 AI 助手面板中，选择「在我的 AI 工具中使用」，再点「在浏览器里管理」。</li>
        <li>在个人页点击「在工作台中使用」。</li>
      </ol>
      <p class="my-home-muted">要同时查看多个系统的对话，请从已有连接的工作台标签页打开下一个业务系统，重复以上步骤。业务登录过期后需要重新连接。填写页面表单等操作请回到原业务系统。</p>
      <template #footer>
        <LiquidGlassButton @click="connectionHelp = false">知道了</LiquidGlassButton>
        <a v-if="selected?.url" class="my-open-link" :href="selected.url" target="_self" rel="noreferrer">在本页打开{{ selected.name }} <Right aria-hidden="true" /></a>
      </template>
    </AppDialog>
    <AppDialog v-model="allSystemsOpen" title="全部业务系统" width="min(760px, calc(100vw - 32px))" @closed="systemSearch = ''">
      <p v-if="loading">正在核对业务系统…</p>
      <p v-else-if="!systems.length" class="my-home-muted">还没有连接业务系统。</p>
      <LiquidGlassInput v-if="systems.length" v-model="systemSearch" placeholder="搜索系统名称" aria-label="搜索业务系统" clearable />
      <div class="my-system-grid my-system-grid--all">
        <WorkbenchSystemCard v-for="system in filteredSystems" :key="system.code" :system="system" :selected="selectedCode === system.code" :pinned="pinned.includes(system.code)" :disabled="busy" @select="chooseSystem" @pin="togglePinned" />
      </div>
      <p v-if="systems.length && !filteredSystems.length" class="my-home-muted">没有找到匹配的系统，试试其他名称。</p>
      <template #footer><LiquidGlassButton @click="allSystemsOpen=false;showConnectionHelp()">连接系统</LiquidGlassButton></template>
    </AppDialog>
</template>
<style scoped lang="scss">
.my-system-grid { display: grid; grid-template-columns:repeat(auto-fit,minmax(min(148px,100%),1fr)); gap: 12px; }
.my-system-grid--all { margin-top: 16px; max-height: 52vh; overflow: auto; padding: 2px; }
.my-home-muted { margin: 8px 0; font-size: 13px; line-height: 1.8; color: var(--text-secondary); }
.my-dialog-intro { margin: 0; line-height: 1.8; color: var(--text-primary); }
.my-connection-steps { margin: 20px 0; padding-left: 20px; color: var(--text-secondary); line-height: 1.8; }
.my-connection-steps li { padding-left: 4px; margin-bottom: 10px; }
.my-open-link { display: inline-flex; align-items: center; gap: 6px; margin-left: 12px; color: var(--brand-on-surface); text-decoration: none; font-size: 14px; cursor: pointer; }
.my-open-link:hover { text-decoration: underline; }
.my-open-link:active { color: var(--text-primary); }
.my-open-link svg { width:14px; }
</style>
