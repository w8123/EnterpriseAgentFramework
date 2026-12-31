<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { Delete, Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { isBusinessPageUrl } from '@/utils/businessPageUrl'
import type {
  ManualProjectPageRequest,
  PageActionInput,
  ProjectPage,
  ProjectPageAction,
} from '@/types/pageWorkbench'

interface ManualActionForm {
  localId: number
  actionKey: string
  title: string
  description: string
  riskLevel: 'READ' | 'WRITE' | 'IRREVERSIBLE' | ''
  confirmRequired: boolean
  permissionKey: string
  implementationRef: string
  inputSchema: string
  outputSchema: string
  sampleArgs: string
}

const props = defineProps<{
  projectId: number
  modules: { moduleKey: string; name: string }[]
  initialModuleKey?: string
  page?: ProjectPage | null
  submitting?: boolean
}>()

const emit = defineEmits<{
  submit: [request: ManualProjectPageRequest]
  cancel: []
}>()

const supplemental = computed(() => Boolean(props.page && props.page.sourceType !== 'MANUAL'))
const form = reactive({
  primaryModuleKey: '',
  pageKey: '',
  moduleKey: '',
  moduleName: '',
  name: '',
  description: '',
  routePattern: '',
  businessPageUrl: '',
  componentPath: '',
  actions: [] as ManualActionForm[],
})
let actionSequence = 0

watch(
  () => props.page,
  (page) => reset(page || null),
  { immediate: true },
)

function reset(page: ProjectPage | null) {
  Object.assign(form, {
    primaryModuleKey: page ? '' : props.modules.find(m => m.moduleKey === props.initialModuleKey)?.moduleKey ?? '',
    pageKey: page?.pageKey || '',
    moduleKey: page?.moduleKey || '',
    moduleName: page?.moduleName || '',
    name: page?.name || '',
    description: page?.description || '',
    routePattern: page?.routePattern || '',
    businessPageUrl: page?.businessPageUrl || '',
    componentPath: page?.componentPath || '',
    actions: (page?.actions || [])
      .filter((action) => action.sourceType === 'MANUAL')
      .map(toActionForm),
  })
}

function toActionForm(action: ProjectPageAction): ManualActionForm {
  return {
    localId: ++actionSequence,
    actionKey: action.actionKey,
    title: action.title,
    description: action.description || '',
    riskLevel: normalizeRisk(action.riskLevel),
    confirmRequired: action.confirmRequired,
    permissionKey: action.permissionKey || '',
    implementationRef: action.implementationRef || '',
    inputSchema: prettyJson(action.inputSchema),
    outputSchema: prettyJson(action.outputSchema),
    sampleArgs: prettyJson(action.sampleArgs),
  }
}

function normalizeRisk(value?: string): ManualActionForm['riskLevel'] {
  if (value === 'READ' || value === 'READ_ONLY') return 'READ'
  return value === 'WRITE' || value === 'IRREVERSIBLE' ? value : ''
}

function addAction() {
  form.actions.push({
    localId: ++actionSequence,
    actionKey: '',
    title: '',
    description: '',
    riskLevel: 'READ',
    confirmRequired: false,
    permissionKey: '',
    implementationRef: '',
    inputSchema: '{\n  "type": "object",\n  "properties": {}\n}',
    outputSchema: '{\n  "type": "object",\n  "properties": {}\n}',
    sampleArgs: '{}',
  })
}

function removeAction(index: number) {
  form.actions.splice(index, 1)
}

function submit() {
  if (!form.pageKey.trim() || !form.name.trim()) {
    ElMessage.warning('请填写页面键和页面名称')
    return
  }
  if (!supplemental.value && form.businessPageUrl.trim() && !isBusinessPageUrl(form.businessPageUrl)) {
    ElMessage.warning('业务页面地址必须是可直接打开的 http:// 或 https:// 绝对地址')
    return
  }
  const actionKeys = new Set<string>()
  let actions: PageActionInput[]
  try {
    actions = form.actions.map((action, index) => {
      const label = `第 ${index + 1} 个页面操作`
      const actionKey = action.actionKey.trim()
      if (!actionKey || !action.title.trim()) {
        throw new Error(`${label}需要填写操作键和名称`)
      }
      if (props.page?.actions.some(item => item.actionKey === actionKey && item.sourceType !== 'MANUAL')) {
        throw new Error(`操作键 ${actionKey} 已由其他来源登记，请在原项目修改或换一个键`)
      }
      if (actionKeys.has(actionKey)) {
        throw new Error(`页面操作键重复：${actionKey}`)
      }
      if (!action.riskLevel) throw new Error(`${label}需要明确选择风险级别`)
      actionKeys.add(actionKey)
      return {
        actionKey,
        title: action.title.trim(),
        description: textOrUndefined(action.description),
        actionType: 'PAGE_ACTION',
        riskLevel: action.riskLevel,
        confirmRequired: action.confirmRequired,
        permissionKey: textOrUndefined(action.permissionKey),
        implementationRef: textOrUndefined(action.implementationRef),
        inputSchema: parseObject(action.inputSchema, `${label}的输入 Schema`),
        outputSchema: parseObject(action.outputSchema, `${label}的输出 Schema`),
        sampleArgs: parseObject(action.sampleArgs, `${label}的示例参数`),
      }
    })
  } catch (error) {
    ElMessage.warning((error as Error).message)
    return
  }

  emit('submit', {
    projectId: props.projectId,
    expectedPageId: props.page?.id,
    primaryModuleKey: props.page ? undefined : textOrUndefined(form.primaryModuleKey),
    pageKey: form.pageKey.trim(),
    moduleKey: textOrUndefined(form.moduleKey),
    moduleName: textOrUndefined(form.moduleName),
    name: form.name.trim(),
    description: textOrUndefined(form.description),
    routePattern: textOrUndefined(form.routePattern),
    businessPageUrl: textOrUndefined(form.businessPageUrl),
    componentPath: textOrUndefined(form.componentPath),
    actions,
  })
}

function parseObject(value: string, label: string): Record<string, unknown> {
  let parsed: unknown
  try {
    parsed = JSON.parse(value || '{}')
  } catch {
    throw new Error(`${label}不是有效 JSON`)
  }
  if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') {
    throw new Error(`${label}必须是 JSON 对象`)
  }
  return parsed as Record<string, unknown>
}

function prettyJson(value: unknown) {
  return JSON.stringify(value && typeof value === 'object' ? value : {}, null, 2)
}

function textOrUndefined(value: string) {
  return value.trim() || undefined
}

</script>

<template>
  <section class="page-source-pane manual-page-editor">
    <el-form class="page-source-form" label-position="top">
      <el-alert v-if="supplemental" :title="`${page?.name} · ${page?.pageKey}`" description="页面契约由原项目维护，这里只保存手动补充的动作。" type="info" :closable="false" />
      <div v-if="!supplemental" class="form-grid form-grid--two">
        <el-form-item label="页面键" required>
          <el-input
            v-model="form.pageKey"
            :disabled="Boolean(page)"
            placeholder="例如 order.detail"
          />
        </el-form-item>
        <el-form-item label="页面名称" required>
          <el-input v-model="form.name" placeholder="例如 订单详情" />
        </el-form-item>
        <el-form-item v-if="!page" label="主归属">
          <el-select v-model="form.primaryModuleKey" clearable filterable placeholder="未归类">
            <el-option v-for="mod in modules" :key="mod.moduleKey" :value="mod.moduleKey" :label="mod.name" />
          </el-select>
        </el-form-item>
        <el-form-item label="路由">
          <el-input v-model="form.routePattern" placeholder="/orders/:id" />
        </el-form-item>
        <el-form-item label="业务页面地址">
          <el-input
            v-model="form.businessPageUrl"
            placeholder="http://localhost:9200/orders/123"
          />
          <small>浏览器可直接打开的完整地址；不要填写业务系统后端地址或网关地址。</small>
        </el-form-item>
        <el-form-item label="入口组件">
          <el-input v-model="form.componentPath" placeholder="src/views/order/Detail.vue" />
        </el-form-item>
      </div>
      <el-form-item v-if="!supplemental" label="页面说明">
        <el-input
          v-model="form.description"
          type="textarea"
          :rows="2"
          placeholder="这个页面解决什么业务问题"
        />
      </el-form-item>

      <div class="manual-action-heading">
        <div>
          <strong>手动声明的页面操作</strong>
          <small>只维护手动添加的操作；SDK 同步和 AI 扫描结果不会被覆盖。</small>
        </div>
        <el-button :icon="Plus" @click="addAction">添加操作</el-button>
      </div>

      <div v-if="form.actions.length" class="manual-action-list">
        <article
          v-for="(action, index) in form.actions"
          :key="action.localId"
          class="manual-action-editor"
        >
          <header>
            <strong>{{ action.title || `页面操作 ${index + 1}` }}</strong>
            <el-button
              text
              type="danger"
              :icon="Delete"
              @click="removeAction(index)"
            >
              移除
            </el-button>
          </header>
          <div class="form-grid form-grid--two">
            <el-form-item label="操作键" required>
              <el-input v-model="action.actionKey" placeholder="例如 getPageState" />
            </el-form-item>
            <el-form-item label="操作名称" required>
              <el-input v-model="action.title" placeholder="例如 读取页面状态" />
            </el-form-item>
            <el-form-item label="风险级别">
              <el-select placeholder="请选择风险级别" v-model="action.riskLevel">
                <el-option label="只读" value="READ" />
                <el-option label="写入" value="WRITE" />
                <el-option label="不可逆" value="IRREVERSIBLE" />
              </el-select>
            </el-form-item>
            <el-form-item label="权限键">
              <el-input v-model="action.permissionKey" placeholder="可选" />
            </el-form-item>
          </div>
          <el-form-item label="操作说明">
            <el-input v-model="action.description" placeholder="说明动作边界和可见结果" />
          </el-form-item>
          <div class="manual-action-options">
            <el-switch v-model="action.confirmRequired" />
            <span>执行前需要用户确认</span>
          </div>
          <el-form-item label="业务系统实现位置">
            <el-input
              v-model="action.implementationRef"
              placeholder="例如 src/views/order/Detail.vue#registerAction"
            />
          </el-form-item>
          <el-collapse>
            <el-collapse-item title="输入、输出与示例参数" name="contract">
              <div class="manual-action-contracts">
                <el-form-item label="输入 Schema">
                  <el-input v-model="action.inputSchema" type="textarea" :rows="6" />
                </el-form-item>
                <el-form-item label="输出 Schema">
                  <el-input v-model="action.outputSchema" type="textarea" :rows="6" />
                </el-form-item>
                <el-form-item label="示例参数">
                  <el-input v-model="action.sampleArgs" type="textarea" :rows="4" />
                </el-form-item>
              </div>
            </el-collapse-item>
          </el-collapse>
        </article>
      </div>
      <div v-else class="manual-action-empty">
        {{ supplemental ? '还没有手动动作，可点「添加操作」补充。' : '暂无手动操作。可先保存页面，稍后再补充操作。' }}
      </div>
    </el-form>

    <footer class="page-source-pane__footer">
      <p v-if="!supplemental">{{ page ? '保存后更新当前页面目录。' : '适合动态路由、外部页面或少量特殊页面。' }}</p>
      <div class="page-source-pane__actions">
        <el-button :disabled="submitting" @click="emit('cancel')">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">
          {{ supplemental ? '保存手动动作' : page ? '保存页面和操作' : '添加页面' }}
        </el-button>
      </div>
    </footer>
  </section>
</template>

<style scoped>
.page-source-pane {
  display: flex;
  box-sizing: border-box;
  min-height: 0;
  flex-direction: column;
  gap: var(--layout-section-gap);
  padding: var(--layout-panel-padding);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  box-shadow: var(--inner-highlight);
}

.page-source-form .el-form-item {
  margin-bottom: 16px;
}

.page-source-form > .el-form-item:last-of-type {
  margin-bottom: 14px;
}

.page-source-pane__footer {
  display: flex;
  min-width: 0;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  margin-top: auto;
  padding-top: 16px;
  border-top: 1px solid var(--border-divider);
}

.page-source-pane__footer p {
  min-width: 0;
  margin: 0;
  color: var(--text-muted);
  font-size: 0.76rem;
  line-height: 1.5;
}

.page-source-pane__actions {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 8px;
}

.page-source-pane__actions .el-button--primary {
  min-width: 142px;
}

.manual-page-editor {
  max-height: min(68vh, 720px);
  overflow-y: auto;
}

.manual-action-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-top: 4px;
}

.manual-action-heading > div {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 3px;
}

.manual-action-heading strong {
  color: var(--text-primary);
  font-size: 0.9rem;
}

.manual-action-heading small,
.manual-action-empty {
  color: var(--text-muted);
  font-size: 0.74rem;
}

.manual-action-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.manual-action-editor {
  padding: 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--surface-solid-control) 58%, transparent);
}

.manual-action-editor > header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.manual-action-editor .el-form-item {
  margin-bottom: 12px;
}

.manual-action-options {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 12px;
  color: var(--text-secondary);
  font-size: 0.78rem;
}

.manual-action-contracts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 12px;
}

.manual-action-contracts .el-form-item:last-child {
  grid-column: 1 / -1;
}

.manual-action-empty {
  padding: 18px;
  border: 1px dashed var(--border-subtle);
  border-radius: var(--radius-md);
  text-align: center;
}

.form-grid {
  display: grid;
  gap: 0 14px;
}

.form-grid--two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.form-grid .el-select {
  width: 100%;
}

@media (max-width: 720px) {
  .page-source-pane {
    min-height: 0;
    padding: 18px;
  }

  .page-source-pane__footer {
    align-items: stretch;
    flex-direction: column;
  }

  .page-source-pane__actions {
    width: 100%;
  }

  .page-source-pane__actions .el-button {
    min-width: 0;
    flex: 1;
  }

  .form-grid--two {
    grid-template-columns: 1fr;
  }
}
</style>
