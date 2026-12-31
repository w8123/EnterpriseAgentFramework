<template>
  <IndexFieldBrowser v-if="!editable" :fields="fields" :template="template" />
  <section v-else ref="editor" class="field-map" aria-label="字段与检索文本">
    <header>
      <h3>字段定义 <small>{{ fields.length }} / 64</small></h3>
      <LiquidGlassButton :icon="Plus" :disabled="fields.length >= 64 || disabled" @click="addField">添加字段</LiquidGlassButton>
    </header>
    <div class="fields" role="group" aria-label="字段定义表">
      <div class="row heading" aria-hidden="true">
        <span>字段名</span><span>显示名称</span><span>类型</span><span>属性与用途</span><span>关键词权重</span>
      </div>
      <div v-for="(field, i) in fields" :key="i" class="row entry" role="group" :aria-label="`第 ${i + 1} 行`">
        <div class="key">
          <span>字段名</span>
          <el-input v-model.trim="field.name" maxlength="64" :disabled="disabled" placeholder="如 name" :aria-label="`第 ${i + 1} 行字段名`" />
        </div>
        <div class="label">
          <span>显示名称</span>
          <el-input v-model.trim="field.label" maxlength="128" :disabled="disabled" :placeholder="field.name || '同字段名'" :aria-label="`第 ${i + 1} 行显示名称`" />
        </div>
        <div class="type">
          <span>类型</span>
          <el-select v-model="field.type" :disabled="disabled" :aria-label="`第 ${i + 1} 行类型`" @change="field.type !== 'string' && (field.semantic = false)">
            <el-option v-for="(label, type) in fieldLabels" :key="type" :label="label" :value="type" />
          </el-select>
        </div>
        <div class="flags">
          <button v-for="flag in flags" :key="flag.key" type="button" :class="flag.key" :aria-pressed="field[flag.key]"
            :aria-label="`第 ${i + 1} 行${flag.label}`" :title="flag.hint"
            :disabled="disabled || (flag.key === 'semantic' && field.type !== 'string')" @click="field[flag.key] = !field[flag.key]">
            <el-icon v-if="field[flag.key]"><Check /></el-icon>{{ flag.label }}
          </button>
        </div>
        <div class="weight">
          <span>关键词权重</span>
          <el-input-number v-if="field.keyword || invalidWeight(field)" v-model="field.weight" :min="0.01" :max="100" :step="0.1"
            :disabled="disabled" :controls="false" :aria-label="`第 ${i + 1} 行权重`" />
          <small v-else title="开启关键词后可设置权重">—</small>
        </div>
        <button class="remove" type="button" :disabled="disabled || fields.length <= 1" :aria-label="`移除第 ${i + 1} 行`"
          :title="fields.length <= 1 ? '至少保留一个字段' : '移除字段'" @click="removeField(i)">
          <el-icon><Delete /></el-icon>
        </button>
      </div>
      <p v-if="!fields.length" class="empty" role="alert">请添加至少一个文本字段。</p>
    </div>
    <p class="hint">至少选一个文本字段用于语义检索。关键词可匹配编号和词语，过滤用于限定结果。</p>

    <div class="template-view">
      <button class="toggle" type="button" aria-label="自定义检索文本" :aria-expanded="expanded" :disabled="disabled" @click="expanded = !expanded">
        <el-icon><Document /></el-icon>
        <strong>自定义检索文本</strong>
        <small>{{ template.trim() ? '已自定义' : '自动组合' }}</small>
        <el-icon><ArrowUp v-if="expanded" /><ArrowDown v-else /></el-icon>
      </button>
      <div v-if="expanded" class="composer">
        <div class="source">
          <div class="line">
            <h4>文本模板</h4>
            <button v-if="template" type="button" :disabled="disabled" @click="template = ''">恢复自动组合</button>
          </div>
          <el-input v-model="template" type="textarea" :rows="3" maxlength="8192" :disabled="disabled"
            :placeholder="autoTemplate(fields) || '请先选择语义字段'" aria-label="文本模板" />
          <div v-if="tokens.length" class="tokens">
            <span>插入字段</span>
            <button v-for="field in tokens" :key="field" type="button"
              :disabled="disabled" @click="insertToken(field)">{{ '{' + field + '}' }}</button>
          </div>
          <p v-if="insertError" class="empty" role="alert">{{ insertError }}</p>
          <p class="hint">可用 {name|未命名} 设置缺省值。留空时自动组合语义字段。</p>
        </div>
        <div class="preview">
          <div class="line"><h4>检索文本预览</h4><small>使用示例值</small></div>
          <div class="rendered" aria-live="polite">{{ preview }}</div>
        </div>
      </div>
      <p v-else class="summary" :title="preview"><span>示例</span>{{ preview }}</p>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, Check, Delete, Document, Plus } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { IndexField } from '@/types/bizIndex'
import { autoTemplate, emptyField, fieldIssue, invalidWeight, validFieldName, fieldLabels, templatePreview } from './indexModel'
import IndexFieldBrowser from './IndexFieldBrowser.vue'

defineProps<{ editable?: boolean; disabled?: boolean }>()
const fields = defineModel<IndexField[]>('fields', { required: true })
const template = defineModel<string>('template', { required: true })
const editor = ref<HTMLElement>()
const expanded = ref(!!template.value.trim())
const insertError = ref('')
watch(template, () => { insertError.value = '' })
const preview = computed(() => templatePreview(template.value, fields.value) || '选择语义字段后预览')
const tokens = computed(() => [...new Set(fields.value.filter(f => f.semantic && validFieldName.test(f.name)).map(f => f.name))])
const flags = [
  { key: 'required', label: '必填', hint: '每条记录都需要提供这个字段' },
  { key: 'semantic', label: '语义', hint: '使用文本生成向量，按语义匹配' },
  { key: 'keyword', label: '关键词', hint: '参与精确匹配和关键词检索' },
  { key: 'filterable', label: '过滤', hint: '允许使用这个字段限定结果' },
] as const

function focusField(i: number, selector = '.key input') {
  editor.value?.querySelectorAll('.entry')[i]?.querySelector<HTMLElement>(selector)?.focus()
}
async function addField() {
  if (fields.value.length >= 64) return
  fields.value.push(emptyField())
  await nextTick()
  focusField(fields.value.length - 1)
}
async function removeField(i: number) {
  if (fields.value.length <= 1) return
  fields.value.splice(i, 1)
  await nextTick()
  focusField(Math.min(i, fields.value.length - 1))
}
async function insertToken(name: string) {
  const area = editor.value?.querySelector('textarea')
  if (!area) return
  const token = '{' + name + '}'
  const start = area.selectionStart
  const next = template.value.slice(0, start) + token + template.value.slice(area.selectionEnd)
  area.focus()
  if (next.length > area.maxLength) {
    insertError.value = '插入后会超过 8192 个字符，请缩短模板。'
    return
  }
  insertError.value = ''
  template.value = next
  await nextTick()
  area.setSelectionRange(start + token.length, start + token.length)
}

// 父弹窗统一展示结构校验错误，这里把键盘焦点送回相应控件。
async function focusError() {
  if (!fields.value.length) return editor.value?.querySelector<HTMLButtonElement>('header button')?.focus()
  const names = new Set<string>()
  for (const [i, field] of fields.value.entries()) {
    const issue = fieldIssue(field, names, i)
    if (issue) return focusField(i, issue.selector)
    names.add(field.name.toLowerCase())
  }
  if (!tokens.value.length) {
    const i = fields.value.findIndex(f => f.type === 'string')
    return i < 0 ? focusField(0, '.type input') : focusField(i, '.semantic')
  }
  expanded.value = true
  await nextTick()
  editor.value?.querySelector('textarea')?.focus()
}

defineExpose({ focusError })
</script>

<style scoped lang="scss">
.field-map { min-width: 0; container-type: inline-size; font-size: 13px; color: var(--text-primary); }
header, h3, .flags, .line, .toggle, .tokens { display: flex; align-items: center; gap: 8px; }
header, .line { justify-content: space-between; flex-wrap: wrap; margin-bottom: 10px; }
h3, h4, p { margin: 0; }
h3 { font-size: 16px; font-weight: 600; }
h4, .toggle strong { font-size: 14px; font-weight: 600; }
small, .heading, .hint, .summary, .tokens { color: var(--text-secondary); font-size: 13px; font-weight: 400; }
small { font-variant-numeric: tabular-nums; }
button { cursor: pointer; font: inherit; color: inherit; background: none; padding: 0; border: 0; }
button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
button:disabled { cursor: default; color: var(--text-disabled); }
.fields, .template-view { border: 1px solid var(--border-divider); border-radius: 12px; background: var(--surface-reading-header); }
.row {
  display: grid; align-items: center; gap: 10px; padding: 10px 12px;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) 96px 244px 76px 28px;
}
.heading { border-radius: 12px 12px 0 0; background: var(--surface-reading-stripe); }
.heading span:nth-child(5), .weight { text-align: center; }
.entry { border-top: 1px solid var(--border-divider); }
.entry > div { min-width: 0; }
.entry > div > span { display: none; }
.key :deep(input) { font-family: var(--font-family-mono); }
.weight :deep(.el-input-number) { width: 100%; }
.weight :deep(.el-input__wrapper) { padding-inline: 5px; }
.flags { gap: 4px; }
.flags button {
  flex: 1; display: inline-flex; align-items: center; justify-content: center; gap: 3px; min-height: 30px;
  border: 1px solid var(--border-readable); border-radius: 7px; color: var(--text-secondary); font-size: 12px; white-space: nowrap;
}
.flags .keyword { flex: 1.22; }
.flags button[aria-pressed=true] { font-weight: 600; background: var(--surface-reading-current); border-color: transparent; color: var(--brand-on-surface); }
.flags .required[aria-pressed=true] { color: var(--text-primary); background: var(--status-neutral-soft); }
.flags .keyword[aria-pressed=true] { color: color-mix(in srgb, var(--status-info) 80%, var(--text-primary)); background: var(--status-info-soft); }
.flags .filterable[aria-pressed=true] { color: color-mix(in srgb, var(--status-success) 76%, var(--text-primary)); background: var(--status-success-soft); }
.flags button:disabled { color: var(--text-disabled); border-color: var(--border-divider); }
.flags button:not(:disabled):hover { border-color: currentColor; }
.remove { width: 28px; height: 32px; display: grid; place-items: center; border-radius: 7px; color: var(--text-muted); font-size: 16px; }
.remove:not(:disabled):hover { background: var(--status-danger-soft); color: var(--status-danger); }
.empty { padding: 12px; color: var(--status-danger); }
.hint { margin-top: 8px; font-size: 12px; line-height: 1.65; }
.template-view { margin-top: 18px; }
.toggle { width: 100%; text-align: left; padding: 14px 16px; border-radius: inherit; }
.toggle .el-icon { font-size: 16px; color: var(--brand-on-surface); }
.toggle .el-icon:last-child { margin-left: auto; }
.toggle small { font-size: 12px; }
.toggle:hover strong { color: var(--brand-on-surface); }
.summary { padding: 0 16px 14px; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.summary span { font-size: 12px; margin-right: 10px; color: var(--text-muted); }
.composer { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20px; padding: 14px 16px 16px; border-top: 1px solid var(--border-divider); }
.source :deep(textarea) { font-family: var(--font-family-mono); }
.line { min-height: 22px; }
.line button, .tokens button { color: var(--brand-on-surface); }
.line button:hover, .tokens button:hover { text-decoration: underline; }
.tokens { margin-top: 8px; flex-wrap: wrap; }
.tokens button { padding: 3px 6px; border-radius: 5px; font-family: var(--font-family-mono); background: var(--surface-reading-hover); overflow-wrap: anywhere; }
.rendered { padding: 10px 12px; min-height: 76px; white-space: pre-wrap; overflow-wrap: anywhere; background: var(--surface-reading-stripe); border-radius: 8px; line-height: 1.7; }
@container (max-width: 759px) {
  .heading { display: none; }
  .entry { grid-template-columns: repeat(2, minmax(0, 1fr)) 110px 28px; grid-template-areas: 'key label type remove' 'flags flags weight .'; }
  .heading + .entry { border-top: none; }
  .entry > div > span { display: block; margin-bottom: 5px; color: var(--text-secondary); font-size: 12px; }
  .key { grid-area: key; }
  .label { grid-area: label; }
  .type { grid-area: type; }
  .weight { grid-area: weight; display: flex; align-items: center; gap: 6px; }
  .entry .weight > span { margin: 0; width: 40px; }
  .flags { grid-area: flags; max-width: 320px; }
  .remove { grid-area: remove; align-self: end; }
  .weight :deep(.el-input-number) { min-width: 54px; flex: 1; }
}
@container (max-width: 540px) {
  .composer { grid-template-columns: minmax(0, 1fr); }
  .entry { grid-template-columns: repeat(2, minmax(0, 1fr)) 28px; grid-template-areas: 'key label remove' 'type weight weight' 'flags flags flags'; gap: 8px; padding: 10px; }
  .weight { display: block; text-align: left; }
  .entry .weight > span { width: auto; margin-bottom: 5px; }
  .weight small { display: block; line-height: var(--control-height); }
  .flags { max-width: none; }
  .toggle { padding: 12px; flex-wrap: wrap; }
  .composer { padding: 12px; }
  .summary { padding: 0 12px 12px; }
}
@container (max-width: 270px) {
  .flags { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
