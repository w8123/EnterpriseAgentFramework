<template>
  <div class="node-specific-panel">
    <template v-if="marketMode">
      <ConfigSection title="市场 API">
        <MarketBindingPicker app-kind="WORKFLOW" :app-id="workflowId || ''" :bindings="config.marketBinding ? [config.marketBinding] : []"
          :disabled="!!projectId || !!projectCode" @update="changeMarket" />
      </ConfigSection>
      <template v-if="config.marketBinding">
        <ConfigSection v-for="group in ['path', 'query'] as const" :key="group" :title="group === 'path' ? '路径参数' : '查询参数'">
          <div class="field-table-head">
            <span>按操作参数逐行填写</span>
            <StudioVariableInsertButton :variable-options="variableOptions" @insert="appendMarketParam(group, $event)" />
          </div>
          <el-input type="textarea" :rows="3" :aria-label="group === 'path' ? '路径参数' : '查询参数'"
            :model-value="group === 'path' ? pathParamsText : queryParamsText"
            placeholder="key = {{ input }}" @update:model-value="updateMarketParam(group, $event)" />
        </ConfigSection>
      </template>
    </template>
    <template v-else>
    <ConfigSection title="请求地址">
      <el-form-item label="请求方法">
        <el-select v-model="config.method" style="width: 100%" @change="handleMethodChange">
          <el-option v-for="method in methods" :key="method" :label="method" :value="method" />
        </el-select>
      </el-form-item>
      <div class="field-table-head">
        <strong>URL</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoUrl" />
      </div>
      <el-form-item>
        <el-input v-model="config.url" placeholder="https://api.example.com/orders/{{ params.orderId }}" />
      </el-form-item>
    </ConfigSection>
    <ConfigSection title="查询参数" collapsible :default-open="Object.keys(config.queryParams || {}).length > 0">
      <div class="field-table-head">
        <strong>查询参数</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoQueryParams" />
      </div>
      <el-form-item>
        <el-input
          v-model="queryParamsText"
          type="textarea"
          :rows="4"
          placeholder="page = 1&#10;keyword = {{ input }}"
          @blur="commitQueryParams"
          @change="commitQueryParams"
        />
      </el-form-item>
    </ConfigSection>
    <ConfigSection title="请求头" collapsible :default-open="Object.keys(config.headers || {}).length > 0">
      <div class="field-table-head">
        <strong>请求头</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoHeaders" />
      </div>
      <el-form-item>
        <el-input
          v-model="headersText"
          type="textarea"
          :rows="4"
          placeholder="Content-Type = application/json"
          @blur="commitHeaders"
          @change="commitHeaders"
        />
      </el-form-item>
    </ConfigSection>
    <ConfigSection title="请求体">
      <el-form-item label="请求体类型">
        <el-select v-model="config.bodyType" style="width: 100%">
          <el-option label="无" value="none" />
          <el-option label="JSON (application/json)" value="json" />
          <el-option label="纯文本 (text/plain)" value="text" />
          <el-option label="表单 URL 编码 (x-www-form-urlencoded)" value="form-urlencoded" />
          <el-option label="表单 Multipart (form-data / 文件上传)" value="form-data" />
        </el-select>
      </el-form-item>
      <template v-if="config.bodyType !== 'none'">
        <div class="field-table-head">
          <strong>请求体</strong>
          <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoBody" />
        </div>
        <el-form-item>
          <StudioVariableEditor
            ref="bodyRef"
            v-model="config.body"
            :variable-options="variableOptions"
            :rows="6"
            fullscreen-title="编辑 HTTP 请求体"
            :placeholder="bodyPlaceholder"
          />
        </el-form-item>
      </template>
    </ConfigSection>
    <ConfigSection title="认证与超时">
      <el-form-item label="超时时间（毫秒）">
        <el-input-number v-model="config.timeoutMs" :min="1000" :max="120000" :step="1000" />
      </el-form-item>
      <el-form-item label="凭据引用">
        <CredentialSelect
          :model-value="config.credentialRef"
          :credentials="credentialOptions"
          :project-id="projectId"
          :project-code="projectCode"
          @update:model-value="applyCredentialRef"
          @created="$emit('credentialCreated', $event)"
        />
      </el-form-item>
    </ConfigSection>
    </template>
  </div>
</template>

<script setup lang="ts">
import MarketBindingPicker from '@/views/api/market/MarketBindingPicker.vue'
import type { MarketBinding } from '@/types/httpApiMarket'
import ConfigSection from './ConfigSection.vue'
import StudioVariableEditor from './StudioVariableEditor.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, nextTick, ref, watch } from 'vue'
import type { CanvasNodeData, HttpNodeConfig, StudioVariableOption } from '@/types/studio'
import type { WorkflowCredential } from '@/types/workflowCredential'
import { formatMap, parseMap } from './panelUtils'
import CredentialSelect from './CredentialSelect.vue'

const props = defineProps<{
  data: CanvasNodeData
  credentialOptions: WorkflowCredential[]
  variableOptions?: Array<string | StudioVariableOption>
  workflowId?: string
  projectId?: number | null
  projectCode?: string | null
}>()
defineEmits<{
  credentialCreated: [credential: WorkflowCredential]
}>()
const methods = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE']
const bodyRef = ref<{ textarea?: HTMLTextAreaElement } | null>(null)

const bodyPlaceholder = computed(() => {
  if (config.value.bodyType === 'form-urlencoded') {
    return '{"grant_type": "client_credentials", "scope": "{{ params.scope }}"} 或按行 key = value'
  }
  if (config.value.bodyType === 'form-data') {
    return '{"title": "{{ params.title }}", "file": "{{ params.file }}"}（支持 data:URI / base64 文件对象）'
  }
  if (config.value.bodyType === 'text') {
    return '纯文本请求内容，可引用 {{ input }}'
  }
  return '{ "query": "{{ input }}" }'
})

const config = computed<HttpNodeConfig>(() => {
  props.data.httpConfig ||= {
    method: 'GET',
    url: '',
    queryParams: {},
    headers: {},
    bodyType: 'none',
    body: '',
    timeoutMs: 30000,
    credentialRef: '',
  }
  return props.data.httpConfig
})

const marketMode = computed(() => !!config.value.marketBinding || (!props.projectId && !props.projectCode))
const pathParamsText = ref('')
function changeMarket(selection: MarketBinding[]) {
  if (!props.workflowId || props.projectCode || props.projectId) return
  props.data.httpConfig = {
    method: 'GET', url: '', body: '', bodyType: 'none', timeoutMs: 30000, headers: {}, queryParams: {}, pathParams: {},
    marketBinding: selection[0],
  }
  props.data.needsConfiguration = !selection.length
  props.data.placeholderReason = selection.length ? undefined : '请选择已授权的市场连接'
  queryParamsText.value = pathParamsText.value = ''
}
function updateMarketParam(group: 'path' | 'query', value: string) {
  if (group === 'path') {
    pathParamsText.value = value
    config.value.pathParams = parseMap(value)
  } else {
    queryParamsText.value = value
    commitQueryParams()
  }
}
function appendMarketParam(group: 'path' | 'query', value: string) {
  const source = group === 'path' ? pathParamsText : queryParamsText
  updateMarketParam(group, source.value + value)
}
const queryParamsText = ref('')
const headersText = ref('')

watch(
  () => props.data,
  () => {
    pathParamsText.value = formatMap(config.value.pathParams || {})
    queryParamsText.value = formatMap(config.value.queryParams)
    headersText.value = formatMap(config.value.headers)
  },
  { immediate: true },
)

function commitQueryParams() {
  config.value.queryParams = parseMap(queryParamsText.value)
}

function commitHeaders() {
  config.value.headers = parseMap(headersText.value)
}

function handleMethodChange(method: string) {
  const upper = String(method || 'GET').toUpperCase()
  const nonIdempotent = !['GET', 'HEAD', 'OPTIONS'].includes(upper)
  if (nonIdempotent && props.data.retry?.enabled && !config.value.retryAllowNonIdempotent) {
    props.data.retry.enabled = false
  }
}

function insertIntoUrl(token: string) {
  config.value.url = `${config.value.url || ''}${token}`
}

function insertIntoQueryParams(token: string) {
  queryParamsText.value += token
  commitQueryParams()
}

function insertIntoHeaders(token: string) {
  headersText.value = `${headersText.value}${token}`
  commitHeaders()
}

async function insertIntoBody(token: string) {
  const current = config.value.body || ''
  const el = bodyRef.value?.textarea
  const start = el?.selectionStart ?? current.length
  const end = el?.selectionEnd ?? current.length
  config.value.body = current.slice(0, start) + token + current.slice(end)
  await nextTick()
  el?.focus()
  el?.setSelectionRange(start + token.length, start + token.length)
}

function applyCredentialRef(value?: string) {
  config.value.credentialRef = value || ''
}
</script>
