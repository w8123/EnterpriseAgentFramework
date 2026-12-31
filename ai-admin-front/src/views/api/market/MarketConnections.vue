<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { marketApplications, marketConnections, saveMarketConnection } from '@/api/httpApiMarket'
import type { MarketGrant, MarketConnection, MarketConnectionUpdate, ApiMarketOperation } from '@/types/httpApiMarket'
import { marketFields, parsePreset, presetText } from './marketPreset'
import { LiquidGlassButton } from '@/components/common/liquid-glass'

const props = defineProps<{ operation?: ApiMarketOperation & { baseUrl: string; versionKey: string } }>()
const emit = defineEmits<{ back: []; created: [] }>()
const rows = ref<MarketConnection[]>([])
const applications = ref<Array<MarketGrant & { name: string }>>([])
const previous = ref<MarketConnection>()
const edit = ref<MarketConnectionUpdate>()
const grants = ref<string[]>([])
const review = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const key = (app: MarketGrant) => app.appKind + ':' + app.appId
const shared = computed(() => grants.value.some(id => id.startsWith('PROJECT:') || id.startsWith('ALL_AGENTS:')))
const params = ref<Record<string,string>>({})
const usePreset = ref(false)
const fields = computed(() => marketFields(previous.value, props.operation?.requestSchema))
const fixed = computed(() => !!previous.value?.fixedAgentParams || (shared.value || usePreset.value) && !!fields.value.length)
const preset = computed(() => fixed.value ? parsePreset(fields.value, params.value) : undefined)
const activeApps = computed(() => new Set(applications.value.map(key)))
const missing = computed(() => grants.value.filter(id => !activeApps.value.has(id)))
const allowed = computed(() => {
  const choices = new Map(applications.value.map(row => [key(row), row]))
  for (const app of previous.value?.grants || []) {
    if (!choices.has(key(app))) choices.set(key(app), { ...app, name: '原授权对象，当前目录不可见' })
  }
  return choices
})
const label = (id: string) => (allowed.value.get(id)?.name || '应用') + ' · ' + id
function unbound(row: MarketConnection) {
  return row.grants.filter(app => app.appKind === 'AGENT' || app.appKind === 'WORKFLOW')
    .map(key).filter(id => !row.bindings?.some(binding => key(binding) === id)).map(label)
}
function usage(row: MarketConnection) {
  return row.bindings?.map(binding => [label(key(binding)), binding.state === 'DRAFT' ? '草稿' : '当前发布版本',
    binding.versionId != null ? '#' + binding.versionId : '', binding.nodeId ? '节点 ' + binding.nodeId : ''].filter(Boolean).join(' · ')) ?? []
}
const revoked = computed(() => (previous.value?.grants || []).map(key).filter(id => !grants.value.includes(id)))
const valid = computed(() => edit.value && [edit.value.name, edit.value.environment, edit.value.purpose, edit.value.cost]
  .every(field => !!field.trim()) && grants.value.length <= 256 && !missing.value.length && typeof preset.value !== 'string')
let sequence = 0
onBeforeUnmount(() => ++sequence)
function open(row?: MarketConnection) {
  previous.value = row
  grants.value = row?.grants.map(key) ?? []
  usePreset.value = !!row?.fixedAgentParams
  params.value = presetText(fields.value, row?.fixedAgentParams)
  edit.value = row ? {
    id: row.connectionId, expectedRevision: row.revision, name: row.name,
    operationId: row.operationId, environment: row.environment, purpose: row.purpose,
    cost: row.cost, enabled: row.enabled, grants: [],
  } : {
    operationId: props.operation!.id, name: props.operation!.title, environment: '',
    purpose: '', cost: '', enabled: false, grants: [],
  }
  review.value = false
}
async function load() {
  const request = ++sequence
  edit.value = undefined
  loading.value = true
  error.value = ''
  rows.value = []
  try {
    const [apps, connections] = await Promise.all([marketApplications(), props.operation ? null : marketConnections()])
    if (request !== sequence) return
    applications.value = apps.data
    if (connections && (!Array.isArray(connections.data)
      || connections.data.some(row => !Array.isArray(row.bindings) || !Array.isArray(row.parameters)))) throw new Error()
    rows.value = connections ? connections.data : []
    if (props.operation) open()
  } catch {
    if (request === sequence) error.value = '无法读取连接或授权目录，请核对管理权限。'
  } finally {
    if (request === sequence) loading.value = false
  }
}
async function save() {
  if (saving.value || error.value || !review.value || !edit.value || !valid.value) return
  saving.value = true
  const request = sequence
  try {
    const update = { ...edit.value, ...(typeof preset.value === 'object' ? { fixedAgentParams: preset.value } : {}),
      grants: grants.value.map(id => {
      const { appKind, appId } = allowed.value.get(id)!
      return { appKind, appId }
    }) }
    const { data } = await saveMarketConnection(update)
    if (request !== sequence) return
    if (!data || (update.id && update.id !== data.connectionId) || update.operationId !== data.operationId
      || update.enabled !== data.enabled || !Number.isSafeInteger(data.revision)
      || data.grants.length !== grants.value.length || !data.grants.every(app => grants.value.includes(key(app)))) throw new Error()
    ElMessage.success('已保存连接与应用授权')
    if (props.operation) emit('created')
    else void load()
  } catch (e) {
    if (request !== sequence) return
    error.value = (e as { response?: { data?: { message?: string } } }).response?.data?.message
      || (props.operation
        ? '无法确认保存结果，请核对操作契约、同一 HTTPS 主机的版本验证记录与连接列表。'
        : '无法确认保存结果，请重新读取连接和授权后核对。')
  } finally {
    saving.value = false
  }
}
void load()
</script>
<template>
  <section class="connections glass-surface-panel">
    <div class="row">
      <strong>{{ operation ? '新建连接' : edit ? '编辑连接' : '连接与应用授权' }}</strong>
      <LiquidGlassButton v-if="operation" :disabled="saving" @click="emit('back')">返回目录详情</LiquidGlassButton>
      <LiquidGlassButton v-else :disabled="saving || loading" @click="load">{{ edit ? '返回连接列表' : '刷新' }}</LiquidGlassButton>
    </div>
    <p v-if="loading" role="status">正在核对连接与授权…</p>
    <p v-if="error" role="alert">{{ error }}
      <el-button v-if="!operation || !edit" link type="primary" @click="load">重新读取</el-button>
      <el-button v-else link type="primary" @click="emit('created')">核对连接列表</el-button>
    </p>
    <template v-if="edit">
      <strong v-if="operation">{{ operation.title }} · {{ operation.versionKey }} · GET {{ operation.baseUrl }}{{ operation.path }}</strong>
      <strong v-else-if="previous">{{ previous.title }} · {{ previous.origin }} · 连接 #{{ previous.connectionId }} / 修订 {{ previous.connectionRevision }}</strong>
      <p>操作 #{{ edit.operationId }} · 仅限已核验、无需认证的 HTTPS GET。由服务端固定目标主机及契约。</p>
      <el-form v-if="!review" label-position="top" @submit.prevent>
        <el-form-item label="连接名称"><el-input v-model="edit.name" maxlength="128" /></el-form-item>
        <el-form-item label="环境"><el-input v-model="edit.environment" maxlength="32" placeholder="例如 PRODUCTION" /></el-form-item>
        <el-form-item label="用途"><el-input v-model="edit.purpose" maxlength="255" placeholder="说明允许发送的数据和业务用途" /></el-form-item>
        <el-form-item label="费用"><el-input v-model="edit.cost" maxlength="128" placeholder="按提供方条款填写免费额度或计费说明" /></el-form-item>
        <el-form-item label="授权范围">
          <el-select v-model="grants" multiple filterable :multiple-limit="256" placeholder="选择应用，或搜索项目共享、企业共享">
            <el-option v-for="[id] in allowed" :key="id" :label="label(id)" :value="id" :disabled="!activeApps.has(id)" />
          </el-select>
        </el-form-item>
        <p v-if="shared" role="status">项目共享仅覆盖归属该项目的 Agent。企业共享覆盖全部 Agent，独立工作流仍需单独授权。</p>
        <p v-for="id in missing" :key="id" role="alert">
          {{ id }} 已删除或不在当前可授权目录。核实后请移除此项，再核对其他应用的授权。
          <el-button type="danger" link @click="grants = grants.filter(value => value !== id)">移除授权 {{ id }}</el-button>
        </p>
        <el-checkbox v-model="edit.enabled">启用连接</el-checkbox>
        <template v-if="fields.length">
          <el-form-item label="Agent 请求参数">
            <el-checkbox :model-value="fixed" :disabled="shared || !!previous?.fixedAgentParams"
              @update:model-value="usePreset = Boolean($event)">由管理员预设参数</el-checkbox>
          </el-form-item>
          <p v-if="!fixed">允许动态参数的连接仅适用于未使用项目能力的独立 Agent。项目、SDK 和使用项目能力的 Agent 需要预设参数。</p>
          <template v-else>
            <p>预设值会发送给服务提供方。仅填写公开常量，不填写人员信息或凭据。独立工作流仍按节点映射参数。</p>
            <el-form-item v-for="field in fields" :key="field.key" :required="field.required"
              :label="field.name + ' · ' + (field.group === 'pathParams' ? '路径' : '查询') + ' · ' + field.type">
              <el-input v-model="params[field.key]" :aria-label="'预设 ' + field.name" :placeholder="field.required ? '必填' : '留空不发送'" />
            </el-form-item>
            <p v-if="typeof preset === 'string'" role="alert">{{ preset }}</p>
          </template>
        </template>
      </el-form>
      <template v-else>
        <strong>{{ edit.name }} · {{ edit.environment }} · {{ edit.enabled ? '启用' : '停用' }}</strong>
        <p>用途 · {{ edit.purpose }}　费用 · {{ edit.cost }}</p>
        <p>完整授权清单 · {{ grants.map(label).join('、') || '无' }}</p>
        <p v-if="shared">共享范围包括将来创建且符合归属条件的 Agent，仍需在应用中选择并发布。</p>
        <pre v-if="fixed">Agent 预设参数 · {{ JSON.stringify(preset, null, 2) }}</pre>
        <p v-if="revoked.length" role="alert">将撤销 · {{ revoked.map(label).join('、') }}</p>
        <p v-if="previous && !edit.enabled" role="alert">停用后以下原授权应用将无法使用此连接 · {{ previous.grants.map(app => label(key(app))).join('、') || '无' }}</p>
        <template v-if="previous">
          <strong>当前连接修订的绑定影响</strong>
          <p v-if="!previous.bindings" role="alert">未能读取实际绑定范围，请先核实目标应用。</p>
          <template v-else>
            <p v-for="item in usage(previous)" :key="item">{{ item }}</p>
            <p v-if="!previous.bindings.length">未发现引用当前修订的已授权应用。</p>
            <p v-if="unbound(previous).length">有授权但未绑定当前修订 · {{ unbound(previous).join('、') }}</p>
          </template>
        </template>
        <p>授权清单不表示应用已绑定。更改预设参数、环境、用途、费用、来源或启用状态可能使已发布的绑定失效，需在应用草稿重新选择并发布。</p>
      </template>
      <div class="row">
        <LiquidGlassButton v-if="review" :disabled="saving || !!error" @click="review = false">修改</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" :disabled="!valid || !!error" @click="review ? save() : (review = true)">{{ review ? '确认保存' : '核对授权与影响' }}</LiquidGlassButton>
      </div>
    </template>
    <template v-else-if="!loading && !error">
      <p v-if="!rows.length">暂无连接，请在「发现 API」中打开条目，选择版本与操作后新建连接。</p>
      <article v-for="row in rows" :key="row.connectionId">
        <div class="row"><strong>{{ row.name }} #{{ row.connectionId }} · {{ row.environment }}</strong>
          <span>{{ row.enabled ? '已启用' : '已停用' }} · 修订 {{ row.connectionRevision }}</span>
          <el-button link type="primary" @click="open(row)">管理连接</el-button>
        </div>
        <p>{{ row.title }} · {{ row.origin }} · {{ row.purpose }} · {{ row.cost }}</p>
        <p>授权范围 · {{ row.grants.map(app => label(key(app))).join('、') || '无' }}</p>
        <pre v-if="row.fixedAgentParams">Agent 预设参数 · {{ JSON.stringify(row.fixedAgentParams, null, 2) }}</pre>
        <details v-if="row.bindings">
          <summary>实际引用当前修订的草稿和发布版本（{{ row.bindings.length }}）</summary>
          <p v-for="item in usage(row)" :key="item">{{ item }}</p>
          <p v-if="unbound(row).length">有授权但未绑定当前修订 · {{ unbound(row).join('、') }}</p>
        </details>
        <details><summary>来源修订和参数</summary>条目 #{{ row.entryId }} · 版本 #{{ row.versionId }} · 操作 #{{ row.operationId }}
          <p>{{ row.sourceRevision }}</p><pre>{{ JSON.stringify(row.parameters, null, 2) }}</pre>
        </details>
      </article>
    </template>
  </section>
</template>
<style scoped>
.connections, article { display: grid; gap: 12px; overflow-wrap: anywhere; min-width: 0; }
.connections { padding: 18px; }
article { padding-top: 14px; border-top: 1px solid var(--border-divider); }
.row { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
p, pre { color: var(--text-secondary); margin: 0; white-space: pre-wrap; }
[role=alert] { color: var(--status-warning); }
</style>
