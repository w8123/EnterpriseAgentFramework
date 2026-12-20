<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { listPlugins, loadContribution, type Extension, type ExtensionKind, type Installation } from '@/api/plugins'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformGlobalPermissionGrant, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_ADMIN } from '@/auth/platformAccess'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { contributionFile, labels, pluginCodeConfig, pluginError } from './extensions'
import type { CodeNodeConfig } from '@/types/studio'

const props = defineProps<{ kinds: ExtensionKind[]; scope?: string | number | null; insertNode?: boolean }>()
const emit = defineEmits<{ select: [file: File, item: Installation, extension: Extension]
  node: [preset: { title: string; codeConfig: CodeNodeConfig }] }>()
const permitted = computed(() => [PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_ADMIN].some(permission =>
  hasPlatformGlobalPermissionGrant(platformSessionUser.value?.permissionGrants, permission)))
const visible = ref(false)
const busy = ref(false)
const error = ref('')
const options = ref<{ item: Installation; extension: Extension }[]>([])
let generation = 0

function close() {
  generation++
  visible.value = false
  options.value = []
  busy.value = false
}
watch([platformSessionId, () => props.scope, permitted], close, { flush: 'sync' })
onBeforeUnmount(close)

async function run(task: (key: number) => Promise<void>) {
  if (busy.value || !permitted.value) return
  const key = ++generation
  busy.value = true
  error.value = ''
  try { await task(key) }
  catch (e) {
    if (generation === key) error.value = pluginError(e)
  } finally { if (generation === key) busy.value = false }
}

function open() {
  visible.value = true
  options.value = []
  void run(async key => {
    const { data } = await listPlugins()
    if (key === generation) options.value = data.items.filter(item => item.enabled).flatMap(item =>
      item.manifest.extensions.filter(ext => props.kinds.includes(ext.kind)).map(extension => ({ item, extension })))
  })
}

function select(item: Installation, extension: Extension) {
  void run(async key => {
    const { data } = await loadContribution(item, extension.id)
    if (data.extension.kind !== extension.kind || data.extension.id !== extension.id) throw new Error('插件内容已变化')
    if (props.insertNode) {
      if (key !== generation) return
      const codeConfig = pluginCodeConfig(data)
      close()
      emit('node', { title: extension.title, codeConfig })
      return
    }
    const file = await contributionFile(data)
    if (key !== generation) return
    close()
    emit('select', file, item, extension)
  })
}
</script>

<template>
  <LiquidGlassButton v-if="permitted" @click="open">从插件选择</LiquidGlassButton>
  <AppDialog v-if="visible" :model-value="visible" title="从已启用的插件选择" width="min(540px, 94vw)"
    :description="insertNode ? '添加一个独立的 JavaScript 代码节点。保存前请检查代码和参数映射。' : '选择后进入原有导入流程。核对项目和内容后再保存。'"
    @update:model-value="close">
    <div v-loading="busy" class="options">
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-else-if="!options.length && !busy">没有匹配的扩展项，请联系管理员在插件中心安装并启用。</p>
      <button v-for="{ item, extension } of options" :key="item.revision + extension.id" :disabled="busy"
        type="button" @click="select(item, extension)">
        <strong>{{ extension.title }}</strong>
        <small>{{ labels[extension.kind] }} · {{ item.manifest.id }} @ {{ item.manifest.version }}{{ extension.scripts ? ' · 含代码，请检查后再使用' : '' }}</small>
      </button>
    </div>
    <template #footer><LiquidGlassButton @click="open" :disabled="busy">刷新</LiquidGlassButton></template>
  </AppDialog>
</template>

<style scoped>
.options { min-height: 72px; max-height: 55vh; overflow-y: auto; }
.options button { display: grid; width: 100%; text-align: left; border: none; border-bottom: 1px solid var(--border-divider);
  padding: 14px; gap: 6px; color: var(--text-primary); background: transparent; cursor: pointer; overflow-wrap: anywhere; }
.options button:hover { background: var(--surface-hover); }
small { color: var(--text-secondary); }
[role=alert] { color: var(--status-danger); }
</style>
