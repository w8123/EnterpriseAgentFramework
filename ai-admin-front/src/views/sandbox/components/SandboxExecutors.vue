<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { controlRequest } from '@/api/request'
import LiquidGlassButton from '@/components/common/LiquidGlassButton.vue'
import LiquidGlassCard from '@/components/common/LiquidGlassCard.vue'
type ActionType = 'INSTALL' | 'TEST' | 'ACTIVATE' | 'ROLLBACK' | 'DISABLE'
interface EnvOption {
  id: string
  name: string
  version: number
}
interface ExecutorVersion {
  version: string
  sha256: string
  installed: boolean
  available: boolean
  verified: boolean
  environmentId?: string
  environmentVersion?: number
  detail?: string
}
interface ExecutorItem {
  provider: string
  activeVersion?: string
  previousVersion?: string
  enabled: boolean
  allowed: boolean
  reason?: string
  versions: ExecutorVersion[]
}
interface ExecutorSnapshot {
  revision: number
  enabled: boolean
  backend: string
  canImport: boolean
  executors: ExecutorItem[]
}
interface PendingAction {
  action: ActionType | 'IMPORT'
  provider: string
  label: string
  version?: string
  environmentId?: string
  expectedVersion?: string
  file?: File
}
const props = defineProps<{ environments: EnvOption[] }>()
const MAX_BYTES = 512 * 1024 * 1024
const PROVIDERS = [
  { id: 'NATIVE', name: '内置执行器', protocol: 'ReachAI 原生步骤，无需外部 CLI', builtIn: true },
  { id: 'CODEX', name: 'Codex CLI', protocol: 'OpenAI Codex CLI 执行协议', builtIn: false },
  { id: 'OPENCODE', name: 'OpenCode', protocol: 'OpenCode CLI 代理协议', builtIn: false },
  { id: 'DEEPSEEK_HARNESS', name: 'DeepSeek Harness', protocol: 'DeepSeek Harness CLI 协议', builtIn: false },
  { id: 'ANTIGRAVITY', name: 'Antigravity CLI', protocol: 'Antigravity CLI 执行协议', builtIn: false },
] as const
const snapshot = ref<ExecutorSnapshot | null>(null)
const loading = ref(false)
const mutating = ref(false)
const loadError = ref('')
const selectedProvider = ref<string | null>(null)
const selectedVersion = ref('')
const selectedEnvId = ref('')
const selectedFile = ref<File | null>(null)
const panelError = ref('')
const panelNotice = ref('')
const pendingConfirm = ref<PendingAction | null>(null)
const fileInputEl = ref<HTMLInputElement | null>(null)
function setFileInput(element: unknown) {
  fileInputEl.value = element instanceof HTMLInputElement ? element : null
}
let unmounted = false
let latestSeq = 0
const rows = computed(() => {
  const byId = new Map((snapshot.value?.executors ?? []).map((e) => [e.provider, e]))
  return PROVIDERS.map((p) => {
    const item = byId.get(p.id)
    if (p.builtIn)
      return {
        ...p,
        activeVersion: item?.activeVersion || '内置',
        previousVersion: '',
        enabled: item ? item.enabled : Boolean(snapshot.value?.enabled),
        allowed: item ? item.allowed : true,
        reason: item?.reason || '',
        versions: [] as ExecutorVersion[],
      }
    return {
      ...p,
      activeVersion: item?.activeVersion || '',
      previousVersion: item?.previousVersion || '',
      enabled: Boolean(item?.enabled),
      allowed: Boolean(item?.allowed),
      reason: item?.reason || '',
      versions: item?.versions ?? [],
    }
  })
})
const selectedRow = computed(
  () => rows.value.find((r) => !r.builtIn && r.id === selectedProvider.value) ?? null,
)
const currentVer = computed(
  () => selectedRow.value?.versions.find((v) => v.version === selectedVersion.value) ?? null,
)
watch(
  () => props.environments,
  (list) => {
    if (!list.some((e) => e.id === selectedEnvId.value)) selectedEnvId.value = list[0]?.id ?? ''
  },
  { immediate: true },
)
watch(selectedRow, (row) => {
  if (!row) {
    selectedVersion.value = ''
    return
  }
  if (!row.versions.some((v) => v.version === selectedVersion.value))
    selectedVersion.value =
      row.activeVersion && row.versions.some((v) => v.version === row.activeVersion)
        ? row.activeVersion
        : (row.versions[0]?.version ?? '')
})
watch([selectedVersion, selectedEnvId], () => {
  pendingConfirm.value = null
})
function unwrapSnapshot(res: { data: unknown }): ExecutorSnapshot {
  const raw = res.data as Partial<ExecutorSnapshot> | null
  if (!raw || typeof raw.revision !== 'number' || !Array.isArray(raw.executors))
    throw new Error('执行器快照格式无效')
  return raw as ExecutorSnapshot
}
function readError(err: unknown): string {
  const e = err as {
    response?: { data?: { message?: string; error?: string; detail?: string } | string }
    message?: string
  }
  const d = e?.response?.data
  if (typeof d === 'string' && d.trim()) return d.trim()
  return (d && typeof d === 'object' && (d.message || d.error || d.detail)) || e?.message || '请求失败'
}
function clearFile() {
  selectedFile.value = null
  if (fileInputEl.value) fileInputEl.value.value = ''
}
function formatEnv(id?: string, ver?: number) {
  if (!id) return ''
  const env = props.environments.find((e) => e.id === id)
  return `${env ? env.name : id}${ver !== undefined ? ` v${ver}` : ''}`
}
function rowState(row: (typeof rows.value)[number]) {
  if (!snapshot.value) return '未加载'
  if (row.builtIn) return '随平台提供'
  if (row.enabled && row.activeVersion) return row.reason ? '已启用 · 暂不可调度' : '可调度'
  if (row.versions.some((v) => v.verified)) return '已验证待启用'
  if (row.versions.some((v) => v.installed)) return '已安装待验证'
  if (row.versions.some((v) => v.available)) return '已预置待安装'
  return row.versions.length ? '目录待导入' : '目录为空'
}
async function fetchSnapshot() {
  if (loading.value || mutating.value) return
  const seq = ++latestSeq
  loading.value = true
  loadError.value = ''
  pendingConfirm.value = null
  try {
    const next = unwrapSnapshot(await controlRequest.get('/api/sandbox/executors'))
    if (!unmounted && seq === latestSeq) snapshot.value = next
  } catch (err) {
    if (!unmounted && seq === latestSeq) loadError.value = readError(err)
  } finally {
    if (!unmounted && seq === latestSeq) loading.value = false
  }
}
function toggleSelect(id: string) {
  panelError.value = ''
  panelNotice.value = ''
  pendingConfirm.value = null
  clearFile()
  selectedProvider.value = selectedProvider.value === id ? null : id
  const row = selectedRow.value
  selectedVersion.value = row
    ? row.activeVersion && row.versions.some((v) => v.version === row.activeVersion)
      ? row.activeVersion
      : (row.versions[0]?.version ?? '')
    : ''
}
function onFileChange(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0] ?? null
  panelError.value = ''
  panelNotice.value = ''
  pendingConfirm.value = null
  if (!file) {
    selectedFile.value = null
    return
  }
  if (file.size <= 0 || file.size > MAX_BYTES) {
    clearFile()
    panelError.value = file.size <= 0 ? '离线包为空，请重新选择' : '离线包超出 512 MiB 上限'
    return
  }
  selectedFile.value = file
}
function requestConfirm(action: ActionType | 'IMPORT') {
  const row = selectedRow.value
  const ver = currentVer.value
  if (!row || !snapshot.value || mutating.value) return
  panelError.value = ''
  panelNotice.value = ''
  if (action === 'IMPORT' && snapshot.value.canImport && ver && selectedFile.value)
    pendingConfirm.value = {
      action,
      provider: row.id,
      version: ver.version,
      file: selectedFile.value,
      label: `导入离线包「${selectedFile.value.name}」至 ${row.name} ${ver.version}`,
    }
  else if (action === 'INSTALL' && ver?.available)
    pendingConfirm.value = {
      action,
      provider: row.id,
      version: ver.version,
      label: `从可信预置目录安装 ${row.name} ${ver.version}`,
    }
  else if (action === 'TEST' && ver?.installed && selectedEnvId.value)
    pendingConfirm.value = {
      action,
      provider: row.id,
      version: ver.version,
      environmentId: selectedEnvId.value,
      label: `在「${formatEnv(selectedEnvId.value)}」运行 ${row.name} ${ver.version} 探针测试`,
    }
  else if (action === 'ACTIVATE' && ver?.installed && ver.verified && row.allowed)
    pendingConfirm.value = {
      action,
      provider: row.id,
      version: ver.version,
      label: `启用 ${row.name} 版本 ${ver.version}`,
    }
  else if (action === 'ROLLBACK' && row.previousVersion)
    pendingConfirm.value = {
      action,
      provider: row.id,
      expectedVersion: row.previousVersion,
      label: `将 ${row.name} 回滚至上一已验证版本 ${row.previousVersion}`,
    }
  else if (action === 'DISABLE' && (row.enabled || row.activeVersion))
    pendingConfirm.value = { action, provider: row.id, label: `停用执行器 ${row.name}` }
}
async function executeConfirmed() {
  const req = pendingConfirm.value
  const snap = snapshot.value
  if (!req || !snap || mutating.value) return
  const seq = ++latestSeq
  mutating.value = true
  panelError.value = ''
  panelNotice.value = ''
  try {
    let res: { data: unknown }
    if (req.action === 'IMPORT') {
      if (!req.file || req.file.size <= 0 || req.file.size > MAX_BYTES || !req.version)
        throw new Error('离线包参数无效')
      res = await controlRequest.post('/api/sandbox/executors/import', req.file, {
        params: {
          provider: req.provider,
          version: req.version,
          revision: String(snap.revision),
        },
        timeout: 190000,
        errorFeedback: 'local',
        headers: { 'Content-Type': 'application/octet-stream' },
      })
    } else {
      const body: Record<string, string | number> = {
        action: req.action,
        provider: req.provider,
        revision: snap.revision,
      }
      if (req.version) body.version = req.version
      if (req.action === 'TEST' && req.environmentId) body.environmentId = req.environmentId
      res = await controlRequest.post('/api/sandbox/executors', body, {
        timeout: 190000,
        errorFeedback: 'local',
      })
    }
    const next = unwrapSnapshot(res)
    if (unmounted || seq !== latestSeq) return
    snapshot.value = next
    pendingConfirm.value = null
    const ex = next.executors.find((e) => e.provider === req.provider)
    const ver = req.version ? ex?.versions.find((v) => v.version === req.version) : undefined
    if (req.action === 'INSTALL' || req.action === 'IMPORT') {
      if (ver?.installed) {
        if (req.action === 'IMPORT') clearFile()
        panelNotice.value = `版本 ${req.version} 已安装`
      } else panelError.value = ver?.detail || '服务端未确认已安装'
    } else if (req.action === 'TEST') {
      if (ver?.verified) panelNotice.value = `版本 ${req.version} 验证通过`
      else panelError.value = ver?.detail || '探针验证未通过'
    } else if (req.action === 'ACTIVATE') {
      if (ex?.enabled && ex.activeVersion === req.version) panelNotice.value = `已启用版本 ${req.version}`
      else panelError.value = ex?.reason || '服务端未确认启用'
    } else if (req.action === 'ROLLBACK') {
      if (ex && ex.activeVersion === req.expectedVersion) panelNotice.value = `已回滚至 ${ex.activeVersion}`
      else panelError.value = ex?.reason || '回滚未生效'
    } else if (ex && !ex.enabled) panelNotice.value = `已停用 ${req.provider}`
    else panelError.value = ex?.reason || '停用未生效'
  } catch (err) {
    if (!unmounted && seq === latestSeq) {
      panelError.value = readError(err)
      // A failed version probe revokes its old attestation and advances the revision.
      if (req.action === 'TEST') {
        try {
          snapshot.value = unwrapSnapshot(await controlRequest.get('/api/sandbox/executors'))
        } catch {
          panelError.value += ' · 请刷新后重试'
        }
      }
    }
  } finally {
    if (!unmounted && seq === latestSeq) mutating.value = false
  }
}
onMounted(fetchSnapshot)
onBeforeUnmount(() => {
  unmounted = true
})
</script>
<template>
  <LiquidGlassCard as="section" source="wallpaper" class="executors-console" data-testid="sandbox-executors">
    <div class="executors-head">
      <div>
        <h2>托管执行器版本目录</h2>
        <p class="sub">
          管理托管任务委派（Managed Executor）使用的可信单文件 CLI 版本；仅在托管后端启用 OpenSandbox 时按已激活版本调度，与本页的 Skill 脚本沙箱相互独立。
        </p>
      </div>
      <LiquidGlassButton
        size="small"
        :disabled="loading || mutating"
        data-testid="executors-refresh"
        @click="fetchSnapshot"
        >{{ loading ? '扫描中…' : '检查更新' }}</LiquidGlassButton
      >
    </div>
    <div class="status-bar" data-testid="executors-status-bar">
      <div class="status-meta">
        <span class="pill" :class="snapshot?.enabled ? 'ok' : 'muted'"
          >托管调度 {{ snapshot ? (snapshot.enabled ? '已启用' : '已停用') : '加载中' }}</span
        >
        <span class="meta-item"
          >托管后端：{{ snapshot?.backend === 'disabled' ? '未启用' : snapshot?.backend || '—' }}</span
        >
        <span class="meta-item">离线导入：{{ snapshot ? (snapshot.canImport ? '允许' : '关闭') : '-' }}</span>
        <span class="meta-item mono">修订 #{{ snapshot?.revision ?? '-' }}</span>
      </div>
    </div>
    <p v-if="loadError" class="msg error" role="alert" data-testid="executors-error">{{ loadError }}</p>
    <div class="table-wrap">
      <table class="exec-table" data-testid="executors-table">
        <thead>
          <tr>
            <th>执行器与协议</th>
            <th>当前版本</th>
            <th>就绪状态与原因</th>
            <th class="col-act">操作</th>
          </tr>
        </thead>
        <tbody>
          <template v-for="row in rows" :key="row.id">
            <tr :data-testid="`executor-row-${row.id}`" :class="{ active: selectedProvider === row.id }">
              <td>
                <div class="name">
                  {{ row.name }} <span class="code-tag">{{ row.id }}</span>
                </div>
                <div class="sub">{{ row.protocol }}</div>
              </td>
              <td class="mono">
                <div>{{ row.activeVersion || '未激活' }}</div>
                <div v-if="row.previousVersion" class="sub">前版本 {{ row.previousVersion }}</div>
              </td>
              <td>
                <div class="badges">
                  <span v-if="!row.builtIn" class="pill" :class="row.allowed ? 'ok' : 'warn'">{{
                    row.allowed ? '策略允许' : '策略禁用'
                  }}</span>
                  <span
                    class="pill"
                    :class="(row.enabled && row.activeVersion && !row.reason) || row.builtIn ? 'ok' : 'muted'"
                    >{{ rowState(row) }}</span
                  >
                </div>
                <div v-if="row.reason" class="sub warn-text">{{ row.reason }}</div>
              </td>
              <td class="col-act">
                <span v-if="row.builtIn" class="sub">内置免配置</span>
                <LiquidGlassButton
                  v-else
                  size="small"
                  :type="selectedProvider === row.id ? 'primary' : undefined"
                  :disabled="!snapshot"
                  :data-testid="`executor-manage-${row.id}`"
                  @click="toggleSelect(row.id)"
                  >{{ selectedProvider === row.id ? '收起' : '管理版本' }}</LiquidGlassButton
                >
              </td>
            </tr>
            <tr v-if="!row.builtIn && selectedProvider === row.id" class="panel-row">
              <td colspan="4">
                <div class="panel" data-testid="executor-panel">
                  <div v-if="!row.versions.length" class="empty-guide" data-testid="empty-catalog-guide">
                    当前尚未登记可用的 {{ row.name }} 执行器版本。请由平台运维导入已校验 SHA-256 的安装包清单后，再点击「检查更新」。
                  </div>
                  <div v-else class="panel-grid">
                    <label class="field"
                      ><span>目录版本</span
                      ><select
                        v-model="selectedVersion"
                        :disabled="mutating"
                        data-testid="executor-version-select"
                      >
                        <option v-for="v in row.versions" :key="v.version" :value="v.version">
                          {{ v.version }}（{{ v.installed ? '已安装' : v.available ? '可安装' : '需导入'
                          }}{{ v.verified ? ' · 已验证' : '' }}）
                        </option>
                      </select></label
                    >
                    <label class="field"
                      ><span>测试环境</span
                      ><select
                        v-model="selectedEnvId"
                        :disabled="mutating || !environments.length"
                        data-testid="executor-env-select"
                      >
                        <option v-if="!environments.length" value="">暂无可用环境</option>
                        <option v-for="env in environments" :key="env.id" :value="env.id">
                          {{ env.name }} (v{{ env.version }})
                        </option>
                      </select></label
                    >
                    <label class="field"
                      ><span>离线包导入（{{ snapshot?.canImport ? '≤512 MiB' : '后端已关闭' }}）</span
                      ><input
                        :ref="setFileInput"
                        type="file"
                        :disabled="mutating || !snapshot?.canImport || !currentVer"
                        data-testid="executor-import-file"
                        @change="onFileChange"
                    /></label>
                  </div>
                  <div v-if="currentVer" class="ver-meta">
                    <div class="badges">
                      <span
                        v-if="!currentVer.installed"
                        class="pill"
                        :class="currentVer.available ? 'ok' : 'muted'"
                        >{{ currentVer.available ? '预置源可用' : '无预置源' }}</span
                      >
                      <span class="pill" :class="currentVer.installed ? 'ok' : 'muted'">{{
                        currentVer.installed ? '已安装' : '未安装'
                      }}</span>
                      <span class="pill" :class="currentVer.verified ? 'ok' : 'muted'">{{
                        currentVer.verified
                          ? `已验证${currentVer.environmentId ? `（${formatEnv(currentVer.environmentId, currentVer.environmentVersion)}）` : ''}`
                          : '未验证'
                      }}</span>
                      <span
                        class="pill"
                        :class="row.enabled && row.activeVersion === currentVer.version ? 'ok' : 'muted'"
                        >{{
                          row.enabled && row.activeVersion === currentVer.version ? '当前激活' : '未激活'
                        }}</span
                      >
                    </div>
                    <div class="sha mono" data-testid="executor-version-sha">
                      SHA-256：{{ currentVer.sha256 }}
                    </div>
                    <div v-if="currentVer.detail" class="sub">{{ currentVer.detail }}</div>
                  </div>
                  <div class="actions">
                    <LiquidGlassButton
                      size="small"
                      :disabled="mutating || !currentVer?.available || !!currentVer?.installed"
                      data-testid="action-install"
                      @click="requestConfirm('INSTALL')"
                      >安装</LiquidGlassButton
                    >
                    <LiquidGlassButton
                      size="small"
                      :disabled="mutating || !snapshot?.canImport || !currentVer || !selectedFile"
                      data-testid="action-import"
                      @click="requestConfirm('IMPORT')"
                      >离线导入</LiquidGlassButton
                    >
                    <LiquidGlassButton
                      size="small"
                      :disabled="mutating || !currentVer?.installed || !selectedEnvId"
                      data-testid="action-test"
                      @click="requestConfirm('TEST')"
                      >检测版本</LiquidGlassButton
                    >
                    <LiquidGlassButton
                      size="small"
                      type="primary"
                      :disabled="
                        mutating ||
                        !currentVer?.installed ||
                        !currentVer?.verified ||
                        !row.allowed ||
                        currentVer.environmentId !== selectedEnvId
                      "
                      data-testid="action-activate"
                      @click="requestConfirm('ACTIVATE')"
                      >{{
                        row.enabled && row.activeVersion === currentVer?.version ? '重新启用' : '启用版本'
                      }}</LiquidGlassButton
                    >
                    <LiquidGlassButton
                      size="small"
                      :disabled="mutating || !row.previousVersion"
                      data-testid="action-rollback"
                      @click="requestConfirm('ROLLBACK')"
                      >回滚{{ row.previousVersion ? ` (${row.previousVersion})` : '' }}</LiquidGlassButton
                    >
                    <LiquidGlassButton
                      size="small"
                      :disabled="mutating || (!row.enabled && !row.activeVersion)"
                      data-testid="action-disable"
                      @click="requestConfirm('DISABLE')"
                      >停用</LiquidGlassButton
                    >
                  </div>
                  <div v-if="pendingConfirm" class="confirm-bar" data-testid="executor-confirm">
                    <span>请确认：{{ pendingConfirm.label }}？</span>
                    <div class="confirm-btns">
                      <LiquidGlassButton
                        size="small"
                        type="primary"
                        :disabled="mutating"
                        data-testid="executor-confirm-ok"
                        @click="executeConfirmed"
                        >{{ mutating ? '执行中…' : '确认执行' }}</LiquidGlassButton
                      >
                      <LiquidGlassButton
                        size="small"
                        :disabled="mutating"
                        data-testid="executor-confirm-cancel"
                        @click="pendingConfirm = null"
                        >取消</LiquidGlassButton
                      >
                    </div>
                  </div>
                  <p v-if="panelError" class="msg error" role="alert" data-testid="executor-panel-error">
                    {{ panelError }}
                  </p>
                  <p v-if="panelNotice" class="msg ok-msg" data-testid="executor-panel-notice">
                    {{ panelNotice }}
                  </p>
                </div>
              </td>
            </tr>
          </template>
        </tbody>
      </table>
    </div>
  </LiquidGlassCard>
</template>
<style scoped lang="scss">
.executors-console {
  display: flex;
  flex-direction: column;
  gap: 14px;
  color: var(--text-primary);
  font-size: 13.5px;
}

.executors-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;

  h2 {
    margin: 0;
    color: var(--text-primary);
    font-size: 16px;
    font-weight: 650;
    line-height: 1.35;
  }

  .sub {
    margin: 4px 0 0;
    line-height: 1.55;
  }
}

.status-bar,
.confirm-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.status-meta,
.badges,
.actions,
.confirm-btns {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.meta-item,
.sub {
  color: var(--text-secondary);
  font-size: 12.5px;
}

.table-wrap {
  overflow-x: auto;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
}

.exec-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 640px;
}

.exec-table th,
.exec-table td {
  padding: 11px 14px;
  text-align: left;
  vertical-align: middle;
  border-bottom: 1px solid var(--border-divider);
}

.exec-table th {
  padding-block: 9px;
  background: var(--surface-reading-header);
  font-size: 12px;
  font-weight: 600;
  color: var(--text-secondary);
}

.exec-table tbody tr:last-child td {
  border-bottom: none;
}

.exec-table tbody tr:not(.panel-row):hover {
  background: var(--surface-reading-hover);
}

.col-act {
  text-align: right;
  white-space: nowrap;
}

.name {
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.code-tag {
  font-family: var(--font-family-mono);
  font-size: 11px;
  padding: 1px 7px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
}

.pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: color-mix(in srgb, var(--text-primary) 6%, transparent);
  color: var(--text-secondary);
}

.pill.ok {
  color: var(--status-success);
  background: var(--status-success-soft);
  border-color: color-mix(in srgb, var(--status-success) 28%, transparent);
}

.pill.warn {
  color: var(--status-warning);
  background: var(--status-warning-soft);
  border-color: color-mix(in srgb, var(--status-warning) 28%, transparent);
}

.warn-text {
  margin-top: 3px;
  color: var(--status-warning);
}

.pill.muted {
  color: var(--text-secondary);
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  background: color-mix(in srgb, var(--surface-solid-control) 60%, var(--surface-glass-inset));
}

.panel-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 12px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 550;
  color: var(--text-primary);
}

.field select,
.field input {
  min-height: 34px;
  padding: 6px 10px;
  border: 1px solid var(--border-readable);
  border-radius: var(--radius-md);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 12.5px;
  transition: border-color var(--motion-duration-fast) ease;

  &:hover:not(:disabled) {
    border-color: var(--border-focus);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 1px;
  }

  &:disabled {
    opacity: 0.6;
    cursor: not-allowed;
  }
}

.ver-meta,
.empty-guide {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  font-size: 12.5px;
}

.sha {
  word-break: break-all;
  color: var(--text-secondary);
}

.mono {
  font-family: var(--font-family-mono);
  font-variant-numeric: tabular-nums;
}

.msg {
  margin: 0;
  padding: 9px 12px;
  border-radius: var(--radius-md);
  font-size: 12.5px;
}

.msg.error {
  background: var(--status-danger-soft);
  color: var(--status-danger);
}

.msg.ok-msg {
  background: var(--status-success-soft);
  color: var(--status-success);
}
</style>
