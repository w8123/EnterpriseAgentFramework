<template>
  <div class="studio-var-editor" :class="{ 'is-disabled': effectiveDisabled, 'is-focused': focused }">
    <div class="sve-surface">
      <div
        ref="backdropRef"
        class="sve-backdrop"
        aria-hidden="true"
      ><template v-for="(seg, idx) in highlightedSegments" :key="idx"><span
          v-if="seg.kind === 'var' || seg.kind === 'prompt'"
          class="sve-token"
          :class="{ 'is-unknown': seg.kind === 'var' && !seg.known, 'is-prompt': seg.kind === 'prompt' }"
        >{{ seg.text }}</span><template v-else>{{ seg.text }}</template></template>{{ trailingNewlineGuard }}</div>
      <textarea
        ref="textareaRef"
        class="sve-textarea"
        :value="currentValue"
        :rows="rows"
        :placeholder="placeholder"
        :aria-label="ariaLabel"
        :disabled="effectiveDisabled"
        spellcheck="false"
        @compositionstart="composing = true"
        @compositionend="handleCompositionEnd"
        @input="handleNativeInput"
        @focus="handleFocus"
        @blur="handleBlur"
        @keydown="handleKeydown"
        @click="refreshAutocomplete()"
        @scroll="syncScroll"
      />
    </div>

    <div
      v-if="autocompleteOpen && !effectiveDisabled"
      class="sve-autocomplete app-frosted-overlay"
      role="listbox"
      aria-label="变量补全候选"
      @mousedown.prevent
    >
      <div class="sve-ac-head">
        <span>选择要插入的变量</span>
        <kbd>↑↓</kbd>
        <kbd>Enter</kbd>
        <kbd>Esc</kbd>
      </div>
      <div v-if="flatAutocompleteOptions.length" class="sve-ac-list">
        <div v-for="group in groupedAutocompleteOptions" :key="group.group" class="sve-ac-group">
          <div class="sve-ac-group-title">{{ group.group }}</div>
          <button
            v-for="item in group.options"
            :key="item.value"
            type="button"
            role="option"
            class="sve-ac-item"
            :class="{ 'is-active': item.flatIndex === activeOptionIndex }"
            :aria-selected="item.flatIndex === activeOptionIndex"
            @mouseenter="activeOptionIndex = item.flatIndex"
            @mousedown.prevent="applyAutocompleteOption(item.value)"
          >
            <span class="sve-ac-item-top">
              <strong>{{ item.label }}</strong>
              <span class="sve-type-badge" :class="`is-${item.valueType || 'any'}`">
                {{ formatVariableTypeBadge(item.valueType) }}
              </span>
            </span>
            <code>{{ item.value }}</code>
          </button>
        </div>
      </div>
      <div v-else class="sve-ac-empty">没有匹配「{{ autocompleteQuery }}」的变量</div>
    </div>

    <div v-if="referencedVariables.length" class="sve-pills" aria-label="已引用变量">
      <button
        v-for="pill in referencedVariables"
        :key="pill.path"
        type="button"
        class="sve-pill"
        :class="[pill.isPrompt ? 'is-prompt' : `is-${pill.valueType}`, { 'is-unknown': !pill.known }]"
        :title="pill.isPrompt ? `${pill.label} · 点击定位` : (pill.known ? `${pill.label} (${pill.path}) · 点击定位` : `未声明变量：${pill.path}`)"
        @click="locateVariableInText(pill.rawToken)"
      >
        <span class="sve-pill-type">{{ pill.badgeLabel }}</span>
        <span class="sve-pill-name">{{ pill.shortLabel }}</span>
      </button>
    </div>

    <div class="sve-footer">
      <span class="sve-hint">
        <template v-if="!effectiveDisabled">输入 <kbd>/</kbd> 或 <kbd>{{ braceHint }}</kbd> 补全变量</template>
        <template v-else>只读</template>
      </span>
      <div class="sve-footer-right">
        <span v-if="showTokenCount" class="sve-token-meter" :title="`${currentValue.length} 字符`">
          ~{{ estimatedTokens }} tok · {{ currentValue.length }} 字
        </span>
        <button
          v-if="!effectiveDisabled"
          type="button"
          class="sve-tool-btn"
          title="插入变量"
          aria-label="快捷补全变量"
          @mousedown.prevent
          @click="openManualPicker"
        >
          <code>{x}</code>
        </button>
        <button
          v-if="!inFullscreenModal"
          type="button"
          class="sve-tool-btn"
          title="全屏编辑"
          aria-label="全屏编辑"
          @click="fullscreenOpen = true"
        >
          <el-icon><FullScreen /></el-icon>
        </button>
      </div>
    </div>

    <AppDialog
      v-if="!inFullscreenModal"
      v-model="fullscreenOpen"
      :title="fullscreenTitle"
      width="min(860px, 92vw)"
      append-to-body
    >
      <StudioVariableEditor
        :model-value="currentValue"
        :variable-options="variableOptions"
        :rows="16"
        :placeholder="placeholder"
        :aria-label="`${ariaLabel || fullscreenTitle}（全屏）`"
        :disabled="effectiveDisabled"
        :show-token-count="showTokenCount"
        :allow-prompt-references="allowPromptReferences"
        in-fullscreen-modal
        @update:model-value="handleFullscreenUpdate"
        @variable-inserted="$emit('variable-inserted', $event)"
      />
      <template #footer>
        <LiquidGlassButton type="primary" @click="fullscreenOpen = false">完成</LiquidGlassButton>
      </template>
    </AppDialog>
  </div>
</template>

<script setup lang="ts">
import { computed, inject, nextTick, ref } from 'vue'
import { formContextKey } from 'element-plus'
import { FullScreen } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { FieldType, StudioVariableOption } from '@/types/studio'
import { parsePromptReferenceExpr } from '@/utils/promptReference'
import {
  FALLBACK_STUDIO_VARIABLES,
  formatVariableTypeBadge,
  groupStudioVariableOptions,
  normalizeStudioVariableOption,
} from './variableOptions'

defineOptions({ name: 'StudioVariableEditor' })

const props = withDefaults(defineProps<{
  modelValue?: string
  variableOptions?: Array<string | StudioVariableOption>
  rows?: number
  placeholder?: string
  ariaLabel?: string
  disabled?: boolean
  fullscreenTitle?: string
  showTokenCount?: boolean
  allowPromptReferences?: boolean
  inFullscreenModal?: boolean
}>(), {
  modelValue: '',
  rows: 4,
  placeholder: '',
  ariaLabel: '',
  disabled: false,
  fullscreenTitle: '全屏编辑提示词 / 模板',
  showTokenCount: true,
  inFullscreenModal: false,
})

const emit = defineEmits<{
  'update:modelValue': [value: string]
  focus: [event: FocusEvent]
  'variable-inserted': [path: string]
}>()

const formContext = inject(formContextKey, undefined)
const effectiveDisabled = computed(() => Boolean(props.disabled || formContext?.disabled))
const currentValue = computed(() => props.modelValue ?? '')
const braceHint = '{{'

const textareaRef = ref<HTMLTextAreaElement | null>(null)
const backdropRef = ref<HTMLDivElement | null>(null)
const focused = ref(false)
const composing = ref(false)
const fullscreenOpen = ref(false)

const autocompleteOpen = ref(false)
const autocompleteQuery = ref('')
const triggerRange = ref<{ start: number; end: number } | null>(null)
const activeOptionIndex = ref(0)

defineExpose({
  textarea: textareaRef,
})

const knownOptionMap = computed(() => {
  const map = new Map<string, StudioVariableOption>()
  for (const fallback of FALLBACK_STUDIO_VARIABLES) map.set(fallback.value, fallback)
  for (const raw of props.variableOptions || []) {
    const opt = normalizeStudioVariableOption(raw)
    if (opt.value) map.set(opt.value, opt)
  }
  return map
})

const BUILTIN_ROOTS = new Set([
  'input', 'message', 'sys',
  'lastOutput', 'previousOutput', 'answer', 'lastRoute', 'lastSuccess', 'lastError', 'item', 'loop',
])

const SCOPED_DYNAMIC_ROOTS = new Set(['params', 'var', 'nodeOutput', 'env'])

function isKnownVariablePath(expr: string): boolean {
  const clean = expr.split('|')[0].trim().replace(/^\$\.?/, '')
  if (!clean) return false
  if (knownOptionMap.value.has(clean)) return true
  const root = clean.split(/[.[\]]/, 1)[0]
  if (BUILTIN_ROOTS.has(root)) return true
  for (const key of knownOptionMap.value.keys()) {
    if (clean.startsWith(`${key}.`) || clean.startsWith(`${key}[`)) return true
  }
  if (!props.variableOptions?.length && SCOPED_DYNAMIC_ROOTS.has(root)) return true
  return false
}

const templateMatches = computed(() =>
  Array.from(currentValue.value.matchAll(/\{\{\s*([^{}]+?)\s*\}\}/g), match => ({
    match,
    promptRef: props.allowPromptReferences && parsePromptReferenceExpr(match[1]),
  })),
)

const highlightedSegments = computed(() => {
  const text = currentValue.value
  const out: Array<{ kind: 'plain' | 'var' | 'prompt'; text: string; known?: boolean }> = []
  let lastIndex = 0
  for (const { match, promptRef } of templateMatches.value) {
    if (match.index > lastIndex) {
      out.push({ kind: 'plain', text: text.slice(lastIndex, match.index) })
    }
    if (promptRef) {
      out.push({
        kind: 'prompt',
        text: match[0],
        known: true,
      })
    } else {
      out.push({
        kind: 'var',
        text: match[0],
        known: isKnownVariablePath(match[1]),
      })
    }
    lastIndex = match.index + match[0].length
  }
  if (lastIndex < text.length) {
    out.push({ kind: 'plain', text: text.slice(lastIndex) })
  }
  return out
})

const trailingNewlineGuard = computed(() => (currentValue.value.endsWith('\n') ? '\n' : ''))

const referencedVariables = computed(() => {
  const seen = new Set<string>()
  const result: Array<{
    path: string
    rawToken: string
    label: string
    shortLabel: string
    badgeLabel: string
    valueType: FieldType | 'any'
    known: boolean
    isPrompt: boolean
  }> = []
  for (const { match, promptRef } of templateMatches.value) {
    if (promptRef) {
      const dedupeKey = promptRef.raw
      if (seen.has(dedupeKey)) continue
      seen.add(dedupeKey)
      const targetText = promptRef.mode === 'version'
        ? `${promptRef.promptKey}@v${promptRef.version}`
        : `${promptRef.promptKey}@production`
      const modeDesc = promptRef.mode === 'version'
        ? `固定 v${promptRef.version}`
        : (promptRef.explicitLabel ? '跟随 production' : '默认跟随 production')
      result.push({
        path: dedupeKey,
        rawToken: match[0],
        label: `提示词引用 · ${promptRef.promptKey}（${modeDesc}）`,
        shortLabel: targetText.length > 28 ? `…${targetText.slice(-26)}` : targetText,
        badgeLabel: 'Prompt',
        valueType: 'string',
        known: true,
        isPrompt: true,
      })
      continue
    }
    const rawPath = match[1].split('|')[0].trim().replace(/^\$\.?/, '')
    if (!rawPath || seen.has(rawPath)) continue
    seen.add(rawPath)
    const knownOpt = knownOptionMap.value.get(rawPath)
    const opt = knownOpt || normalizeStudioVariableOption(rawPath)
    const valueType = opt.valueType || 'any'
    result.push({
      path: rawPath,
      rawToken: match[0],
      label: opt.label,
      shortLabel: rawPath.length > 26 ? `…${rawPath.slice(-24)}` : rawPath,
      badgeLabel: formatVariableTypeBadge(valueType),
      valueType,
      known: isKnownVariablePath(rawPath),
      isPrompt: false,
    })
  }
  return result
})

const estimatedTokens = computed(() => {
  const text = currentValue.value
  if (!text) return 0
  let cjk = 0
  let other = 0
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i)
    if (code >= 0x4e00 && code <= 0x9fff) cjk += 1
    else other += 1
  }
  return Math.max(1, Math.ceil(cjk * 1.4 + other / 4))
})

const groupedAutocompleteOptions = computed(() => {
  const groups = groupStudioVariableOptions(props.variableOptions, autocompleteQuery.value)
  let flatIndex = 0
  return groups.map((group) => ({
    group: group.group,
    options: group.options.map((opt) => ({
      ...opt,
      flatIndex: flatIndex++,
    })),
  }))
})

const flatAutocompleteOptions = computed(() =>
  groupedAutocompleteOptions.value.flatMap((group) => group.options),
)

function detectTrigger(text: string, caret: number): { start: number; end: number; query: string } | null {
  const before = text.slice(0, caret)
  const braceMatch = before.match(/\{\{\s*([A-Za-z0-9_.\u4e00-\u9fa5-]*)$/)
  if (braceMatch) {
    return {
      start: caret - braceMatch[0].length,
      end: caret,
      query: braceMatch[1] || '',
    }
  }
  const slashMatch = before.match(/(?:^|[\s\n(（[【,:：=])\/([A-Za-z0-9_.\u4e00-\u9fa5-]*)$/)
  if (slashMatch) {
    const tokenLen = (slashMatch[1]?.length || 0) + 1
    return {
      start: caret - tokenLen,
      end: caret,
      query: slashMatch[1] || '',
    }
  }
  return null
}

function refreshAutocomplete(overrideText?: string) {
  if (effectiveDisabled.value || composing.value) return
  const el = textareaRef.value
  if (!el) return
  const text = overrideText ?? el.value ?? currentValue.value
  const caret = el.selectionStart ?? text.length
  const found = detectTrigger(text, caret)
  if (!found) {
    autocompleteOpen.value = false
    triggerRange.value = null
    return
  }
  autocompleteQuery.value = found.query
  triggerRange.value = { start: found.start, end: found.end }
  activeOptionIndex.value = 0
  autocompleteOpen.value = true
}

function handleNativeInput(event: Event) {
  if (effectiveDisabled.value || composing.value) return
  const value = (event.target as HTMLTextAreaElement).value
  emit('update:modelValue', value)
  refreshAutocomplete(value)
  void nextTick(() => {
    syncScroll()
  })
}

function handleCompositionEnd(event: Event) {
  composing.value = false
  handleNativeInput(event)
}

function handleFocus(event: FocusEvent) {
  focused.value = true
  emit('focus', event)
}

function handleBlur() {
  focused.value = false
  autocompleteOpen.value = false
}

function handleKeydown(event: KeyboardEvent) {
  if (composing.value || event.isComposing || effectiveDisabled.value || !autocompleteOpen.value) return
  const list = flatAutocompleteOptions.value
  if (event.key === 'Escape') {
    event.preventDefault()
    autocompleteOpen.value = false
    return
  }
  if (!list.length) return
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    activeOptionIndex.value = (activeOptionIndex.value + 1) % list.length
    return
  }
  if (event.key === 'ArrowUp') {
    event.preventDefault()
    activeOptionIndex.value = (activeOptionIndex.value - 1 + list.length) % list.length
    return
  }
  if (event.key === 'Enter' || event.key === 'Tab') {
    event.preventDefault()
    const picked = list[activeOptionIndex.value] || list[0]
    if (picked) {
      applyAutocompleteOption(picked.value)
    }
  }
}

function applyAutocompleteOption(path: string) {
  if (effectiveDisabled.value || composing.value) return
  const el = textareaRef.value
  const text = el?.value ?? currentValue.value
  const range = triggerRange.value || {
    start: el?.selectionStart ?? text.length,
    end: el?.selectionEnd ?? text.length,
  }
  let end = range.end
  if (text.slice(end, end + 2) === '}}') {
    end += 2
  }
  const token = `{{ ${path} }}`
  const nextText = text.slice(0, range.start) + token + text.slice(end)
  const nextCaret = range.start + token.length
  autocompleteOpen.value = false
  triggerRange.value = null
  autocompleteQuery.value = ''
  emit('update:modelValue', nextText)
  emit('variable-inserted', path)
  void nextTick(() => {
    if (el) {
      el.focus()
      el.setSelectionRange(nextCaret, nextCaret)
      syncScroll()
    }
  })
}

function openManualPicker() {
  if (effectiveDisabled.value) return
  const el = textareaRef.value
  const caret = el?.selectionStart ?? currentValue.value.length
  const end = el?.selectionEnd ?? caret
  triggerRange.value = { start: caret, end }
  autocompleteQuery.value = ''
  activeOptionIndex.value = 0
  autocompleteOpen.value = !autocompleteOpen.value
  el?.focus()
}

function locateVariableInText(rawToken: string) {
  const el = textareaRef.value
  if (!el) return
  const index = currentValue.value.indexOf(rawToken)
  if (index < 0) return
  el.focus()
  el.setSelectionRange(index, index + rawToken.length)
}

function syncScroll() {
  if (!textareaRef.value || !backdropRef.value) return
  backdropRef.value.scrollTop = textareaRef.value.scrollTop
  backdropRef.value.scrollLeft = textareaRef.value.scrollLeft
}

function handleFullscreenUpdate(value: string) {
  if (!effectiveDisabled.value) emit('update:modelValue', value)
}
</script>

<style scoped lang="scss">
.studio-var-editor {
  position: relative;
  display: flex;
  flex-direction: column;
  width: 100%;
  border: 1px solid var(--border-readable);
  border-radius: 10px;
  background: var(--surface-solid-control);
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast);
}

.studio-var-editor.is-focused {
  border-color: var(--border-focus);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--brand-primary) 12%, transparent);
}

.studio-var-editor.is-disabled {
  opacity: 0.72;
  background: var(--el-disabled-bg-color);
}

.sve-surface {
  position: relative;
  width: 100%;
  overflow: hidden;
  border-radius: 9px 9px 0 0;
}

.sve-backdrop,
.sve-textarea {
  box-sizing: border-box;
  width: 100%;
  margin: 0;
  padding: 9px 11px;
  border: 0;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.6;
  letter-spacing: normal;
  white-space: pre-wrap;
  word-wrap: break-word;
  overflow-wrap: break-word;
}

.sve-backdrop {
  position: absolute;
  inset: 0;
  overflow: hidden;
  color: transparent;
  pointer-events: none;
  user-select: none;
}

.sve-token {
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-primary) 14%, transparent);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--brand-primary) 28%, transparent);
  color: transparent;
}

.sve-token.is-unknown {
  background: color-mix(in srgb, var(--status-warning) 18%, transparent);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--status-warning) 42%, transparent);
}

.sve-token.is-prompt {
  background: color-mix(in srgb, var(--status-info) 16%, transparent);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--status-info) 34%, transparent);
}

.sve-textarea {
  position: relative;
  display: block;
  resize: vertical;
  background: transparent;
  color: var(--text-primary);
  caret-color: var(--text-primary);
  outline: none;
}

.sve-textarea::placeholder {
  color: var(--text-muted);
}

.sve-autocomplete {
  position: absolute;
  left: 0;
  right: 0;
  top: calc(100% + 4px);
  z-index: 40;
  overflow: hidden;
  border: 1px solid var(--border-glass-edge);
  border-radius: 10px;
  box-shadow: var(--shadow-glass-overlay);
}

.sve-ac-head {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-bottom: 1px solid var(--border-divider);
  color: var(--text-muted);
  font-size: 11px;

  span {
    margin-right: auto;
    font-weight: 600;
  }

  kbd {
    padding: 1px 4px;
    border: 1px solid var(--border-subtle);
    border-radius: 4px;
    background: var(--surface-glass-inset);
    font-family: Consolas, Monaco, monospace;
    font-size: 10px;
  }
}

.sve-ac-list {
  max-height: 240px;
  overflow-y: auto;
  padding: 6px;
  display: grid;
  gap: 8px;
}

.sve-ac-group {
  display: grid;
  gap: 2px;
}

.sve-ac-group-title {
  padding: 2px 6px;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 700;
}

.sve-ac-item {
  display: grid;
  gap: 2px;
  width: 100%;
  padding: 6px 8px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;

  &.is-active,
  &:hover {
    border-color: var(--border-readable);
    background: var(--surface-glass-selected);
  }

  code {
    color: var(--brand-primary);
    font-family: Consolas, Monaco, monospace;
    font-size: 11px;
    overflow-wrap: anywhere;
  }
}

.sve-ac-item-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong {
    font-size: 12px;
    font-weight: 600;
  }
}

.sve-type-badge {
  flex-shrink: 0;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-family: Consolas, Monaco, monospace;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
}

.sve-type-badge.is-string {
  color: var(--brand-primary);
  background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
}

.sve-type-badge.is-number,
.sve-type-badge.is-integer {
  color: var(--status-info);
  background: color-mix(in srgb, var(--status-info) 12%, transparent);
}

.sve-type-badge.is-array {
  color: var(--status-warning);
  background: color-mix(in srgb, var(--status-warning) 14%, transparent);
}

.sve-type-badge.is-object,
.sve-type-badge.is-file {
  color: var(--status-success);
  background: color-mix(in srgb, var(--status-success) 12%, transparent);
}

.sve-ac-empty {
  padding: 14px 10px;
  color: var(--text-muted);
  font-size: 12px;
  text-align: center;
}

.sve-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  padding: 6px 10px;
  border-top: 1px dashed var(--border-divider);
  background: color-mix(in srgb, var(--surface-glass-inset) 65%, transparent);
}

.sve-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 100%;
  padding: 2px 7px;
  border: 1px solid color-mix(in srgb, var(--brand-primary) 26%, transparent);
  border-radius: 999px;
  background: color-mix(in srgb, var(--brand-primary) 8%, var(--surface-solid-control));
  color: var(--brand-primary);
  cursor: pointer;
  font-family: Consolas, Monaco, monospace;
  font-size: 11px;
  line-height: 1.4;
  transition: background var(--transition-fast), border-color var(--transition-fast);

  &:hover {
    border-color: var(--brand-primary);
    background: color-mix(in srgb, var(--brand-primary) 14%, var(--surface-solid-control));
  }

  &.is-unknown {
    border-color: color-mix(in srgb, var(--status-warning) 44%, transparent);
    background: color-mix(in srgb, var(--status-warning) 10%, var(--surface-solid-control));
    color: var(--status-warning);
  }

  &.is-prompt {
    border-color: color-mix(in srgb, var(--status-info) 38%, transparent);
    background: color-mix(in srgb, var(--status-info) 10%, var(--surface-solid-control));
    color: var(--status-info);
  }
}

.sve-pill-type {
  padding: 0 4px;
  border-radius: 4px;
  background: color-mix(in srgb, currentColor 12%, transparent);
  font-size: 10px;
  font-weight: 700;
}

.sve-pill-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sve-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 4px 8px 4px 10px;
  border-top: 1px solid var(--border-divider);
  border-radius: 0 0 9px 9px;
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-size: 11px;
}

.sve-hint {
  display: inline-flex;
  align-items: center;
  gap: 4px;

  kbd {
    padding: 0 4px;
    border: 1px solid var(--border-subtle);
    border-radius: 4px;
    background: var(--surface-solid-control);
    font-family: Consolas, Monaco, monospace;
    font-size: 10px;
  }
}

.sve-footer-right {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.sve-token-meter {
  font-family: Consolas, Monaco, monospace;
  font-size: 10px;
  color: var(--text-muted);
}

.sve-tool-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 22px;
  padding: 0 6px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font-size: 12px;

  code {
    color: var(--brand-primary);
    font-family: Consolas, Monaco, monospace;
    font-size: 11px;
    font-weight: 700;
  }

  &:hover {
    border-color: var(--border-readable);
    background: var(--surface-solid-control);
    color: var(--brand-primary);
  }
}
</style>
