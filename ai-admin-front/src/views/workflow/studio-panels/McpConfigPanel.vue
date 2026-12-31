<template>
  <div class="node-specific-panel">
    <ConfigSection title="MCP 服务连接" description="通过 Streamable HTTP (JSON-RPC 2.0) 调用外部 MCP Server 工具">
      <div class="field-table-head">
        <strong>MCP Server URL</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoUrl" />
      </div>
      <el-form-item>
        <el-input
          :model-value="config.serverUrl || ''"
          placeholder="https://mcp.example.com/mcp"
          @update:model-value="write({ serverUrl: String($event || '') })"
        />
      </el-form-item>
      <el-form-item label="工具名称">
        <el-input
          :model-value="config.toolName"
          placeholder="例如：inventory.query 或 search_docs"
          @update:model-value="write({ toolName: String($event || '') })"
        />
      </el-form-item>
      <el-form-item label="服务引用（可选）">
        <el-input
          :model-value="config.serverRef || ''"
          placeholder="未设置服务地址时使用该引用连接 MCP 服务"
          @update:model-value="write({ serverRef: String($event || '') })"
        />
      </el-form-item>
    </ConfigSection>

    <ConfigSection title="调用参数" description="使用 JSON 对象绑定 JSON-RPC tools/call 参数">
      <div class="field-table-head">
        <strong>入参映射</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoMapping" />
      </div>
      <el-form-item>
        <el-input
          v-model="inputMappingText"
          type="textarea"
          :rows="5"
          placeholder='例如 { "query": "{{ params.question }}", "limit": 5 }'
          @blur="commitInputMapping"
          @change="commitInputMapping"
        />
      </el-form-item>
    </ConfigSection>

    <ConfigSection title="认证与超时" collapsible :default-open="Boolean(config.credentialRef)">
      <el-form-item label="超时时间（毫秒）">
        <el-input-number
          :model-value="config.timeoutMs ?? 30000"
          :min="1000"
          :max="120000"
          :step="1000"
          @update:model-value="write({ timeoutMs: Number($event || 30000) })"
        />
      </el-form-item>
      <el-form-item label="凭据引用">
        <CredentialSelect
          :model-value="config.credentialRef"
          :credentials="credentialOptions || []"
          :project-id="projectId"
          :project-code="projectCode"
          @update:model-value="write({ credentialRef: $event || '' })"
          @created="$emit('credentialCreated', $event)"
        />
      </el-form-item>
      <div class="field-table-head">
        <strong>附加请求头</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoHeaders" />
      </div>
      <el-form-item>
        <el-input
          v-model="headersText"
          type="textarea"
          :rows="3"
          placeholder="X-Tenant-Id = {{ sys.tenantId }}"
          @blur="commitHeaders"
          @change="commitHeaders"
        />
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import { defaultMcpConfig } from '@/utils/studio/defaults'
import ConfigSection from './ConfigSection.vue'
import CredentialSelect from './CredentialSelect.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { CanvasNodeData, McpNodeConfig, StudioVariableOption } from '@/types/studio'
import type { WorkflowCredential } from '@/types/workflowCredential'
import { formatMap, parseMap } from './panelUtils'

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
  credentialOptions?: WorkflowCredential[]
  projectId?: number | null
  projectCode?: string | null
}>()

defineEmits<{
  credentialCreated: [credential: WorkflowCredential]
}>()

const config = computed<McpNodeConfig>(() => props.data.mcpConfig ?? defaultMcpConfig())
const inputMappingText = ref('')
const headersText = ref('')

watch(
  [() => props.data, () => config.value.inputMapping],
  () => { inputMappingText.value = formatInputMapping() },
  { immediate: true },
)
watch(
  [() => props.data, () => config.value.headers],
  () => { headersText.value = formatMap(config.value.headers) },
  { immediate: true },
)

function ensureConfig(): McpNodeConfig {
  return props.data.mcpConfig ??= defaultMcpConfig()
}

function write(patch: Partial<McpNodeConfig>) {
  Object.assign(ensureConfig(), patch)
}

function formatInputMapping() {
  return JSON.stringify(config.value.inputMapping ?? {}, null, 2)
}

function readInputMapping(): Record<string, unknown> | undefined {
  try {
    const mapping = JSON.parse(inputMappingText.value.trim() || '{}')
    if (mapping && typeof mapping === 'object' && !Array.isArray(mapping)) return mapping
  } catch { /* Restore the last valid mapping below. */ }
  inputMappingText.value = formatInputMapping()
  ElMessage.warning('请输入 JSON 对象，已恢复原参数映射')
}

function commitInputMapping() {
  if (inputMappingText.value === formatInputMapping()) return
  const inputMapping = readInputMapping()
  if (inputMapping) write({ inputMapping })
}

function commitHeaders() {
  if (headersText.value !== formatMap(config.value.headers)) write({ headers: parseMap(headersText.value) })
}

function insertIntoUrl(token: string) {
  write({ serverUrl: `${config.value.serverUrl || ''}${token}` })
}

function insertIntoMapping(token: string) {
  const inputMapping = readInputMapping()
  if (!inputMapping) return
  let key = 'arg'
  for (let i = 2; Object.prototype.hasOwnProperty.call(inputMapping, key); i++) key = 'arg' + i
  inputMapping[key] = token
  write({ inputMapping })
}

function insertIntoHeaders(token: string) {
  headersText.value = headersText.value
    ? `${headersText.value}\nX-Header = ${token}`
    : `X-Header = ${token}`
  commitHeaders()
}
</script>
