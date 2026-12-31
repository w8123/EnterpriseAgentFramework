<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { MagicStick } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import {
  deleteActivityInsight,
  generateActivityInsights,
  getActivityInsights,
  updateActivityInsight,
} from '@/api/mcp'
import { getModelInstances } from '@/api/model'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import type { ActivityInsight, ActivityInsightStatus } from '@/types/mcp'
import type { ModelInstance } from '@/types/model'
import { insightEvidence, insightStatusLabels } from './activityView'
import { formatCount } from './aiUsageView'
import { usageError as message } from './useUsageReport'
import { PLATFORM_PERMISSION_MODEL_READ } from '@/auth/platformAccess'
import { canUseProjectPermission } from './usageAccess'

const props = defineProps<{ days: number; projectCode: string; canManage: boolean; refreshVersion?: number }>()
// 组件以项目为 key。离开项目后，不再显示上一项目的异步反馈。
let insightSequence = 0
let disposed = false
const insights = ref<ActivityInsight[]>([])
const insightsLoading = ref(false)
const insightError = ref('')
const generating = ref(false)
const generationNotice = ref('')
const models = ref<ModelInstance[]>([])
const modelId = ref('')
const drafts = ref<Record<number, string>>({})
const titleDrafts = ref<Record<number, string>>({})
const adviceDrafts = ref<Record<number, string>>({})
const editingTextId = ref<number | null>(null)
const savingId = ref<number | null>(null)
const deletingId = ref<number | null>(null)

const flows = computed(() => insights.value.filter((item) => item.kind === 'FLOW'))
const pitfalls = computed(() => insights.value.filter((item) => item.kind === 'PITFALL'))
const recommendedCount = computed(() => insights.value.filter((item) => item.status === 'RECOMMENDED').length)

const busy = computed(
  () => generating.value || insightsLoading.value || savingId.value != null || deletingId.value != null,
)
const dirty = computed(() => insights.value.some(hasTextEdits))

async function loadInsights() {
  const current = ++insightSequence
  insights.value = []
  insightError.value = ''
  generationNotice.value = ''
  insightsLoading.value = true
  generating.value = false
  try {
    const { data } = await getActivityInsights(props.projectCode)
    if (current !== insightSequence) return
    insights.value = data
    resetDrafts()
  } catch (error) {
    if (current === insightSequence) insightError.value = message(error)
  } finally {
    if (current === insightSequence) insightsLoading.value = false
  }
}

async function loadModels() {
  if (!props.canManage || !canUseProjectPermission(PLATFORM_PERMISSION_MODEL_READ, props.projectCode)) return
  try {
    // 模型目录按项目精确匹配。可查看全局模型时保留共享选项，再过滤其他系统的私有模型。
    const shared = canUseProjectPermission(PLATFORM_PERMISSION_MODEL_READ)
    const { data } = await getModelInstances({ modelType: 'LLM', projectCode: shared ? undefined : props.projectCode })
    if (disposed) return
    models.value = normalizeActiveModelInstances(data, 'LLM').filter(
      (model) =>
        (!model.projectCode || model.projectCode === props.projectCode) &&
        canUseProjectPermission(PLATFORM_PERMISSION_MODEL_READ, model.projectCode),
    )
  } catch {
    models.value = []
  }
}

function resetDrafts() {
  drafts.value = Object.fromEntries(insights.value.map((item) => [item.id, item.shortcutPrompt ?? '']))
  titleDrafts.value = Object.fromEntries(insights.value.map((item) => [item.id, item.title ?? '']))
  adviceDrafts.value = Object.fromEntries(insights.value.map((item) => [item.id, item.advice ?? '']))
  editingTextId.value = null
}

function hasTextEdits(item: ActivityInsight) {
  return (
    (drafts.value[item.id] ?? '') !== (item.shortcutPrompt ?? '') ||
    (titleDrafts.value[item.id] ?? '') !== (item.title ?? '') ||
    (adviceDrafts.value[item.id] ?? '') !== (item.advice ?? '')
  )
}

async function generate() {
  if (!props.canManage || busy.value || dirty.value || disposed) return
  if (modelId.value && !models.value.some(model => model.id === modelId.value
      && canUseProjectPermission(PLATFORM_PERMISSION_MODEL_READ, model.projectCode))) {
    insightError.value = '所选模型已不可用，请重新选择或清空选择'
    return
  }
  const current = ++insightSequence
  generating.value = true
  generationNotice.value = ''
  insightError.value = ''
  try {
    const { data } = await generateActivityInsights(props.projectCode, {
      days: Math.max(props.days, 30),
      modelInstanceId: modelId.value || undefined,
    })
    if (current !== insightSequence) return
    insights.value = data.insights
    resetDrafts()
    const baseNotice =
      data.notice ||
      (data.flows + data.pitfalls
        ? `分析了 ${formatCount(data.events)} 条操作、${formatCount(data.sessions)} 段使用过程，找到 ${data.flows} 个常用流程、${data.pitfalls} 个易错步骤。`
        : '操作记录还不够多，没有找到重复出现的流程或经常失败的步骤。')
    generationNotice.value = data.truncated
      ? `${baseNotice}（记录过多，仅分析了最近的 ${formatCount(data.events)} 条）`
      : baseNotice
  } catch (error) {
    if (current === insightSequence) insightError.value = message(error)
  } finally {
    if (current === insightSequence) generating.value = false
  }
}

async function setStatus(item: ActivityInsight, status: ActivityInsightStatus) {
  if (!props.canManage || busy.value || disposed) return
  insightError.value = ''
  const project = props.projectCode
  savingId.value = item.id
  try {
    const payload: { status: ActivityInsightStatus; shortcutPrompt: string; title?: string; advice?: string } = {
      status,
      shortcutPrompt: drafts.value[item.id] ?? item.shortcutPrompt ?? '',
    }
    const editedTitle = titleDrafts.value[item.id]
    if (editedTitle !== undefined && editedTitle !== (item.title ?? '')) {
      payload.title = editedTitle
    }
    const editedAdvice = adviceDrafts.value[item.id]
    if (editedAdvice !== undefined && editedAdvice !== (item.advice ?? '')) {
      payload.advice = editedAdvice
    }
    const { data } = await updateActivityInsight(project, item.id, payload)
    if (disposed) return
    insights.value = insights.value.map((row) => (row.id === item.id ? data : row))
    drafts.value[item.id] = data.shortcutPrompt ?? ''
    titleDrafts.value[item.id] = data.title ?? ''
    adviceDrafts.value[item.id] = data.advice ?? ''
    if (editingTextId.value === item.id) editingTextId.value = null
    ElMessage.success(status === 'RECOMMENDED' ? '已推荐给员工，员工在对应页面打开 AI 助手就能看到' : '已更新')
  } catch (error) {
    if (!disposed) insightError.value = message(error)
  } finally {
    savingId.value = null
  }
}

async function removeInsight(item: ActivityInsight) {
  if (!props.canManage || busy.value || disposed) return
  insightError.value = ''
  const project = props.projectCode
  deletingId.value = item.id
  try {
    const confirmed = await ElMessageBox.confirm(
      `删除「${item.title}」？删除后员工将无法再看到这条推荐。`,
      '删除归纳结果',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
      },
    ).then(
      () => true,
      () => false,
    )
    if (!confirmed || disposed || !props.canManage) return
    await deleteActivityInsight(project, item.id)
    if (disposed) return
    insights.value = insights.value.filter((row) => row.id !== item.id)
    ElMessage.success('已删除该条归纳')
  } catch (error) {
    if (!disposed) insightError.value = message(error)
  } finally {
    deletingId.value = null
  }
}

watch(
  () => props.refreshVersion,
  () => {
    if (!busy.value && !dirty.value) void loadInsights()
  },
  { immediate: true },
)
void loadModels()
onBeforeUnmount(() => {
  disposed = true
  ++insightSequence
})
</script>

<template>
  <div class="usage-insights">
    <div class="insight-toolbar">
      <LiquidGlassSelect
        v-model="modelId"
        :disabled="!canManage || busy"
        clearable
        filterable
        class="insight-model"
        placeholder="不用模型（只用程序统计）"
        dropdown-title="归纳用的模型"
        aria-label="归纳用的模型"
      >
        <el-option v-for="model in models" :key="model.id" :label="model.name" :value="model.id" />
      </LiquidGlassSelect>
      <LiquidGlassButton
        type="primary"
        :icon="MagicStick"
        :loading="generating"
        :disabled="!canManage || busy || dirty"
        :title="canManage ? '' : '需要管理人员权限'"
        @click="generate"
      >
        {{ insights.length ? '重新归纳' : '开始归纳' }}
      </LiquidGlassButton>
      <span class="insight-hint">
        分析近 {{ Math.max(days, 30) }} 天的操作。已推荐 {{ recommendedCount }} 条，员工在对应页面打开 AI
        助手时会看到。
      </span>
    </div>
    <div v-if="dirty" class="insight-hint">
      文案尚未保存，刷新时会保留本次编辑。
      <LiquidGlassButton link :disabled="busy" @click="resetDrafts">放弃修改</LiquidGlassButton>
    </div>
    <LiquidGlassNotice v-if="insightError" type="error" title="归纳操作失败" :description="insightError">
      <template v-if="!insights.length" #actions>
        <LiquidGlassButton @click="loadInsights">重新加载</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>
    <LiquidGlassNotice v-else-if="generationNotice" type="info" title="归纳完成" :description="generationNotice" />
    <div
      v-if="insightsLoading"
      v-loading="true"
      class="activity-loading"
      role="status"
      aria-label="正在加载归纳结果"
    />
    <LiquidGlassEmptyState
      v-else-if="!insights.length && !insightError"
      compact
      :icon="MagicStick"
      title="还没有归纳结果"
      description="程序会统计重复流程和常见失败。选择模型后，还会用它生成说明。"
    />
    <div v-else-if="insights.length" class="insight-groups">
      <section
        v-for="group in [
          {
            key: 'FLOW',
            title: '常用流程',
            items: flows,
            hint: '员工经常连着做的几步操作。推荐后，员工可以一键让助手代办。',
          },
          {
            key: 'PITFALL',
            title: '易错步骤',
            items: pitfalls,
            hint: '经常失败的操作。推荐后，员工在这个页面会看到提醒。',
          },
        ]"
        :key="group.key"
        class="insight-group"
      >
        <header>
          <h3>
            {{ group.title }}
            <span class="tab-count">{{ group.items.length }}</span>
          </h3>
          <p>{{ group.hint }}</p>
        </header>
        <p v-if="!group.items.length" class="muted">暂时没有。</p>
        <article
          v-for="item in group.items"
          :key="item.id"
          class="insight-card"
          :class="`is-${item.status.toLowerCase()}`"
        >
          <div class="insight-card__title">
            <strong>{{ item.title }}</strong>
            <span class="insight-status">{{ insightStatusLabels[item.status] }}</span>
            <span v-if="item.generatedBy === 'AI'" class="insight-source">AI 写的说明</span>
          </div>
          <p v-if="item.summary" class="insight-summary">{{ item.summary }}</p>
          <ol v-if="item.kind === 'FLOW'" class="insight-steps">
            <li v-for="step in item.steps" :key="step.operationKey" :title="step.operationKey">
              {{ step.name || step.operationKey }}
            </li>
          </ol>
          <p v-if="item.advice" class="insight-advice">
            <span>建议</span>
            {{ item.advice }}
          </p>
          <p class="insight-evidence">
            {{ insightEvidence(item) }}
            <template v-if="item.pagePaths.length">· 页面 {{ item.pagePaths.join('、') }}</template>
            <template v-if="item.status === 'RECOMMENDED'">· 员工点过 {{ item.usedCount }} 次</template>
          </p>
          <label class="insight-prompt">
            <span>员工点快捷操作时填入输入框的话（点击不会直接发送）</span>
            <LiquidGlassInput
              v-model="drafts[item.id]"
              type="textarea"
              :rows="2"
              :disabled="!canManage || busy"
              maxlength="200"
              placeholder="例如：帮我新增一个客户（填写客户名称）"
            />
          </label>
          <div v-if="editingTextId === item.id" class="insight-edit-fields">
            <label class="insight-prompt">
              <span>标题</span>
              <LiquidGlassInput v-model="titleDrafts[item.id]" :disabled="!canManage || busy" maxlength="120" />
            </label>
            <label class="insight-prompt">
              <span>给员工的提醒 / 建议</span>
              <LiquidGlassInput
                v-model="adviceDrafts[item.id]"
                type="textarea"
                :rows="2"
                :disabled="!canManage || busy"
                maxlength="400"
              />
            </label>
          </div>
          <div v-if="canManage" class="insight-actions">
            <LiquidGlassButton
              v-if="item.status !== 'RECOMMENDED'"
              type="primary"
              :loading="savingId === item.id"
              :disabled="busy"
              @click="setStatus(item, 'RECOMMENDED')"
            >
              推荐给员工
            </LiquidGlassButton>
            <LiquidGlassButton
              v-else-if="hasTextEdits(item)"
              type="primary"
              :loading="savingId === item.id"
              :disabled="busy"
              @click="setStatus(item, 'RECOMMENDED')"
            >
              保存修改
            </LiquidGlassButton>
            <LiquidGlassButton :disabled="busy" @click="editingTextId = editingTextId === item.id ? null : item.id">
              {{ editingTextId === item.id ? '收起文案编辑' : '编辑文案' }}
            </LiquidGlassButton>
            <LiquidGlassButton
              v-if="item.status !== 'DISMISSED'"
              :loading="savingId === item.id"
              :disabled="busy"
              @click="setStatus(item, 'DISMISSED')"
            >
              {{ item.status === 'RECOMMENDED' ? '停止推荐' : '不推荐' }}
            </LiquidGlassButton>
            <LiquidGlassButton
              v-else
              :loading="savingId === item.id"
              :disabled="busy"
              @click="setStatus(item, 'SUGGESTED')"
            >
              恢复待定
            </LiquidGlassButton>
            <LiquidGlassButton :loading="deletingId === item.id" :disabled="busy" @click="removeInsight(item)">
              删除
            </LiquidGlassButton>
          </div>
        </article>
      </section>
    </div>
  </div>
</template>

<style scoped lang="scss">
.usage-insights {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--layout-section-gap);
}
.activity-loading {
  min-height: 160px;
}
.insight-hint,
.insight-group header p {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-secondary);
}
.muted {
  color: var(--text-muted);
  font-size: 13px;
}
.insight-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.insight-model {
  width: min(280px, 100%);
}
.insight-groups {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 320px), 1fr));
  gap: 16px;
  align-items: start;
}
.insight-group {
  display: grid;
  gap: 10px;
  min-width: 0;
  h3 {
    margin: 0 0 2px;
    font-size: 15px;
    color: var(--text-primary);
  }
}
.tab-count {
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 500;
}
.insight-card {
  display: grid;
  gap: 8px;
  padding: 12px 14px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;
  min-width: 0;
  &.is-recommended {
    border-color: var(--el-color-primary-light-5);
  }
  &.is-dismissed {
    opacity: 0.65;
  }
}
.insight-card__title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  strong {
    color: var(--text-primary);
    font-size: 14px;
  }
}
.insight-status,
.insight-source {
  font-size: 12px;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--surface-reading-hover);
  color: var(--text-secondary);
}
.is-recommended .insight-status {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}
.insight-summary,
.insight-evidence,
.insight-advice {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-secondary);
  overflow-wrap: anywhere;
}
.insight-evidence {
  color: var(--text-muted);
  font-size: 12px;
}
.insight-advice span {
  margin-right: 6px;
  color: var(--el-color-warning);
  font-weight: 600;
}
.insight-steps {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
  counter-reset: step;
  li {
    counter-increment: step;
    font-size: 12px;
    padding: 3px 10px;
    border-radius: 999px;
    background: var(--surface-reading-hover);
    color: var(--text-primary);
    &::before {
      content: counter(step) '. ';
      color: var(--text-muted);
    }
  }
}
.insight-prompt {
  display: grid;
  gap: 4px;
  span {
    font-size: 12px;
    color: var(--text-muted);
  }
}
.insight-edit-fields {
  display: grid;
  gap: 8px;
}
.insight-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
</style>
