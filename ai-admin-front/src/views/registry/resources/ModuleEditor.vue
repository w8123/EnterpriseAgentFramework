<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { assignBusinessResources, saveBusinessModule, type BusinessModule, type ResourceWorkspace } from '@/api/projectBusinessResources'
import { assignmentChanged, moduleLabels, planAssignments, projectError, resourceId, resourceTypes, workspaceMatches, type EditIntent } from './resourceModel'

const props = defineProps<{ workspace: ResourceWorkspace; intent: EditIntent; current?: BusinessModule }>()
const emit = defineEmits<{ close: []; saved: [workspace: ResourceWorkspace, createdKey?: string]; refresh: [] }>()
const module = props.intent.kind === 'rename' ? props.current : undefined
const archiving = ref(module?.status === 'ARCHIVING')
const linked = computed(() => !!module && props.workspace.resources.some(row =>
  row.primaryModuleKey === module.moduleKey || row.referenceModuleKeys.includes(module.moduleKey)))
const name = ref(module?.name || '')
const description = ref(module?.description || '')
const rows = props.intent.kind === 'assign' ? props.intent.rows : []
const multiple = rows.length > 1
const original = rows[0]
const primary = ref(multiple ? '~keep' : original?.primaryModuleKey || '')
const references = ref(multiple ? [] : [...original?.referenceModuleKeys || []])
const referenceMode = ref<'replace' | 'add' | 'remove'>(multiple ? 'add' : 'replace')
const preview = ref(false)
const saving = ref(false)
const error = ref('')
const active = computed(() => props.workspace.modules.filter(entry => entry.status === 'ACTIVE'))
const title = computed(() => archiving.value ? '归档业务模块' : preview.value ? '确认调整影响'
  : ({ new: '新建模块', rename: '编辑模块', assign: multiple ? '批量调整归属' : '调整归属' })[props.intent.kind])
const changes = computed(() => {
  const items = planAssignments(rows, primary.value === '~keep' ? undefined : primary.value || null, references.value, referenceMode.value)
  return rows.map((row, i) => ({ row, item: items[i] })).filter(({ row, item }) => assignmentChanged(row, item))
})
const validation = computed(() => {
  if (archiving.value) return ''
  if (props.intent.kind === 'assign') {
    if (changes.value.some(change => change.item.referenceModuleKeys.length > 32)) return '每项资源最多引用 32 个模块。'
    if (changes.value.length > 100) return '一次最多调整 100 项资源。'
  } else if (active.value.some(entry => entry.moduleKey !== module?.moduleKey
    && entry.name.toLowerCase() === name.value.trim().toLowerCase())) return '项目中已有同名模块，请使用其他名称。'
  return ''
})
const valid = computed(() => {
  if (!props.workspace.canManage || saving.value || error.value || validation.value) return false
  if (archiving.value) return !!module && (!linked.value || module.status === 'ARCHIVING')
  if (props.intent.kind === 'assign') return changes.value.length > 0 && rows.every(row => (row.subjectType === 'PAGE') === (original.subjectType === 'PAGE'))
  return !!name.value.trim() && (props.intent.kind === 'new' || (!!module && (module.name !== name.value.trim() || (module.description || '') !== description.value.trim())))
})
const labels = computed(() => moduleLabels(props.workspace))
function label(key: string | null) { return key ? labels.value.get(key) || key : '未归类' }
function referenceLabels(keys: string[]) { return keys.map(label).join('、') || '无' }
function changePrimary(key: string) {
  primary.value = key
  references.value = references.value.filter(refKey => refKey !== key)
}
let disposed = false
onBeforeUnmount(() => { disposed = true })

async function save() {
  if (!valid.value) return
  if (props.intent.kind === 'assign' && !preview.value) {
    preview.value = true
    return
  }
  const { projectCode, projectId } = props.workspace
  const submitted = changes.value
  const fields = { name: name.value.trim(), description: description.value.trim() }
  saving.value = true
  try {
    const response = props.intent.kind === 'assign'
      ? await assignBusinessResources(projectCode, submitted.map(change => change.item))
      : archiving.value && module
        ? await saveBusinessModule(projectCode, { name: module.name, description: module.description || '' }, module, 'ARCHIVED')
        : await saveBusinessModule(projectCode, fields, module)
    if (disposed) return
    const { data } = response
    if (!workspaceMatches(data, projectCode, projectId)) throw new Error('Workspace mismatch')
    if (props.intent.kind === 'assign') {
      const results = new Map(data.resources.map(row => [resourceId(row), row]))
      for (const { row, item } of submitted) {
        const result = results.get(resourceId(row))
        if (!result || result.qualifiedName !== row.qualifiedName || !(result.revision > item.expectedRevision)
          || assignmentChanged(result, item)) throw new Error('Assignment not confirmed')
      }
    } else if (archiving.value) {
      if (!data.modules.some(item => item.moduleKey === module?.moduleKey && item.status === 'ARCHIVED')) {
        throw new Error('Archive not confirmed')
      }
    } else {
      // The response includes other editors' additions and is ordered by opaque module key.
      const previous = new Set(props.workspace.modules.map(item => item.moduleKey))
      const matches = data.modules.filter(item => item.status === 'ACTIVE' && item.name === fields.name
        && (item.description || '') === fields.description
        && (module ? item.moduleKey === module.moduleKey && item.revision > module.revision : !previous.has(item.moduleKey)))
      if (matches.length !== 1 || !matches[0].moduleKey) throw new Error('Module not confirmed')
      if (!module) {
        emit('saved', data, matches[0].moduleKey)
        return
      }
    }
    emit('saved', data)
  } catch (cause) {
    if (disposed) return
    if (archiving.value) {
      const status = (cause as { response?: { status?: number } })?.response?.status
      error.value = status === 409 ? '模块已变化或仍被页面、能力、业务资源接入批次或 Agent 引用。关闭后将刷新目录。'
        : projectError(cause, '无法确认归档结果，关闭后将刷新目录。若仍在检查中，请重新核对。')
    } else error.value = projectError(cause, '未能确认保存结果，请关闭窗口并刷新目录后核对。')
  } finally {
    saving.value = false
  }
}
function close() {
  if (saving.value) return
  if (archiving.value && error.value) emit('refresh')
  emit('close')
}
</script>

<template>
  <AppDialog :model-value="true" :title="title" width="min(620px, 94vw)" :close-on-click-modal="false"
    :show-close="!saving" :close-on-press-escape="!saving" @update:model-value="close">
    <section class="module-editor">
      <template v-if="archiving && module">
        <strong>{{ workspace.projectName }} · {{ module.name }}</strong>
        <p>归档后，该模块将从目录中移除，历史记录保留。系统会重新检查页面、业务能力、接入记录和 Agent 引用。仍有引用或检查不完整时无法归档。</p>
      </template>
      <template v-else-if="intent.kind === 'assign'">
        <strong>{{ multiple ? `已选择 ${rows.length} 项` : original.title }} · {{ workspace.projectName }}</strong>
        <template v-if="!preview">
          <label>主归属
            <LiquidGlassSelect :model-value="primary" placeholder="未归类" aria-label="主归属" filterable @update:model-value="changePrimary">
              <el-option v-if="multiple" label="保持原归属" value="~keep" />
              <el-option label="未归类" value="" />
              <el-option v-for="entry in active" :key="entry.moduleKey" :label="label(entry.moduleKey)" :value="entry.moduleKey" />
            </LiquidGlassSelect>
          </label>
          <el-radio-group v-if="multiple" v-model="referenceMode" aria-label="调整引用方式">
            <el-radio value="add">追加引用</el-radio>
            <el-radio value="remove">移除引用</el-radio>
            <el-radio value="replace">替换全部引用</el-radio>
          </el-radio-group>
          <label>跨模块引用
            <LiquidGlassSelect v-model="references" multiple filterable placeholder="选择引用此资源的其他模块" aria-label="跨模块引用">
              <el-option v-for="entry in active" :key="entry.moduleKey" :label="label(entry.moduleKey)" :value="entry.moduleKey"
                :disabled="entry.moduleKey === primary" />
            </LiquidGlassSelect>
          </label>
          <p>主归属用于统计。引用同一份资源，不会复制契约或授予访问权限。设为主归属的模块会从引用中移除。</p>
        </template>
        <template v-else>
          <LiquidGlassNotice type="warning" :title="`将更新 ${changes.length} 项归属或引用`"
            description="主归属影响 Agent 下次按模块发布时的候选范围。跨模块引用只用于查找，已固定版本不会自动更新。写入须在自定义范围中单独选择或批量添加。" />
          <div class="change-list">
            <article v-for="{ row, item } in changes" :key="resourceId(row)">
              <strong>{{ row.title }} · {{ resourceTypes[row.subjectType] }}</strong>
              <code>{{ row.qualifiedName }}</code>
              <span>主归属　{{ label(row.primaryModuleKey) }} → {{ label(item.primaryModuleKey) }}</span>
              <span>跨模块引用　{{ referenceLabels(row.referenceModuleKeys) }} → {{ referenceLabels(item.referenceModuleKeys) }}</span>
            </article>
          </div>
          <p>此处仅预览资源关系。需要核对已发布的 Agent、Workflow 或 MCP 时，请打开单个资源的详情查看其使用引用。</p>
        </template>
      </template>
      <template v-else>
        <label>模块名称
          <LiquidGlassInput v-model="name" aria-label="模块名称" maxlength="256" placeholder="填写业务模块名称" />
        </label>
        <label>职责说明
          <LiquidGlassInput v-model="description" aria-label="职责说明" type="textarea" :rows="3" maxlength="1000" placeholder="说明模块的业务范围（可选）" />
        </label>
        <p v-if="module">标识 {{ module.moduleKey }} 保持不变，现有归属和引用会保留。</p>
        <p v-if="module && linked">归档前，请先移出本模块的资源并解除跨模块引用。</p>
        <LiquidGlassButton v-if="module && !linked && workspace.canManage" type="danger" link
          :disabled="saving || !!error" @click="archiving = true">归档空模块</LiquidGlassButton>
      </template>
      <LiquidGlassNotice v-if="validation || error" type="error" :title="validation || error" />
    </section>
    <template #footer>
      <LiquidGlassButton :disabled="saving" @click="preview && !error ? preview = false : close()">
        {{ preview && !error ? '返回修改' : '取消' }}
      </LiquidGlassButton>
      <LiquidGlassButton :type="archiving ? 'danger' : 'primary'" :loading="saving" :disabled="!valid" @click="save">
        {{ archiving ? '确认归档' : intent.kind === 'assign' && !preview ? '预览影响' : '保存' }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped>
.module-editor, label, article { display: grid; gap: 8px; min-width: 0; overflow-wrap: anywhere; }
.module-editor { gap: 16px; line-height: 1.6; }
.change-list { max-height: 42vh; overflow-y: auto; }
article { padding: 12px 0; border-bottom: 1px solid var(--border-divider); gap: 4px; }
code, p { margin: 0; font-size: 13px; color: var(--text-secondary); }
</style>
