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
            placeholder="项目资源授权中的模型别名，如 customer-service"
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

      <p class="snippet-hint">
        要在 Agent 或 Workflow 中共用一段规则，可以留空系统提示词，把规则写在用户提示词里。
        两项都填写时只引用系统提示词。请把动态变量放在引用外。
      </p>
      <el-form-item label="系统提示词（System Template，可选）">
        <el-input
          v-model="form.systemTemplate"
          type="textarea"
          :rows="4"
          placeholder="例如：你是{{ companyName }}的资深售后专员，只依据传入事实总结退款原因。"
        />
      </el-form-item>

      <el-form-item label="用户提示词（User Template）" required>
        <el-input
          v-model="form.userTemplate"
          type="textarea"
          :rows="6"
          placeholder="使用 {{ variableName }} 声明动态变量，例如：请归纳订单 {{ orderNo }} 的退款申请：{{ reason }}"
        />
      </el-form-item>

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
import { publishPromptVersion } from '@/api/prompt'
import type { PromptVersionView } from '@/types/prompt'
import { buildDefaultVariablesSchema, extractPromptPlaceholders } from '../promptRegistryHelpers'

const props = defineProps<{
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

const form = reactive({
  promptKey: '',
  name: '',
  description: '',
  modelAlias: '',
  labels: ['staging'] as string[],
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
      form.promptKey = ''
      form.name = ''
      form.description = ''
      form.modelAlias = ''
      form.labels = ['staging']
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
  extractPromptPlaceholders(form.systemTemplate, form.userTemplate, null),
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
  if (!form.userTemplate.trim()) {
    validationError.value = '请填写用户提示词模板内容'
    return
  }
  const alias = form.modelAlias.trim()
  if (alias && !/^[a-z][a-z0-9_-]{0,63}$/.test(alias)) {
    validationError.value = '推荐模型别名须以小写字母开头，仅含小写字母、数字、下划线或连字符'
    return
  }

  let variablesSchema: Record<string, unknown> | null = null
  let outputSchema: Record<string, unknown> | null = null
  try {
    variablesSchema = parseOptionalJsonObject(form.variablesSchemaText, '变量校验 Schema')
    outputSchema = parseOptionalJsonObject(form.outputSchemaText, '结构化输出 Schema')
  } catch (err) {
    validationError.value = err instanceof Error ? err.message : 'Schema JSON 格式错误'
    return
  }

  submitting.value = true
  try {
    const response = await publishPromptVersion({
      projectId: props.projectId ?? undefined,
      projectCode: props.projectCode,
      promptKey: key,
      name: form.name.trim() || key,
      description: form.description.trim() || undefined,
      systemTemplate: form.systemTemplate.trim() || undefined,
      userTemplate: form.userTemplate,
      variablesSchema,
      outputSchema,
      modelAlias: alias || undefined,
      commitMessage: form.commitMessage.trim() || undefined,
      labels: form.labels,
    })
    const created = ((response as unknown as { data?: PromptVersionView })?.data ?? response) as PromptVersionView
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
