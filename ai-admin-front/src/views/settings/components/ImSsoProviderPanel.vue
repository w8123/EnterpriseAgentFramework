<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassNotice,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import {
  listImSsoProviders,
  saveImSsoProvider,
  type ImSsoProviderCode,
  type ImSsoProviderList,
  type ImSsoProviderView,
} from '@/api/platformAuth'

const loading = ref(false)
const saving = ref(false)
const loadError = ref('')
const list = ref<ImSsoProviderList | null>(null)
const dialogOpen = ref(false)

const form = reactive({
  code: 'wecom' as ImSsoProviderCode,
  label: '企业微信',
  active: false,
  corpId: '',
  agentId: '',
  appId: '',
  secret: '',
  secretPresent: false,
  authorizeUrl: '',
  apiBaseUrl: '',
  verifyFileName: '',
  verifyFileContent: '',
})

const providers = computed(() => list.value?.providers ?? [])
const isWecom = computed(() => form.code === 'wecom')
const mobileHomeUrl = computed(() => list.value?.publicOrigin || '')

async function reload() {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await listImSsoProviders()
    list.value = data
  } catch (error) {
    const failure = error as { response?: { data?: { message?: string } }; message?: string }
    loadError.value = failure?.response?.data?.message || failure?.message || '请检查网络后重试'
  } finally {
    loading.value = false
  }
}

function openEdit(row: ImSsoProviderView) {
  Object.assign(form, {
    code: row.code,
    label: row.label,
    active: row.active,
    corpId: row.corpId ?? '',
    agentId: row.agentId ?? '',
    appId: row.appId ?? '',
    secret: '',
    secretPresent: row.secretPresent,
    authorizeUrl: row.authorizeUrl ?? '',
    apiBaseUrl: row.apiBaseUrl ?? '',
    verifyFileName: row.verifyFileName ?? '',
    verifyFileContent: row.verifyFileContent ?? '',
  })
  dialogOpen.value = true
}

async function save() {
  saving.value = true
  try {
    await saveImSsoProvider(form.code, {
      label: form.label.trim() || undefined,
      active: form.active,
      corpId: isWecom.value ? form.corpId.trim() : undefined,
      agentId: isWecom.value ? form.agentId.trim() : undefined,
      appId: !isWecom.value ? form.appId.trim() : undefined,
      secret: form.secret.trim() || undefined,
      authorizeUrl: form.authorizeUrl.trim() || undefined,
      apiBaseUrl: form.apiBaseUrl.trim() || undefined,
      verifyFileName: isWecom.value ? form.verifyFileName.trim() : undefined,
      verifyFileContent: isWecom.value ? form.verifyFileContent.trim() : undefined,
    })
    ElMessage.success(form.active ? `已启用${form.label}移动端免登` : `已保存${form.label}配置（未启用）`)
    dialogOpen.value = false
    await reload()
  } catch (error) {
    const failure = error as { response?: { data?: { message?: string } }; message?: string }
    ElMessage.error(failure?.response?.data?.message || failure?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function copyText(value: string | undefined, label: string) {
  if (!value) return
  try {
    await navigator.clipboard.writeText(value)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.info(value)
  }
}

function summaryText(row: ImSsoProviderView) {
  if (row.code === 'wecom') {
    return row.corpId ? `CorpID: ${row.corpId}${row.agentId ? ` · AgentId: ${row.agentId}` : ''}` : '未配置企业 ID'
  }
  return row.appId ? `App ID: ${row.appId}` : '未配置飞书 App ID'
}

onMounted(reload)
</script>

<template>
  <section class="im-sso-panel" aria-labelledby="im-sso-panel-title">
    <header class="im-sso-panel__header">
      <div>
        <h2 id="im-sso-panel-title">企业微信 / 飞书移动端免登</h2>
        <p>
          把 ReachAI 挂到企业微信或飞书工作台后，管理者与员工在手机端点开即可静默免登进入移动工作台。
          若后台尚未登记某位用户的企微/飞书 ID，将自动弹出手机端账号密码登录页，首次登录成功后自动完成绑定（也可在「账号与权限」与「业务用户目录」中手动维护或解绑）。
        </p>
      </div>
    </header>

    <LiquidGlassNotice
      v-if="loadError"
      type="error"
      title="读取企微/飞书免登配置失败"
      :description="loadError"
    >
      <template #actions>
        <LiquidGlassButton :disabled="loading" @click="reload">重试</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>
    <LiquidGlassNotice
      v-else-if="list && !list.cipherAvailable"
      type="warning"
      title="服务器未配置加密密钥"
      description="需配置 REACHAI_INTERNAL_SERVICE_SECRET（或 REACHAI_BUSINESS_SSO_KEY_BASE64）后才能加密保存应用 Secret。"
    />

    <div v-if="list" class="im-sso-panel__endpoints">
      <div class="im-sso-panel__endpoint">
        <span>工作台应用主页地址</span>
        <code>{{ mobileHomeUrl }}</code>
        <LiquidGlassButton size="small" @click="copyText(mobileHomeUrl, '应用主页地址')">复制</LiquidGlassButton>
      </div>
      <div class="im-sso-panel__endpoint">
        <span>OAuth 授权回调地址（飞书重定向 URL / 企微可信域名）</span>
        <code>{{ list.callbackUrl }}</code>
        <LiquidGlassButton size="small" @click="copyText(list.callbackUrl, '授权回调地址')">复制</LiquidGlassButton>
      </div>
    </div>

    <LiquidGlassTable v-if="list" :loading="loading" :show-pagination="false" class="workbench-list-surface">
      <el-table :data="providers" row-key="code">
        <el-table-column label="移动端渠道" min-width="150">
          <template #default="{ row }">
            <strong>{{ row.label }}</strong> <code>{{ row.code }}</code>
          </template>
        </el-table-column>
        <el-table-column label="应用标识" min-width="240">
          <template #default="{ row }">
            <span class="im-sso-summary">{{ summaryText(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="140">
          <template #default="{ row }">
            <el-tag v-if="row.active" type="success" effect="light">已启用</el-tag>
            <el-tag v-else type="info" effect="light">未启用</el-tag>
            <el-tag v-if="!row.secretPresent" type="warning" effect="light" style="margin-left: 6px">未填密钥</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90" align="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">配置</el-button>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <AppDialog
      v-model="dialogOpen"
      :title="`配置${form.label}移动端免登`"
      width="640px"
    >
      <el-form :model="form" label-width="140px">
        <el-form-item label="启用免登">
          <el-switch v-model="form.active" />
        </el-form-item>

        <template v-if="isWecom">
          <el-form-item label="企业 ID (CorpID)" :required="form.active">
            <el-input v-model="form.corpId" placeholder="企业微信管理后台 → 我的企业 → 企业 ID，如 ww..." />
          </el-form-item>
          <el-form-item label="自建应用 AgentId" :required="form.active">
            <el-input v-model="form.agentId" placeholder="应用管理 → 自建应用 → AgentId，如 1000002" />
          </el-form-item>
          <el-form-item label="应用 Secret" :required="form.active && !form.secretPresent">
            <el-input
              v-model="form.secret"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="form.secretPresent ? '已加密保存，留空保持不变' : '自建应用的 Secret'"
            />
          </el-form-item>
          <el-form-item label="域名校验文件名">
            <el-input v-model="form.verifyFileName" placeholder="可选，例如 WW_verify_AbCd1234.txt" />
            <div class="form-hint">企微配置「网页授权及 JS-SDK 可信域名」时无需登录服务器传文件，把文件名和文本填在这里即可自动响应校验。</div>
          </el-form-item>
          <el-form-item v-if="form.verifyFileName" label="域名校验文件内容">
            <el-input v-model="form.verifyFileContent" placeholder="WW_verify_xxx.txt 文件内的校验字符串" />
          </el-form-item>
        </template>

        <template v-else>
          <el-form-item label="飞书应用 App ID" :required="form.active">
            <el-input v-model="form.appId" placeholder="飞书开放平台 → 企业自建应用 → App ID，如 cli_..." />
          </el-form-item>
          <el-form-item label="应用 App Secret" :required="form.active && !form.secretPresent">
            <el-input
              v-model="form.secret"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="form.secretPresent ? '已加密保存，留空保持不变' : '飞书应用的 App Secret'"
            />
          </el-form-item>
        </template>

        <el-form-item label="授权页地址">
          <el-input v-model="form.authorizeUrl" placeholder="默认官方地址，私有化部署可按需覆盖" />
        </el-form-item>
        <el-form-item label="开放接口地址">
          <el-input v-model="form.apiBaseUrl" placeholder="默认官方地址，国际版 Lark 可填 https://open.larksuite.com" />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="dialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" @click="save">保存</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>

<style scoped lang="scss">
.im-sso-panel {
  display: grid;
  gap: 12px;
  min-width: 0;
}
.im-sso-panel__header h2 {
  margin: 0 0 4px;
  color: var(--text-primary);
  font-size: 16px;
  font-weight: 650;
}
.im-sso-panel__header p {
  max-width: 780px;
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}
.im-sso-panel__endpoints {
  display: grid;
  gap: 6px;
}
.im-sso-panel__endpoint {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  color: var(--text-secondary);
  font-size: 13px;
}
.im-sso-panel__endpoint code,
code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  color: var(--text-secondary);
  overflow-wrap: anywhere;
}
.im-sso-summary {
  color: var(--text-secondary);
  overflow-wrap: anywhere;
}
.form-hint {
  width: 100%;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}
</style>
