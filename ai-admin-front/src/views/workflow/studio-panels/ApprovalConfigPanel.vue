<template>
  <div class="node-specific-panel">
    <ConfigSection title="确认内容" description="流程在这里暂停，批准后走「批准」线，拒绝走「拒绝」线">
      <el-form-item label="标题">
        <el-input
          :model-value="config.title"
          placeholder="例如：确认给客户退款"
          @update:model-value="write({ title: String($event || '') })"
        />
      </el-form-item>
      <div class="field-table-head">
        <strong>要确认的内容</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoPrompt" />
      </div>
      <el-form-item>
        <el-input
          ref="promptInputRef"
          :model-value="config.prompt"
          type="textarea"
          :rows="5"
          placeholder="可以引用变量，例如：退款 {{ params.amount }} 元给 {{ params.customer }}"
          @update:model-value="write({ prompt: String($event || '') })"
        />
      </el-form-item>
    </ConfigSection>

    <ConfigSection title="谁来确认" description="指定审批人后，审批人在 ReachAI「待办与审核」里处理，发起人的对话里显示等待状态">
      <el-form-item label="确认人">
        <el-radio-group :model-value="mode" data-testid="approval-mode" @update:model-value="setMode($event as ApproverMode)">
          <el-radio value="RUNNER">运行的人自己确认</el-radio>
          <el-radio value="ASSIGNED">指定审批人</el-radio>
        </el-radio-group>
      </el-form-item>
      <template v-if="mode === 'ASSIGNED'">
        <el-form-item label="人员">
          <el-select
            :model-value="selectedUsernames"
            multiple
            filterable
            clearable
            :loading="optionsLoading"
            placeholder="选择 ReachAI 账号，可多选"
            data-testid="approval-users"
            @update:model-value="setUsers($event as string[])"
          >
            <el-option
              v-for="user in userOptions"
              :key="user.username"
              :label="user.displayName === user.username ? user.username : `${user.displayName}（${user.username}）`"
              :value="user.username"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="角色">
          <el-checkbox-group :model-value="config.approverRoles || []" data-testid="approval-roles" @update:model-value="write({ approverRoles: ($event as string[]) })">
            <el-checkbox v-for="role in roleOptions" :key="role.code" :value="role.code">{{ role.label }}</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label=" ">
          <el-checkbox :model-value="Boolean(config.allowRunnerApprove)" @update:model-value="write({ allowRunnerApprove: Boolean($event) })">
            允许发起人自己审批
          </el-checkbox>
        </el-form-item>
        <p v-if="assigneesMissing" class="hint warn" role="alert">请至少选一个人员或角色，否则不能发布。</p>
        <p v-if="optionsError" class="hint warn">{{ optionsError }}</p>
      </template>
      <el-form-item label="最长等待">
        <el-input-number
          :model-value="Math.round((config.timeoutSeconds || defaultTimeout) / 60)"
          :min="1"
          :max="mode === 'ASSIGNED' ? 43200 : 10080"
          @update:model-value="write({ timeoutSeconds: Math.max(1, Number($event || 60)) * 60 })"
        />
        <span class="hint-inline">分钟</span>
      </el-form-item>
      <el-form-item label="超时处理">
        <el-radio-group
          :model-value="config.onTimeout === 'route_timeout' ? 'route_timeout' : 'fail'"
          data-testid="approval-on-timeout"
          @update:model-value="write({ onTimeout: $event === 'route_timeout' ? 'route_timeout' : 'fail' })"
        >
          <el-radio value="fail">结束运行（默认）</el-radio>
          <el-radio value="route_timeout">走超时分支（route:timeout）</el-radio>
        </el-radio-group>
      </el-form-item>
      <p v-if="config.onTimeout === 'route_timeout'" class="hint">
        超时后将写入 <code>approval_result.timedOut = true</code>，并沿着条件为 <code>route:timeout</code> 的连线继续执行兜底流程。
      </p>
      <div class="hint">
        <template v-if="mode === 'ASSIGNED'">
          任意一位审批人批准或拒绝即可。审批人只做决定：之后的步骤仍按发起人的身份和调用权限执行，
          发起人的对话打开着时会自动继续。审批意见可以在后面的节点里用 <code v-pre>{{ approval_result.comment }}</code> 引用。
          调试时由你代替审批人确认。
        </template>
        <template v-else>在调试、Agent 对话和嵌入式助手里会弹出确认卡片，运行的人自己点批准或拒绝。</template>
        定时自动化和员工 AI 工具（MCP）调用时不能暂停，会直接失败；这类场景里的写操作已经由「待办与审核」把关。
      </div>
    </ConfigSection>

    <ConfigSection
      title="外部 IM 审批卡片与回调"
      :description="config.notifyWebhookUrl ? `已配置 ${webhookFormatLabel} 审批通知卡片` : '可选：推送到飞书 / 钉钉 / 企业微信机器人，并支持签名回调完成审批'"
      collapsible
      :default-open="Boolean(config.notifyWebhookUrl)"
    >
      <el-form-item label="卡片渠道">
        <el-select
          :model-value="config.notifyWebhookFormat || ''"
          placeholder="不推送外部 IM"
          clearable
          data-testid="approval-webhook-format"
          @update:model-value="write({ notifyWebhookFormat: ($event || '') as HumanApprovalNodeConfig['notifyWebhookFormat'] })"
        >
          <el-option label="不推送外部 IM" value="" />
          <el-option label="飞书交互卡片 (Feishu)" value="feishu" />
          <el-option label="钉钉 ActionCard (DingTalk)" value="dingtalk" />
          <el-option label="企业微信 Markdown (WeCom)" value="wecom" />
          <el-option label="标准 JSON Webhook" value="standard" />
        </el-select>
      </el-form-item>
      <template v-if="config.notifyWebhookFormat">
        <el-form-item label="推送地址">
          <el-input
            :model-value="config.notifyWebhookUrl || ''"
            placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/..."
            data-testid="approval-webhook-url"
            @update:model-value="write({ notifyWebhookUrl: String($event || '') })"
          />
        </el-form-item>
        <el-form-item label="回调签名密钥">
          <el-input
            :model-value="config.notifyWebhookSecret || ''"
            type="password"
            show-password
            placeholder="用于 HMAC-SHA256 校验回调（服务端 AES-GCM 加密存储）"
            data-testid="approval-webhook-secret"
            @update:model-value="write({ notifyWebhookSecret: String($event || '') })"
          />
        </el-form-item>
        <p class="hint">
          审批触发时自动推送 Markdown 卡片（支持安全 Markdown 语法）。外部系统使用同一密钥对
          <code>timestamp + "\n" + body</code> 计算 <code>X-ReachAI-Signature: sha256=...</code> 后，POST 到
          <code>/api/v1/webhooks/approvals/{interactionId}</code> 即可完成批准或拒绝。
        </p>
      </template>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import type { ApprovalApproverOption, CanvasNodeData, HumanApprovalNodeConfig, StudioVariableOption } from '@/types/studio'
import { getApproverOptions, type ApproverOptions } from '@/api/workflowApprovals'

type ApproverMode = 'RUNNER' | 'ASSIGNED'

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
}>()

const promptInputRef = ref<{ textarea?: HTMLTextAreaElement } | null>(null)

const DEFAULT_ROLES: ApproverOptions['roles'] = [
  { code: 'MANAGER', label: '管理人员' },
  { code: 'DEVELOPER', label: '开发人员' },
  { code: 'PLATFORM_ADMIN', label: '平台管理员' },
]

const config = computed<HumanApprovalNodeConfig>(() => props.data.approvalConfig || {
  title: '人工确认',
  prompt: '{{ lastOutput }}',
  approvers: [],
  timeoutSeconds: 3600,
})
const mode = computed<ApproverMode>(() => config.value.approverMode === 'ASSIGNED' ? 'ASSIGNED' : 'RUNNER')
const defaultTimeout = computed(() => mode.value === 'ASSIGNED' ? 86400 : 3600)
const selectedUsernames = computed(() => (config.value.approverUsers || []).map(user => user.username))
const assigneesMissing = computed(() => mode.value === 'ASSIGNED'
  && !(config.value.approverUsers || []).length && !(config.value.approverRoles || []).length)
const webhookFormatLabel = computed(() => {
  const map: Record<string, string> = { feishu: '飞书', dingtalk: '钉钉', wecom: '企业微信', standard: '标准 Webhook' }
  return map[config.value.notifyWebhookFormat || ''] || '标准 Webhook'
})

const options = ref<ApproverOptions | null>(null)
const optionsLoading = ref(false)
const optionsError = ref('')
const roleOptions = computed(() => options.value?.roles?.length ? options.value.roles : DEFAULT_ROLES)
const userOptions = computed<Array<{ username: string; displayName: string }>>(() => {
  const loaded = options.value?.users ?? []
  // 已选但当前看不到的账号（例如被停用）也保留显示，避免保存时被静默去掉。
  const extra = (config.value.approverUsers || [])
    .filter(user => !loaded.some(option => option.username === user.username))
    .map(user => ({ username: user.username, displayName: user.displayName || user.username }))
  return [...loaded, ...extra]
})

function write(patch: Partial<HumanApprovalNodeConfig>) {
  props.data.approvalConfig = { ...config.value, ...patch }
}

async function insertIntoPrompt(token: string) {
  const current = config.value.prompt || ''
  const el = promptInputRef.value?.textarea
  const start = el?.selectionStart ?? current.length
  const end = el?.selectionEnd ?? current.length
  write({ prompt: current.slice(0, start) + token + current.slice(end) })
  await nextTick()
  el?.focus()
  el?.setSelectionRange(start + token.length, start + token.length)
}

function setMode(next: ApproverMode) {
  const patch: Partial<HumanApprovalNodeConfig> = { approverMode: next }
  // 指定审批人通常要等更久：仍是默认 1 小时的，改成 24 小时。
  if (next === 'ASSIGNED' && (!config.value.timeoutSeconds || config.value.timeoutSeconds === 3600)) {
    patch.timeoutSeconds = 86400
  }
  if (next === 'RUNNER' && config.value.timeoutSeconds && config.value.timeoutSeconds > 604800) {
    patch.timeoutSeconds = 604800
  }
  write(patch)
  if (next === 'ASSIGNED') void loadOptions()
}

function setUsers(usernames: string[]) {
  const users: ApprovalApproverOption[] = usernames.map((username) => {
    const option = userOptions.value.find(user => user.username === username)
    return { username, displayName: option?.displayName || username }
  })
  write({ approverUsers: users })
}

async function loadOptions() {
  if (options.value || optionsLoading.value) return
  optionsLoading.value = true
  optionsError.value = ''
  try {
    const { data } = await getApproverOptions()
    options.value = data
  } catch {
    optionsError.value = '人员列表加载失败；可以先按角色指定。'
  } finally {
    optionsLoading.value = false
  }
}

onMounted(() => { if (mode.value === 'ASSIGNED') void loadOptions() })
watch(() => props.data, () => { if (mode.value === 'ASSIGNED') void loadOptions() })
</script>

<style scoped>
.hint.warn {
  color: var(--color-warning, #e6a23c);
}
</style>
