<template>
  <AppDialog :model-value="true" :title="title" width="min(902px, 96vw)" align-center class="biz-index-editor"
    :close-on-click-modal="false" :before-close="closeDialog" :show-close="!saving" :close-on-press-escape="!saving"
    @update:model-value="!$event && emit('close')" @opened="focusStep">
    <template #header="{ titleId, titleClass }">
      <div class="editor-heading">
        <h2 :id="titleId" :class="titleClass">{{ title }}</h2>
        <span v-if="initial && form.projectCode && source !== form.projectCode" class="source">所属项目 <b>{{ form.projectCode }}</b></span>
        <span v-if="source" class="source"><el-icon><Lock /></el-icon>来源系统 <b>{{ source }}</b></span>
      </div>
    </template>
    <div ref="editor" class="editor">
      <nav aria-label="索引配置步骤" class="steps">
        <button v-for="(item, i) in steps" :key="item" type="button" :aria-current="step === i ? 'step' : undefined"
          :disabled="saving || (!editing && i > reached)" :class="{ done: !editing && i < step }" @click="jump(i)">
          <span><el-icon v-if="!editing && i < step"><Check /></el-icon><template v-else>{{ i + 1 }}</template></span>
          {{ item }}
        </button>
      </nav>
      <el-form label-position="top" :disabled="saving" @submit.prevent>
        <section v-show="step === 0" aria-label="基本信息">
          <div v-if="!project && !initial" class="project-choice">
            <el-form-item label="所属项目" required>
              <el-select v-model="form.projectCode" filterable placeholder="选择项目，来源系统随项目确定" aria-label="所属项目" :loading="loadingProjects">
                <el-option v-for="code in projects" :key="code" :label="code" :value="code" />
              </el-select>
              <el-button v-if="projectsFailed" link type="danger" @click="loadProjects">项目列表加载失败，点击重试</el-button>
            </el-form-item>
          </div>
          <div class="grid">
            <el-form-item label="索引名称" required>
              <el-input ref="nameInput" v-model.trim="form.indexName" maxlength="128" placeholder="如 设备目录" aria-label="索引名称" />
            </el-form-item>
            <el-form-item label="索引编码" required>
              <el-input v-model.trim="form.indexCode" :disabled="!!initial" maxlength="63" placeholder="如 office_equipment" aria-label="索引编码" />
              <p v-if="!initial" class="hint">2 至 63 位，字母开头，可用字母、数字和下划线。创建后不可改。</p>
            </el-form-item>
            <el-form-item label="业务租户" required>
              <el-input v-model.trim="form.tenantId" :disabled="initial ? !pending : !!tenant" maxlength="96" placeholder="default" aria-label="业务租户" />
            </el-form-item>
            <el-form-item label="备注">
              <el-input v-model="form.remark" maxlength="512" placeholder="可选，简述哪些记录可以被检索" aria-label="备注" />
            </el-form-item>
          </div>
        </section>

        <section v-if="step === 1" aria-label="检索字段">
          <p v-if="rebuilding" class="notice">重建期间仍可调整 SDK 授权。重建完成后可修改字段、模板和向量模型。</p>
          <IndexFields ref="fieldEditor" v-model:fields="fields" v-model:template="form.textTemplate" :editable="!rebuilding" :disabled="saving" />
        </section>

        <section v-if="step === 2" aria-label="检索设置">
          <div class="grid">
            <el-form-item v-for="choice in modelChoices" :key="choice.key" :label="choice.label" :required="choice.key === 'embeddingModelInstanceId'">
              <el-select v-model="form[choice.key]" filterable :aria-label="choice.label" :clearable="choice.key === 'rerankModelInstanceId'"
                :loading="choice.list.loading.value" :disabled="!canLoadModelCatalog() || (rebuilding && choice.key === 'embeddingModelInstanceId')"
                :placeholder="choice.key === 'embeddingModelInstanceId' ? '选择向量模型' : '不使用重排'">
                <el-option v-for="item in candidates(choice)" :key="item.id" :label="item.name || item.modelName" :value="item.id" />
                <template #empty>
                  <ModelSelectEmptyState :model-type="choice.type" :option-count="candidates(choice).length"
                    :loading="choice.list.loading.value" :load-error="choice.list.failed.value" @retry="choice.list.load" />
                </template>
              </el-select>
              <p class="hint">{{ choice.hint }}</p>
            </el-form-item>
          </div>
          <p v-if="!canLoadModelCatalog()" class="notice">当前账号无法查看模型目录，请联系管理员开通模型读取权限。</p>
          <div class="access">
            <div class="access-head">
              <strong><el-icon><Connection /></el-icon>项目 SDK</strong>
              <span>{{ accessLabel }}</span>
              <button class="expand" type="button" :disabled="saving" :aria-expanded="advanced" @click="advanced = !advanced">
                {{ advanced ? '收起设置' : '高级设置' }}<el-icon><ArrowUp v-if="advanced" /><ArrowDown v-else /></el-icon>
              </button>
            </div>
            <p v-if="!advanced" class="grant-note">{{ accessNote }}</p>
            <div v-if="advanced" class="advanced">
              <el-checkbox v-model="form.sdkWriteEnabled" aria-label="SDK 数据同步">数据同步 <small>允许新增、更新、删除和查询状态</small></el-checkbox>
              <el-checkbox v-model="form.sdkSearchEnabled" aria-label="SDK 搜索">搜索 <small>返回候选 ID、得分和版本</small></el-checkbox>
            </div>
          </div>
          <div v-if="!editing" class="review">
            <b>{{ form.indexName }}</b><span>{{ form.indexCode }}</span><span>租户 {{ form.tenantId || 'default' }}</span><span>{{ fields.length }} 个字段</span>
          </div>
        </section>
        <p v-if="initial?.status === 'FAILED'" class="notice">保存会放弃失败的重建配置。如需沿用，请在「数据同步」中重试。</p>
        <p v-else-if="initial?.recordCount && !rebuilding && step !== 0" class="notice">修改字段、模板或向量模型后将重建索引。重建完成前继续使用当前版本。</p>
      </el-form>
    </div>
    <template #footer>
      <div class="editor-footer">
        <span v-if="error" role="alert">{{ error }}</span>
        <span v-else-if="!editing && step === 2" class="scope-note">仅适用于项目 {{ form.projectCode }}</span>
        <span v-else-if="dirty && editing" class="scope-note">有未保存的修改</span>
        <div class="buttons">
          <LiquidGlassButton link :disabled="saving" @click="closeDialog()">取消</LiquidGlassButton>
          <LiquidGlassButton v-if="!editing && step > 0" :disabled="saving" @click="jump(step - 1)">上一步</LiquidGlassButton>
          <LiquidGlassButton v-if="!editing && step < 2" type="primary" @click="jump(step + 1)">下一步 <el-icon><Right /></el-icon></LiquidGlassButton>
          <LiquidGlassButton v-else type="primary" :loading="saving" :disabled="!writable || (editing && !dirty)" @click="submit()">
            {{ saveLabel }}
          </LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDialog>
  <AppDialog v-model="confirming" title="确认开通 SDK 权限" align-center width="min(480px, 94vw)" :close-on-click-modal="false">
    <p>项目 {{ form.projectCode }} 的后端将获得租户 {{ form.tenantId || 'default' }} 中索引 {{ form.indexCode }} 的以下权限。</p>
    <ul>
      <li v-if="enablingWrite">新增、更新和删除业务索引记录，包括批量同步。</li>
      <li v-if="enablingSearch">搜索业务记录并获取候选 ID、得分与来源版本。</li>
    </ul>
    <template #footer>
      <LiquidGlassButton @click="confirming = false">返回编辑</LiquidGlassButton>
      <LiquidGlassButton type="primary" @click="submit(true)">确认开通并保存</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowUp, Check, Connection, Lock, Right } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { canLoadModelCatalog, sessionAllows } from '@/auth/modelCatalogAccess'
import { PLATFORM_PERMISSION_READ } from '@/auth/platformAccess'
import { getScanProjects } from '@/api/scanProject'
import { createBizIndex, getBizIndexDetail, updateBizIndex } from '@/api/bizIndex'
import type { BizIndex, BizIndexForm } from '@/types/bizIndex'
import { useKnowledgeModels } from '@/views/knowledge/useKnowledgeModels'
import IndexFields from './IndexFields.vue'
import { emptyField, fieldsOf, structureError } from './indexModel'
import { errorText, indexAccess, indexProjects } from './indexAccess'

const props = defineProps<{ index?: BizIndex; project?: string; tenant?: string; startAt?: number }>()
const emit = defineEmits<{ close: []; saved: [row: BizIndexForm] }>()
const initial = props.index
const pending = initial?.status === 'PENDING'
const rebuilding = initial?.status === 'REBUILDING'
const editing = !!initial && !pending
const title = !initial ? '新建业务数据索引' : (pending ? '激活索引' : '编辑索引') + ' · ' + initial.indexCode
const steps = ['基本信息', '检索字段', '检索设置']
const step = ref(editing ? props.startAt ?? 0 : 0)
const reached = ref(0)
const editor = ref<HTMLElement>()
const nameInput = ref<{ focus: () => void }>()
const fieldEditor = ref<InstanceType<typeof IndexFields>>()
const projects = ref(indexProjects(true).filter(code => indexAccess(code)))
const loadingProjects = ref(false)
const projectsFailed = ref(false)
const fields = ref(initial ? fieldsOf(initial.fieldSchema) : [
  { ...emptyField(), name: 'name', label: '名称', required: true, semantic: true, keyword: true },
])
const form = reactive({
  projectCode: initial?.projectCode || props.project || '',
  tenantId: initial?.tenantId || props.tenant || 'default',
  indexName: initial?.indexName || '',
  indexCode: initial?.indexCode || '',
  textTemplate: initial?.textTemplate || '',
  embeddingModelInstanceId: initial?.embeddingModelInstanceId || '',
  rerankModelInstanceId: initial?.rerankModelInstanceId || '',
  sdkWriteEnabled: editing ? initial.sdkWriteEnabled === true : true,
  sdkSearchEnabled: editing ? initial.sdkSearchEnabled === true : true,
  remark: initial?.remark || '',
})
// SDK 声明时的来源参与声明比对。只有手工新建取当前项目。
const source = computed(() => initial ? initial.sourceSystem : form.projectCode)
const advanced = ref(false)
const scope = () => form.projectCode || undefined
const modelChoices = [
  { key: 'embeddingModelInstanceId', type: 'EMBEDDING', label: '向量模型', hint: '把检索文本转换成向量，用于语义检索。', list: useKnowledgeModels('EMBEDDING', scope) },
  { key: 'rerankModelInstanceId', type: 'RERANKER', label: '重排模型（可选）', hint: '对候选结果再次排序，会增加一次模型调用。', list: useKnowledgeModels('RERANKER', scope) },
] as const
function candidates(choice: typeof modelChoices[number]) {
  return choice.list.models.value.filter(item => !item.projectCode || item.projectCode === form.projectCode)
}

const saved = ref(false)
const saving = ref(false)
const confirming = ref(false)
const error = ref('')
const fingerprint = () => JSON.stringify([form, fields.value])
const baseline = fingerprint()
const dirty = computed(() => !saved.value && fingerprint() !== baseline)
const writable = computed(() => Boolean(form.projectCode && indexAccess(form.projectCode, true) && indexAccess(form.projectCode)))
const enablingWrite = computed(() => form.sdkWriteEnabled && !initial?.sdkWriteEnabled)
const enablingSearch = computed(() => form.sdkSearchEnabled && !initial?.sdkSearchEnabled)
const saveLabel = computed(() => {
  if (editing) return '保存修改'
  if (form.sdkWriteEnabled || form.sdkSearchEnabled) return pending ? '激活并开通' : '创建并开通'
  return pending ? '保存并激活' : '创建索引'
})
const accessLabel = computed(() => {
  if (!form.sdkWriteEnabled && !form.sdkSearchEnabled) return '未开通'
  if (form.sdkWriteEnabled && form.sdkSearchEnabled) return '同步和搜索'
  return form.sdkWriteEnabled ? '仅同步' : '仅搜索'
})
const accessNote = computed(() => {
  const rights = []
  if (form.sdkWriteEnabled) rights.push('同步记录（含删除）')
  if (form.sdkSearchEnabled) rights.push('搜索候选 ID')
  return rights.length ? '允许本项目后端' + rights.join('和') + '。业务数据仍按员工权限读取。' : '本项目后端无法通过 SDK 同步或搜索此索引。'
})
let disposed = false
watch(() => form.projectCode, () => {
  form.embeddingModelInstanceId = form.rerankModelInstanceId = ''
  advanced.value = false
  reached.value = 0
  error.value = ''
})
watch(fingerprint, () => { error.value = '' })
function focusStep() {
  const body = editor.value?.closest('.el-dialog__body')
  if (body) body.scrollTop = 0
  if (step.value === 0 && form.projectCode) nameInput.value?.focus()
}

function validation(index: number): string {
  if (index === 0) {
    if (!form.projectCode) return '请选择所属项目。'
    if (!writable.value) return '当前账号没有此项目的索引写入权限。'
    if (!form.indexName.trim()) return '请填写索引名称。'
    if (!/^[a-zA-Z][a-zA-Z0-9_]{1,62}$/.test(form.indexCode)) return '索引编码须以字母开头，限 2 至 63 位字母、数字或下划线。'
  }
  if (index === 1) return structureError(fields.value, form.textTemplate)
  if (index === 2) {
    if (!form.embeddingModelInstanceId) return '请选择向量模型。'
  }
  return ''
}
function validateThrough(last: number) {
  for (let i = 0; i <= last; i++) {
    const problem = validation(i)
    if (!problem) continue
    error.value = problem
    step.value = i
    void nextTick(() => {
      if (i === 1) void fieldEditor.value?.focusError()
      else if (i === 0 && !form.indexName) nameInput.value?.focus()
      else if (i === 0) editor.value?.querySelector<HTMLInputElement>('[aria-label="索引编码"]')?.focus()
    })
    return false
  }
  return true
}
function jump(target: number) {
  if (saving.value || target === step.value) return
  if (!editing && target > step.value && !validateThrough(target - 1)) return
  error.value = ''
  step.value = target
  reached.value = Math.max(reached.value, target)
  void nextTick(focusStep)
}

async function loadProjects() {
  if (props.project || initial || !sessionAllows(PLATFORM_PERMISSION_READ) || loadingProjects.value) return
  loadingProjects.value = true
  projectsFailed.value = false
  try {
    const { data } = await getScanProjects({}, { errorFeedback: 'local' })
    const codes = data.flatMap(row => row.projectCode || []).filter(code => indexAccess(code, true) && indexAccess(code))
    projects.value = [...new Set([...projects.value, ...codes])]
  } catch { projectsFailed.value = true } finally { loadingProjects.value = false }
}

// 同步和检索也可能刷新时间戳。只比较编辑依赖的定义，不将运行统计当作编辑冲突。
function definitionChanged(before: BizIndex, latest: BizIndex) {
  const keys: (keyof BizIndex)[] = [
    'id', 'status', 'projectCode', 'projectId', 'tenantId', 'indexName', 'indexCode', 'sourceSystem', 'textTemplate',
    'fieldSchema', 'embeddingModelInstanceId', 'rerankModelInstanceId', 'remark', 'sdkWriteEnabled', 'sdkSearchEnabled',
  ]
  return keys.some(key => before[key] !== latest[key])
}

async function submit(approved = false) {
  if (saving.value || !writable.value || disposed) return
  if (approved && !confirming.value) return
  confirming.value = false
  error.value = ''
  if (!validateThrough(2)) return
  if (editing && (enablingWrite.value || enablingSearch.value) && !approved) {
    confirming.value = true
    return
  }
  const payload: BizIndexForm = {
    ...form,
    sourceSystem: source.value,
    fieldSchema: JSON.stringify({ fields: fields.value.map(f => ({ ...f, label: f.label || f.name })) }),
    tenantId: form.tenantId || 'default',
    rerankModelInstanceId: form.rerankModelInstanceId || null,
  }
  saving.value = true
  try {
    if (initial) {
      const { data } = await getBizIndexDetail(initial.indexCode)
      if (disposed || !writable.value) return
      if (!data || definitionChanged(initial, data)) {
        throw new Error('索引已变更。请保留需要的修改，关闭后刷新索引再编辑。')
      }
      await updateBizIndex(initial.indexCode, {
        ...payload,
        expectedSdkWriteEnabled: initial.sdkWriteEnabled === true,
        expectedSdkSearchEnabled: initial.sdkSearchEnabled === true,
      })
    } else {
      await createBizIndex(payload)
    }
    if (disposed) return
    saved.value = true
    ElMessage.success(initial ? '索引设置已保存' : '索引已创建')
    emit('saved', payload)
  } catch (e) {
    if (!disposed) error.value = errorText(e)
  } finally { saving.value = false }
}

async function canLeave() {
  if (saving.value && !saved.value) return false
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm('关闭后会丢失未保存的字段与配置。', '放弃修改？', {
      confirmButtonText: '放弃修改', cancelButtonText: '继续编辑',
    })
    return !disposed
  } catch { return false }
}
async function closeDialog() {
  if (await canLeave()) emit('close')
}
function protect(event: BeforeUnloadEvent) {
  if (dirty.value || saving.value) { event.preventDefault(); event.returnValue = '' }
}
onBeforeRouteLeave(canLeave)
onBeforeRouteUpdate(canLeave)
onMounted(() => {
  void loadProjects()
  window.addEventListener('beforeunload', protect)
})
onBeforeUnmount(() => {
  disposed = true
  window.removeEventListener('beforeunload', protect)
})
</script>

<style scoped lang="scss">
.editor-heading, .source, .steps, .steps button, .access-head, .access-head strong, .expand, .editor-footer, .buttons, .review {
  display: flex; align-items: center; gap: 8px;
}
.editor-heading { flex-wrap: wrap; gap: 8px 18px; }
.editor-heading h2 { margin: 0; font-size: 18px; overflow-wrap: anywhere; }
.source { min-width: 0; padding: 4px 10px; font-size: 12px; background: var(--surface-reading-stripe); color: var(--text-secondary); border-radius: 7px; gap: 6px; white-space: nowrap; }
.source b { color: var(--text-primary); font-weight: 550; white-space: normal; overflow-wrap: anywhere; }
.editor { color: var(--text-primary); font-size: 14px; }
.steps { margin: 0 auto 24px; max-width: 660px; gap: 16px; }
.steps button, .expand { cursor: pointer; background: none; font: inherit; padding: 0; border: 0; color: var(--text-secondary); }
.steps button { font-weight: 550; white-space: nowrap; }
.steps button:not(:last-child) { flex: 1; }
.steps button:not(:last-child)::after { content: ''; height: 1px; background: var(--border-readable); flex: 1; margin-left: 8px; }
.steps button span { display: grid; width: 28px; height: 28px; border-radius: 50%; place-items: center; border: 1px solid var(--border-readable); font-size: 13px; font-weight: 600; }
.steps button[aria-current], .steps button:enabled:hover, .steps button.done { color: var(--brand-on-surface); }
.steps button[aria-current] span { background: var(--el-color-primary); color: var(--text-on-brand); border-color: transparent; }
.steps button.done span { background: var(--surface-reading-current); border-color: transparent; }
.steps button:disabled { color: var(--text-muted); cursor: default; }
button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 3px; border-radius: 4px; }
.grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px 20px; }
.grid :deep(.el-form-item) { min-width: 0; margin-bottom: 0; }
.editor :deep(.el-form-item__label) { font-weight: 550; color: var(--text-primary); margin-bottom: 7px; }
.editor :deep(.el-form-item__content) { min-width: 0; }
.grid :deep(.el-select__wrapper), .grid :deep(.el-input__wrapper) { min-height: 38px; }
.editor p, .review, .editor-footer > span { margin: 0; font-size: 13px; line-height: 1.65; color: var(--text-secondary); overflow-wrap: anywhere; }
.editor .hint { font-size: 12px; margin-top: 6px; }
.editor .notice { color: var(--status-warning); margin: 12px 0; }
.access { margin-top: 20px; padding: 15px 18px; background: var(--surface-reading-header); border: 1px solid var(--border-divider); border-radius: 12px; }
.access-head { gap: 10px; flex-wrap: wrap; }
.access-head .el-icon { color: var(--brand-on-surface); font-size: 17px; }
.access-head span { font-size: 12px; color: var(--brand-on-surface); background: var(--surface-reading-hover); padding: 3px 8px; border-radius: 6px; }
.expand { margin-left: auto; color: var(--brand-on-surface); gap: 4px; font-size: 13px; }
.expand .el-icon { font-size: 14px; }
.editor .grant-note { margin-top: 7px; }
.advanced { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin-top: 14px; border-top: 1px solid var(--border-divider); padding-top: 12px; }
.advanced :deep(.el-checkbox) { white-space: normal; height: auto; line-height: 1.6; margin-right: 0; }
.advanced small { margin-left: 6px; font-size: 12px; color: var(--text-secondary); font-weight: 400; }
.review { flex-wrap: wrap; gap: 4px 16px; margin-top: 16px; }
.editor-footer { width: 100%; flex-wrap: wrap; gap: 8px 18px; justify-content: flex-end; }
.editor-footer > span { margin-right: auto; flex: 1 1 200px; text-align: left; }
.editor-footer [role=alert] { color: var(--status-danger); }
.buttons { gap: 12px; }
@media (max-width: 680px) {
  .grid, .advanced { grid-template-columns: minmax(0, 1fr); gap: 12px; }
  .steps { gap: 6px; margin-bottom: 18px; }
  .steps button { gap: 4px; font-size: 13px; }
  .steps button:not(:last-child)::after { margin-left: 2px; }
  .steps button span { width: 22px; height: 22px; font-size: 12px; }
  .access { padding: 12px; }
  .editor-footer .scope-note { display: none; }
  .buttons { gap: 8px; }
  .buttons :deep(.el-button) { padding-inline: 12px; }
}
@media (max-width: 370px) {
  .steps button { font-size: 12px; }
  .steps button span { width: 18px; height: 18px; }
  .buttons :deep(.el-button) { padding-inline: 8px; }
}
</style>
