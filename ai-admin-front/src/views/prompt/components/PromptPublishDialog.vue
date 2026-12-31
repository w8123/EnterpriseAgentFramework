<template>
  <AppDialog
    v-model="visible"
    :title="seedVersion ? `发布新版本 · ${seedVersion.promptKey}` : '新建提示词模板'"
    width="min(760px, calc(100vw - 32px))"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
  >
    <el-form label-position="top" class="prompt-publish-form">
      <div class="prompt-publish-grid two">
        <el-form-item label="模板标识（promptKey）" required>
          <LiquidGlassInput
            v-model="form.promptKey"
            :disabled="Boolean(seedVersion)"
            placeholder="小写字母开头，如 order_refund_summary"
          />
        </el-form-item>
        <el-form-item label="显示名称" required>
          <LiquidGlassInput
            v-model="form.name"
            placeholder="如 售后退款摘要提示词"
          />
        </el-form-item>
      </div>

      <div class="prompt-publish-grid two">
        <el-form-item label="推荐模型别名（可选）">
          <LiquidGlassInput
            v-model="form.modelAlias"
            placeholder="SDK 资源授权中的模型别名，如 customer-service"
          />
        </el-form-item>
        <el-form-item label="发布后自动绑定环境标签">
          <el-select
            v-model="form.labels"
            multiple
            filterable
            allow-create
            default-first-option
            placeholder="选择或输入环境标签（如 staging / production）"
            style="width: 100%"
          >
            <el-option label="staging（预发验证）" value="staging" />
            <el-option label="canary（灰度流量）" value="canary" />
            <el-option label="production（生产线上）" value="production" />
          </el-select>
        </el-form-item>
      </div>

      <el-form-item label="模板说明">
        <LiquidGlassInput
          v-model="form.description"
          placeholder="说明该提示词适用的业务场景、输入变量含义与预期输出"
        />
      </el-form-item>

      <el-form-item label="用途类型">
        <el-radio-group v-model="usageMode" :disabled="form.messagesTemplate.length > 0">
          <el-radio-button value="SNIPPET">Agent / Workflow 规则片段（纯静态文本）</el-radio-button>
          <el-radio-button value="SDK_TEMPLATE">SDK 参数化调用模板（支持动态变量）</el-radio-button>
        </el-radio-group>
      </el-form-item>

      <template v-if="usageMode === 'SNIPPET'">
        <p class="snippet-hint">
          纯静态规则片段可直接在 Agent「工作要求」和 Workflow「大模型节点」中按版本或环境标签引用，请勿包含 <code>&#123;&#123; 变量 &#125;&#125;</code> 动态占位符。
        </p>
        <el-form-item label="规则正文" required>
          <el-input
            v-model="form.userTemplate"
            type="textarea"
            :rows="7"
            placeholder="例如：核对退款申请时必须先检查物流签收状态与订单实付金额，不臆测未提供的数据。"
          />
        </el-form-item>
      </template>

      <template v-else>
        <template v-if="form.messagesTemplate.length">
          <el-form-item v-for="(message, index) in form.messagesTemplate" :key="index"
            :label="'消息 ' + (index + 1) + ' · ' + message.role" required>
            <el-input v-model="message.content" type="textarea" :rows="4" />
          </el-form-item>
        </template>
        <template v-else>
          <p class="snippet-hint">
            参数化模板供业务代码通过 SDK 传入变量渲染调用；Agent 和 Workflow 优先引用静态系统提示词，未填写时引用用户提示词。被引用的段落不能含动态占位符。
          </p>
          <el-form-item label="系统提示词（可选）">
            <el-input
              v-model="form.systemTemplate"
              type="textarea"
              :rows="4"
              placeholder="例如：你是{{ companyName }}的资深售后专员，只依据传入事实总结退款原因。"
            />
          </el-form-item>

          <el-form-item label="用户提示词" required>
            <el-input
              v-model="form.userTemplate"
              type="textarea"
              :rows="6"
              placeholder="使用 {{ variableName }} 声明动态变量，例如：请归纳订单 {{ orderNo }} 的退款申请：{{ reason }}"
            />
          </el-form-item>
        </template>
        <div v-if="detectedPlaceholders.length" class="detected-vars-bar">
          <span class="detected-vars-label">已识别模板变量：</span>
          <el-tag
            v-for="item in detectedPlaceholders"
            :key="item"
            size="small"
            effect="plain"
          >
            {{ item }}
          </el-tag>
          <el-button link type="primary" size="small" @click="fillDefaultSchema">
            生成变量校验 Schema
          </el-button>
        </div>

        <details class="prompt-advanced-details">
          <summary>高级契约（变量 JSON Schema 与输出 Schema，可选）</summary>
          <div class="prompt-advanced-body">
            <el-form-item label="变量校验 Schema（JSON 对象）">
              <el-input
                v-model="form.variablesSchemaText"
                type="textarea"
                :rows="5"
                spellcheck="false"
                class="mono-textarea"
                placeholder='例如 {"type":"object","properties":{"orderNo":{"type":"string"}},"required":["orderNo"]}'
              />
            </el-form-item>
            <el-form-item label="结构化输出 Schema（JSON 对象，可选）">
              <el-input
                v-model="form.outputSchemaText"
                type="textarea"
                :rows="4"
                spellcheck="false"
                class="mono-textarea"
                placeholder='可选，供业务侧 generateObject / chat(responseSchema) 直接复用'
              />
            </el-form-item>
          </div>
        </details>
      </template>

      <el-form-item label="版本变更说明（Commit Message）">
        <LiquidGlassInput
          v-model="form.commitMessage"
          placeholder="如：补充退货物流状态判断规则"
        />
      </el-form-item>

      <LiquidGlassNotice
        v-if="validationError"
        type="warning"
        :title="validationError"
        source="backdrop"
      />
    </el-form>

    <template #footer>
      <LiquidGlassButton @click="visible = false">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="submitting" @click="handleSubmit">
        {{ seedVersion ? `发布 v${seedVersion.version + 1} 新版本` : '创建并发布 v1' }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { publishPromptVersion, publishIndependentPrompt } from '@/api/prompt'
import type { PromptMessageItem, PromptVersionView } from '@/types/prompt'
import { buildDefaultVariablesSchema, extractPromptPlaceholders } from '../promptRegistryHelpers'

const props = defineProps<{
  independent?: boolean
  templateId?: number
  projectCode: string
  projectId?: number | null
  seedVersion?: PromptVersionView | null
}>()

const emit = defineEmits<{
  published: [version: PromptVersionView]
}>()

const visible = defineModel<boolean>({ required: true })
const submitting = ref(false)
const validationError = ref('')
const usageMode = ref<'SNIPPET' | 'SDK_TEMPLATE'>('SNIPPET')

const form = reactive({
  promptKey: '',
  name: '',
  description: '',
  modelAlias: '',
  labels: ['staging'] as string[],
  messagesTemplate: [] as PromptMessageItem[],
  systemTemplate: '',
  userTemplate: '',
  variablesSchemaText: '',
  outputSchemaText: '',
  commitMessage: '',
})

watch(
  () => [visible.value, props.seedVersion] as const,
  ([isOpen, seed]) => {
    if (!isOpen) return
    validationError.value = ''
    if (seed) {
      form.messagesTemplate = (seed.messagesTemplate || []).map(message => ({ ...message }))
      const hasDynamic = Boolean(form.messagesTemplate.length || seed.systemTemplate?.trim() || seed.variablesSchema || seed.outputSchema || /\{\{|\{%/.test(seed.userTemplate || ''))
      usageMode.value = hasDynamic ? 'SDK_TEMPLATE' : 'SNIPPET'
      form.promptKey = seed.promptKey
      form.name = seed.name || seed.promptKey
      form.description = ''
      form.modelAlias = seed.modelAlias || ''
      form.labels = []
      form.systemTemplate = seed.systemTemplate || ''
      form.userTemplate = seed.userTemplate || ''
      form.variablesSchemaText = seed.variablesSchema ? JSON.stringify(seed.variablesSchema, null, 2) : ''
      form.outputSchemaText = seed.outputSchema ? JSON.stringify(seed.outputSchema, null, 2) : ''
      form.commitMessage = ''
    } else {
      usageMode.value = 'SNIPPET'
      form.promptKey = ''
      form.name = ''
      form.description = ''
      form.modelAlias = ''
      form.labels = ['staging']
      form.messagesTemplate = []
      form.systemTemplate = ''
      form.userTemplate = ''
      form.variablesSchemaText = ''
      form.outputSchemaText = ''
      form.commitMessage = 'Initial version'
    }
  },
  { immediate: true },
)

const detectedPlaceholders = computed(() =>
  form.messagesTemplate.length
    ? extractPromptPlaceholders(null, null, form.messagesTemplate)
    : extractPromptPlaceholders(form.systemTemplate, form.userTemplate, null),
)

function fillDefaultSchema() {
  const schema = buildDefaultVariablesSchema(detectedPlaceholders.value)
  if (schema) {
    form.variablesSchemaText = JSON.stringify(schema, null, 2)
  }
}

function parseOptionalJsonObject(raw: string, label: string): Record<string, unknown> | null {
  const trimmed = raw.trim()
  if (!trimmed) return null
  let parsed: unknown
  try {
    parsed = JSON.parse(trimmed)
  } catch {
    throw new Error(`${label} 不是合法的 JSON`)
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error(`${label} 必须是 JSON 对象`)
  }
  return parsed as Record<string, unknown>
}

async function handleSubmit() {
  validationError.value = ''
  const key = form.promptKey.trim()
  if (!/^[a-z][a-z0-9_.-]{1,95}$/.test(key)) {
    validationError.value = '模板标识须以小写字母开头，仅含小写字母、数字、下划线、点或连字符（2–96 位）'
    return
  }
  if (form.messagesTemplate.length && (usageMode.value !== 'SDK_TEMPLATE' ||
    form.messagesTemplate.some(message => !['system', 'user', 'assistant'].includes(message.role) || !message.content?.trim()))) {
    validationError.value = '请核对消息角色并填写每条消息的正文'
    return
  }
  if (!form.messagesTemplate.length && !form.userTemplate.trim()) {
    validationError.value = usageMode.value === 'SNIPPET' ? '请填写规则正文内容' : '请填写用户提示词模板内容'
    return
  }
  if (usageMode.value === 'SNIPPET' && (/\{\{|\{%/.test(form.userTemplate))) {
    validationError.value = 'Agent / Workflow 规则片段仅支持纯静态文本；如需使用 {{ 变量 }}，请切换为「SDK 参数化调用模板」'
    return
  }
  const snippet = usageMode.value === 'SNIPPET'
  const alias = form.modelAlias.trim()
  if (alias && !/^[a-z][a-z0-9_-]{0,63}$/.test(alias)) {
    validationError.value = '推荐模型别名须以小写字母开头，仅含小写字母、数字、下划线或连字符'
    return
  }

  let variablesSchema: Record<string, unknown> | null = null
  let outputSchema: Record<string, unknown> | null = null
  try {
    variablesSchema = snippet ? null : parseOptionalJsonObject(form.variablesSchemaText, '变量校验 Schema')
    outputSchema = snippet ? null : parseOptionalJsonObject(form.outputSchemaText, '结构化输出 Schema')
  } catch (err) {
    validationError.value = err instanceof Error ? err.message : 'Schema JSON 格式错误'
    return
  }

  submitting.value = true
  try {
    if (props.independent && props.seedVersion && (!props.templateId || props.seedVersion.templateId !== props.templateId)) {
      throw new Error('目标提示词已变化，请重新选择模板。')
    }
    const payload = {
      promptKey: key,
      name: form.name.trim() || key,
      description: form.description.trim() || undefined,
      systemTemplate: snippet ? undefined : form.systemTemplate.trim() || undefined,
      userTemplate: form.userTemplate || undefined,
      messagesTemplate: form.messagesTemplate.length ? form.messagesTemplate.map(message => ({ ...message })) : undefined,
      variablesSchema,
      outputSchema,
      modelAlias: alias || undefined,
      commitMessage: form.commitMessage.trim() || undefined,
      labels: form.labels,
    }
    const response = props.independent
      ? await publishIndependentPrompt(payload, props.templateId)
      : await publishPromptVersion({ ...payload, projectId: props.projectId ?? undefined, projectCode: props.projectCode })
    const created = response.data
    ElMessage.success(`提示词 ${created.promptKey} v${created.version} 已发布`)
    visible.value = false
    emit('published', created)
  } catch (err) {
    validationError.value = err instanceof Error ? err.message : '发布提示词版本失败'
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped lang="scss">
.prompt-publish-form {
  display: grid;
  gap: 8px;
}

.prompt-publish-grid.two {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.detected-vars-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  margin-bottom: 8px;
}

.snippet-hint {
  margin: 0 0 4px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-secondary);
}

.detected-vars-label {
  font-size: 12px;
  color: var(--text-secondary);
}

.prompt-advanced-details {
  margin-bottom: 8px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  summary {
    cursor: pointer;
    font-size: 12.5px;
    font-weight: 500;
    color: var(--text-secondary);
  }
}

.prompt-advanced-body {
  margin-top: 10px;
}

.mono-textarea :deep(textarea) {
  font-family: var(--font-family-mono);
  font-size: 12px;
}

@media (max-width: 720px) {
  .prompt-publish-grid.two {
    grid-template-columns: 1fr;
  }
}
</style>
