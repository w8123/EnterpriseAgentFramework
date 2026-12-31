<template>
  <details class="memory-controls" :open="open" @toggle="onToggle">
    <summary>{{ en ? 'Memory controls' : '使用设置与查询默认值' }}
      <strong v-if="queue.length">{{ queue.length }} {{ en ? 'pending' : '条待确认' }}</strong>
    </summary>
    <div class="memory-controls__content">
      <div class="memory-controls__header">
        <span v-if="prefs">{{ prefs.account }} · {{ domain(prefs.domain) }}</span>
        <button type="button" :disabled="busy" @click="refresh">{{ en ? 'Refresh' : '刷新' }}</button>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="notice" role="status">{{ notice }}</p>
      <template v-if="prefs">
        <article v-for="pending in queue" :key="pending.id">
          <b>{{ actionLabel(pending.change.operation) }} · {{ pending.change.agentId || (en ? 'Assistant' : '助手') }}</b>
          <p v-if="pending.change.groupName">{{ en ? 'Group' : '分组' }} · {{ pending.change.groupName }}</p>
          <p v-if="pending.change.previous">{{ en ? 'Before' : '原记录' }} · {{ scope(pending.change.previousProject) }} · {{ pending.change.previous }}</p>
          <p v-if="pending.change.operation !== 'FORGET'">{{ scope(pending.change.project) }} · {{ useLabel(pending.change.kind) }}
            <span v-if="pending.change.title"> · {{ pending.change.title }}</span>
          </p>
          <p v-if="pending.change.content">{{ pending.change.content }}</p>
          <p v-if="pending.change.tags?.length">{{ pending.change.tags.join(' · ') }}</p>
          <small>{{ en ? 'Expires' : '有效至' }} {{ expiry(pending.expiresAt) }}</small>
          <div class="memory-controls__row">
            <button type="button" :disabled="busy || !!proposalError(pending.change.operation)" :title="proposalError(pending.change.operation)" @click="decide(pending.id, true)">{{ en ? 'Confirm' : '确认' }}{{ actionLabel(pending.change.operation) }}</button>
            <button type="button" :disabled="busy" @click="decide(pending.id, false)">{{ en ? 'Reject' : '拒绝' }}</button>
          </div>
        </article>
        <p>{{ en ? 'Applies to this account within assistant permissions. Turning off access leaves saved entries intact.' : '仅对当前账号生效，仍受助手权限限制。关闭开关会取消待确认变更，已保存的记忆继续保留。' }}</p>
        <div class="memory-controls__row">
          <label v-for="setting in toggles" :key="setting.key">
            <input type="checkbox" :checked="prefs.settings[setting.key]" :disabled="busy"
                   @change="toggleSetting(setting.key, $event)" />{{ setting.label }}
          </label>
        </div>
        <p>{{ en ? 'Linked accounts can share personal entries only. Project entries stay within the selected project.' :
          '启用共享后，有效关联账号可互相查看和管理个人层记忆。项目记忆和查询默认值不随关联共享。' }}</p>
        <p v-if="prefs.sharingUnavailable" role="alert">{{ en ? 'Linked accounts are unavailable.' : '关联账号暂时无法核对。' }}</p>
        <div v-else-if="prefs.sharedSystems?.length">
          <b>{{ en ? 'Accounts sharing personal entries with you' : '与我双向共享个人记忆的账号' }}</b>
          <p v-for="system in prefs.sharedSystems" :key="system.linkId">
            {{ system.projectCode }} · {{ system.accountHint }} ·
            {{ [system.explicit && (en ? 'Verified link' : '账号关联'), system.directory && (en ? 'Directory' : '企业人员目录')].filter(Boolean).join(' + ') }}
          </p>
        </div>
      </template>
      <template v-if="options.length || items.length">
        <h4>{{ en ? 'My query defaults' : '我的查询默认值' }}</h4>
        <p>{{ en ? 'Only for optional inputs of approved queries. Your current choice takes priority.' : '仅适用于已允许的只读查询。你本次明确选择的条件优先。' }}</p>
        <article v-for="item in items" :key="item.id">
          <small>{{ identify(item) }}</small>
          <p><b>{{ item.label }}</b><template v-if="!expired(item)"> · {{ item.value }}</template> · {{ state(item) }}</p>
          <span v-if="item.expiresAt && !expired(item)">{{ en ? 'Until' : '有效至' }} {{ item.expiresAt }}</span>
          <div class="memory-controls__row">
            <button v-if="match(item)" type="button" :disabled="busy" @click="edit(item)">
              {{ expired(item) ? (en ? 'Choose again' : '重新选择') : (en ? 'Edit' : '修改') }}
            </button>
            <button type="button" :disabled="busy" @click="removeId = item.id">{{ en ? 'Remove' : '清除' }}</button>
            <template v-if="removeId === item.id">
              <button type="button" :disabled="busy" @click="remove(item)">{{ en ? 'Confirm removal' : '确认清除这项默认值' }}</button>
              <button type="button" @click="removeId = undefined">{{ en ? 'Cancel' : '取消' }}</button>
            </template>
          </div>
        </article>
        <form v-if="options.length" @submit.prevent="save">
          <label>{{ en ? 'Query input' : '查询条件' }}
            <select v-model="binding" :disabled="busy" @change="pick">
              <option value="">{{ en ? 'Select a query input' : '选择要设置的查询条件' }}</option>
              <option v-for="o in options" :key="o.bindingHash" :value="o.bindingHash">{{ o.label }} · {{ identify(o) }}</option>
            </select>
          </label>
          <template v-if="selected">
            <label>{{ en ? 'Default' : '默认值' }}
              <select v-model="value" :disabled="busy">
                <option :value="undefined" disabled>{{ en ? 'Select a default' : '请选择默认值' }}</option>
                <option v-for="v in selected.values" :key="typeof v + String(v)" :value="v">{{ v }}</option>
              </select>
            </label>
            <label>{{ en ? 'Expiration (optional)' : '有效至（可选）' }} <input v-model="until" type="datetime-local" /></label>
            <label><input v-model="enabled" type="checkbox" />{{ en ? 'Enabled' : '启用' }}</label>
            <button type="submit" :disabled="busy || value === undefined">{{ en ? 'Save default' : '确认并保存默认值' }}</button>
          </template>
        </form>
      </template>
    </div>
  </details>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { MemoryControlsApi, MemorySettings } from '@/types/memory'
import { proposalTime, useMemoryControls } from './useMemoryControls'

const props = defineProps<{ api: MemoryControlsApi; locale?: string }>()
const emit = defineEmits<{ changed: []; count: [value: number] }>()
const en = computed(() => props.locale === 'en-US')
const open = ref(false)
const {
  prefs, items, options, pending: queue, busy, notice, error, binding, selected, removeId, value, enabled, until,
  pick, edit, state, identify, expired, match, scope, domain, actionLabel, useLabel, refresh, configure, proposalError, decide, save, remove,
} = useMemoryControls(props, emit)
const toggles = computed(() => [
  { key: 'readEnabled', label: en.value ? 'Use saved memories' : '读取记忆' },
  { key: 'writeEnabled', label: en.value ? 'Save on request' : '按要求从对话保存' },
  { key: 'sharingEnabled', label: en.value ? 'Share with linked accounts' : '与关联账号共享' },
] as const)
function onToggle(e: Event) { open.value = (e.target as HTMLDetailsElement).open }
function expiry(value: string) { return new Date(proposalTime(value)).toLocaleString() }
function toggleSetting(key: keyof MemorySettings, event: Event) {
  if (!prefs.value) return
  const input = event.target as HTMLInputElement
  const data = { ...prefs.value.settings, [key]: input.checked }
  input.checked = prefs.value.settings[key]
  void configure(data)
}
watch(queue, items => { if (items.length) open.value = true })
defineExpose({ refresh })
</script>

<style scoped>
.memory-controls { font-size: 13px; line-height: 1.6; color: inherit; min-width: 0; overflow-wrap: anywhere; }
.memory-controls summary { cursor: pointer; padding: 6px 0; font-weight: 600; }
.memory-controls summary strong { margin-inline-start: 12px; color: var(--el-color-primary, currentColor); }
.memory-controls__content { display: grid; gap: 10px; overflow: auto; padding: 4px 8px 12px 2px; }
.memory-controls__content > * { min-width: 0; }
.memory-controls__content { max-height: min(46vh, 410px); }
.memory-controls p, .memory-controls h4 { margin: 0; }
.memory-controls small { opacity: .82; }
.memory-controls [role=alert] { color: var(--el-color-danger, currentColor); }
.memory-controls__header, .memory-controls__row, .memory-controls form { display: flex; gap: 8px 16px; flex-wrap: wrap; align-items: center; }
.memory-controls__header { justify-content: space-between; }
.memory-controls label { display: flex; align-items: center; gap: 5px; max-width: 100%; }
.memory-controls button, .memory-controls select, .memory-controls input[type=datetime-local] {
  min-width: 0; max-width: 100%; border: 1px solid currentColor; border-radius: 6px; padding: 4px 8px; font: inherit; color: inherit; background: transparent;
}
.memory-controls option { background: Canvas; color: CanvasText; }
.memory-controls button { cursor: pointer; }
.memory-controls button:disabled { opacity: .5; cursor: default; }
.memory-controls article { border-inline-start: 2px solid var(--el-color-primary,currentColor); padding-inline-start: 10px; display: grid; gap: 5px; }
.memory-controls form label:first-child { width: 100%; }
</style>
