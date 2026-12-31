<template>
  <AppDialog :model-value="modelValue" title="接口鉴权" width="620px" destroy-on-close :close-on-click-modal="false"
    :show-close="!saving" :close-on-press-escape="!saving"
    description="本项目的 HTTP API 默认使用这里的服务地址和凭据。单个接口可以在详情中单独配置连接。凭据加密保存，页面不会回显。"
    @update:model-value="emit('update:modelValue', $event)">
    <LiquidGlassNotice v-if="!sampleApiId" type="info" source="backdrop" title="先添加一个 API"
      description="项目里还没有 API。请先导入文档或手动添加接口，再回来配置鉴权。" />
    <div v-else-if="loading" class="auth-loading">正在读取当前配置…</div>
    <LiquidGlassNotice v-else-if="loadError" type="error" source="backdrop" :title="loadError">
      <template #actions><el-button link type="primary" @click="load">重新读取</el-button></template>
    </LiquidGlassNotice>
    <el-form v-else-if="current" novalidate label-position="top" @submit.prevent="save">
      <p class="auth-status">
        <el-tag size="small" effect="light" :type="current.status === 'CONFIGURED' ? 'success' : current.status === 'BLOCKED' ? 'danger' : 'info'">
          {{ current.status === 'CONFIGURED' ? '已配置' : current.status === 'BLOCKED' ? '配置有问题' : '未配置' }}
        </el-tag>
        <span>{{ current.projectCode }} · {{ current.environment }}</span>
      </p>
      <p v-if="current.blockingReason && current.status === 'BLOCKED'" class="auth-warning" role="status">{{ current.blockingReason }}</p>
      <el-form-item label="服务地址" :error="originError">
        <el-input v-model="origin" placeholder="https://erp.example.com" :disabled="!canWrite" aria-label="服务地址" />
        <small class="auth-hint">只填协议、域名和端口，比如 https://erp.example.com:8443；接口路径会自动拼上。
          <template v-if="isPlatformAdmin">业务系统在内网或本机？先到 <el-button link type="primary" @click="egressDialog = true">内网地址白名单</el-button> 里加上它的主机。</template>
          <template v-else>业务系统在内网或本机时，请平台管理员先把它的主机加入内网地址白名单。</template>
        </small>
      </el-form-item>
      <el-form-item label="鉴权方式">
        <el-radio-group v-model="authMode" :disabled="!canWrite">
          <el-radio-button value="BEARER">Bearer 令牌</el-radio-button>
          <el-radio-button value="API_KEY_HEADER">请求头 API Key</el-radio-button>
          <el-radio-button value="NONE">不需要</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="authMode !== 'NONE'" label="凭据">
        <div class="auth-credential-row">
          <el-select v-model="credentialRef" filterable clearable placeholder="选择本项目的凭据" :loading="credentialsLoading"
            :disabled="!canWrite || credentialsLoading" aria-label="凭据">
            <el-option v-for="item in eligibleCredentials" :key="item.credentialRef" :label="`${item.name} / ${item.type === 'BEARER' ? 'Bearer' : 'API Key'}`" :value="item.credentialRef" />
          </el-select>
          <el-button v-if="canManageCredential && selectedCredential" @click="openCredential(selectedCredential)">更新凭据</el-button>
          <el-button v-if="canManageCredential" @click="openCredential(null)">新建凭据</el-button>
        </div>
            <small v-if="credentialsError" class="auth-warning" role="alert">
              项目凭据读取失败，请重试。<el-button link @click="loadCredentials(sequence)">重读凭据</el-button>
            </small>
        <small v-else-if="!credentialsLoading && !eligibleCredentials.length" class="auth-hint">
          还没有这种类型的凭据。{{ canManageCredential ? '点「新建凭据」，填固定的 Token / API Key，或者让平台用账号密码登录换令牌。' : '请联系有凭据管理权限的同事新建。' }}
        </small>
      </el-form-item>
      <p v-if="saveError" class="auth-warning" role="alert">{{ saveError }}</p>
        <p v-if="current.configurationAllowed !== true" class="auth-warning">{{ current.blockingReason || '当前不允许配置项目连接。' }}</p>
    </el-form>
    <CredentialCreateDialog v-if="current" v-model="credentialDialog" project-only :project-id="projectId" :project-code="projectCode"
      :allowed-types="['API_KEY_HEADER', 'BEARER']" :initial-type="authMode === 'API_KEY_HEADER' ? 'API_KEY_HEADER' : 'BEARER'"
      :editing="editingCredential" @created="credentialCreated" @updated="credentialUpdated" />
    <HttpEgressHostDialog v-if="isPlatformAdmin" v-model="egressDialog" :suggested-host="originHost" :suggested-port="originPort" :project-code="projectCode" />
    <template #footer>
      <el-button :disabled="saving" @click="emit('update:modelValue', false)">关闭</el-button>
      <el-button v-if="current" type="primary" :loading="saving" :disabled="!canWrite || current.configurationAllowed !== true || (authMode !== 'NONE' && (credentialsError || credentialsLoading))" @click="save">保存</el-button>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import CredentialCreateDialog from '@/components/credential/CredentialCreateDialog.vue'
import HttpEgressHostDialog from './HttpEgressHostDialog.vue'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformPermission, PLATFORM_PERMISSION_ADMIN } from '@/auth/platformAccess'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import { getHttpApiProjectDefaultConnection, saveHttpApiProjectDefaultConnection } from '@/api/httpApi'
import { listWorkflowCredentials } from '@/api/workflowCredential'
import type { HttpApiProjectDefaultConnection } from '@/types/httpApi'
import type { WorkflowCredential } from '@/types/workflowCredential'

const props = defineProps<{
  modelValue: boolean
  projectId: number
  projectCode: string
  baseUrl?: string | null
  /** 项目默认连接通过本项目任一 API 定位 */
  sampleApiId: number | null
  canWrite: boolean
  canManageCredential: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; saved: [] }>()

const current = ref<HttpApiProjectDefaultConnection | null>(null)
const loading = ref(false)
const loadError = ref('')
const saving = ref(false)
const saveError = ref('')
const originError = ref('')
const origin = ref('')
const authMode = ref<'NONE' | 'API_KEY_HEADER' | 'BEARER'>('BEARER')
const credentialRef = ref('')
const credentials = ref<WorkflowCredential[]>([])
const credentialsLoading = ref(false)
const credentialsError = ref(false)
const credentialDialog = ref(false)
const editingCredential = ref<WorkflowCredential | null>(null)
const egressDialog = ref(false)
const isPlatformAdmin = computed(() => hasPlatformPermission(platformSessionUser.value?.permissions, PLATFORM_PERMISSION_ADMIN))
const originHost = computed(() => { try { return new URL(origin.value.trim()).hostname } catch { return '' } })
const originPort = computed(() => {
  try {
    const parsed = new URL(origin.value.trim())
    if (parsed.port) return Number(parsed.port)
    return parsed.protocol === 'https:' ? 443 : parsed.protocol === 'http:' ? 80 : null
  } catch { return null }
})
let sequence = 0

const eligibleCredentials = computed(() => credentials.value.filter(item => item.scope === 'PROJECT'
  && item.status === 'ACTIVE' && item.projectId === props.projectId && item.projectCode === props.projectCode && item.type === authMode.value))

const selectedCredential = computed(() => eligibleCredentials.value.find(item => item.credentialRef === credentialRef.value) || null)
function openCredential(item: WorkflowCredential | null) {
  editingCredential.value = item
  credentialDialog.value = true
}

watch([() => props.modelValue, () => props.projectId, () => props.projectCode, () => props.sampleApiId], () => {
  sequence++
  current.value = null
  credentials.value = []
  saving.value = false
  credentialDialog.value = false
  egressDialog.value = false
  if (props.modelValue) void load()
}, { immediate: true })
onBeforeUnmount(() => { sequence++ })

function originOf(url?: string | null) {
  try { return url ? new URL(url).origin : '' } catch { return '' }
}

async function load() {
  if (!props.sampleApiId) return
  const mine = ++sequence
  loading.value = true; loadError.value = ''; saveError.value = ''; originError.value = ''; current.value = null
  try {
    const { data } = await getHttpApiProjectDefaultConnection(props.sampleApiId)
    if (mine !== sequence) return
    if (data.projectId !== props.projectId || data.projectCode !== props.projectCode) throw new Error('Connection owner mismatch')
    current.value = data
    origin.value = data.origin || originOf(props.baseUrl)
    authMode.value = (['NONE', 'API_KEY_HEADER', 'BEARER'].includes(data.authMode || '') ? data.authMode : 'BEARER') as typeof authMode.value
    credentialRef.value = data.credentialRef || ''
    void loadCredentials(mine)
  } catch {
    if (mine === sequence) loadError.value = '读取鉴权配置失败'
  } finally { if (mine === sequence) loading.value = false }
}
async function loadCredentials(mine: number) {
  credentialsLoading.value = true
  credentialsError.value = false
  try {
    const { data } = await listWorkflowCredentials({ projectId: props.projectId, projectCode: props.projectCode })
    if (!Array.isArray(data)) throw new Error('凭据目录不完整')
    if (mine === sequence) credentials.value = data
  } catch {
    if (mine === sequence) { credentials.value = []; credentialsError.value = true }
  }
  finally { if (mine === sequence) credentialsLoading.value = false }
}
function credentialCreated(item: WorkflowCredential) {
  credentials.value = [...credentials.value.filter(entry => entry.credentialRef !== item.credentialRef), item]
  credentialRef.value = item.credentialRef
}
function credentialUpdated(item: WorkflowCredential) {
  credentialCreated(item)
}
async function save() {
  if (current.value?.configurationAllowed !== true || !props.sampleApiId || saving.value || !props.canWrite) return
  if (authMode.value !== 'NONE' && (credentialsError.value || credentialsLoading.value)) return
  const mine = sequence
  saveError.value = ''; originError.value = ''
  if (!/^https?:\/\/[^/?#]+\/?$/i.test(origin.value.trim())) { originError.value = '只填 http(s)://域名:端口，不要带路径'; return }
  if (authMode.value !== 'NONE' && !eligibleCredentials.value.some(item => item.credentialRef === credentialRef.value)) {
    saveError.value = '请选择或新建一个凭据'; return
  }
  saving.value = true
  try {
    await saveHttpApiProjectDefaultConnection(props.sampleApiId, { origin: origin.value.trim().replace(/\/$/, ''), authMode: authMode.value,
      credentialRef: authMode.value === 'NONE' ? null : credentialRef.value, expectedRevision: current.value.revision ?? null })
    if (mine !== sequence) return
    ElMessage.success('接口鉴权已保存，本项目的 API 会默认使用')
    emit('saved')
    emit('update:modelValue', false)
  } catch (error) {
    if (mine !== sequence) return
    // 后端给了中文原因（比如内网地址被拦）就原样告诉用户，否则多半是并发修改
    const message = (error as { response?: { data?: { message?: string } } })?.response?.data?.message
    saveError.value = message && /[\u4e00-\u9fa5]/.test(message) ? `保存失败：${message}` : '保存失败：配置可能刚被别人改过，请重新打开后再试'
  } finally { if (mine === sequence) saving.value = false }
}
</script>

<style scoped>
.auth-loading { padding: 24px 0; color: var(--text-secondary); }
.auth-status { display: flex; align-items: center; gap: 8px; margin: 0 0 12px; font-size: 13px; color: var(--text-secondary); }
.auth-warning { margin: 0 0 12px; font-size: 13px; color: var(--el-color-warning); }
.auth-hint { display: block; margin-top: 4px; font-size: 12px; line-height: 1.5; color: var(--text-secondary); }
.auth-credential-row { display: flex; flex-wrap: wrap; gap: 8px; width: 100%; }
.auth-credential-row .el-select { flex: 1 1 180px; min-width: 0; }
</style>
