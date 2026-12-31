<template>
  <section class="identity-panel">
    <LiquidGlassTable
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="account-table"
      :loading="loading"
      :total="filteredAccounts.length"
      :page-sizes="[20, 50, 100]"
      :show-pagination="filteredAccounts.length > 20"
      pagination-label="人员分页"
    >
      <template #toolbar>
        <div class="panel-toolbar">
          <div class="panel-toolbar__filters">
            <LiquidGlassInput v-model="keyword" clearable :prefix-icon="Search" placeholder="搜索姓名、工号、账号或业务身份" aria-label="搜索人员" />
            <LiquidGlassSelect v-model="statusFilter" class="compact-filter" dropdown-title="账号状态" aria-label="账号状态">
              <el-option label="全部状态" value="ALL" />
              <el-option label="启用" value="ACTIVE" />
              <el-option label="停用" value="INACTIVE" />
            </LiquidGlassSelect>
            <LiquidGlassSelect v-model="sourceFilter" class="compact-filter" dropdown-title="账号来源" aria-label="账号来源">
              <el-option label="全部来源" value="ALL" />
              <el-option label="本地账号" value="LOCAL" />
              <el-option label="外部身份" value="EXTERNAL" />
            </LiquidGlassSelect>
          </div>

        </div>
      </template>
      <el-table :data="pagedAccounts" row-key="id">
        <el-table-column label="人员 / 工号" min-width="165">
          <template #default="{ row }">
            <button class="identity-cell" @click="emit('inspect', row)">
              <span class="identity-avatar">{{ initials(row) }}</span>
              <div>
                <strong>{{ row.displayName || row.username }}</strong>
                <span>{{ directoryIndexValue.profiles.get(row.id)?.employeeNo || row.username }}</span>
              </div>
            </button>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" effect="light">
              {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="组织 / 岗位" min-width="164" show-overflow-tooltip>
          <template #default="{ row }">
            <div v-for="job in directoryIndexValue.people.get(row.id)?.appointments" :key="job.orgId + ':' + job.positionId">
              {{ directoryIndexValue.byId.get(job.orgId)?.name }}<span class="muted">{{ job.positionId ? ' · ' + directoryIndexValue.byId.get(job.positionId)?.name : '' }}</span>
            </div>
            <span v-if="!directoryIndexValue.people.get(row.id)?.appointments.length" class="muted">未分配</span>
          </template>
        </el-table-column>
        <el-table-column label="来源 / 业务身份" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="source-label">
              <el-icon><Key v-if="row.sourceProvider === 'LOCAL'" /><Connection v-else /></el-icon>
              {{ sourceName(row) }}
              <el-tag v-if="directoryIndexValue.identities.has(row.id)" size="small" effect="plain">{{ directoryIndexValue.identities.get(row.id)?.length }} 个</el-tag>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="直接授权" min-width="165">
          <template #default="{ row }">
            <span v-if="!hasGrantSnapshot(row)" class="muted">授权数据不完整，请刷新</span>
            <div v-else-if="row.grants.length" class="tag-list">
              <el-tag
                v-for="grant in grantSummaries(row)"
                :key="`${grant.roleId}-${grant.scopeType}`"
                effect="plain"
                size="small"
              >
                {{ grant.roleName || grant.roleCode }} · {{ grant.scopeType === 'GLOBAL' ? '全局' : grant.scopeSummary }}
              </el-tag>
            </div>
            <span v-else class="muted">无直接授权</span>
          </template>
        </el-table-column>
        <el-table-column v-if="audit" label="活跃会话" width="92" align="center">
          <template #default="{ row }">
            <span class="session-count" :class="{ active: row.activeSessionCount > 0 }">
              {{ row.activeSessionCount || 0 }}
            </span>
          </template>
        </el-table-column>
        <el-table-column v-if="audit" label="最近登录" width="165">
          <template #default="{ row }">{{ formatTime(row.lastLoginAt, '从未登录') }}</template>
        </el-table-column>
        <el-table-column label="操作" width="148" fixed="right" align="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="emit('inspect', row)">详情</el-button>
            <el-button v-if="!audit" link type="primary" :disabled="!canOpenGrants(row)" @click="openGrants(row)">授权</el-button>
            <el-button v-else link type="danger" @click="revokeSessions(row)">撤销</el-button>
            <el-dropdown trigger="click" @command="handleAccountCommand($event, row)">
              <el-button link :icon="MoreFilled" aria-label="更多账号操作" />
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="edit" :icon="Edit">编辑资料</el-dropdown-item>
                  <el-dropdown-item
                    v-if="row.sourceProvider === 'LOCAL'"
                    command="password"
                    :icon="Key"
                  >重置密码</el-dropdown-item>
                  <el-dropdown-item
                    command="revoke"
                    :icon="SwitchButton"
                    :disabled="row.activeSessionCount === 0 && !directory.connected.includes(row.id)"
                    divided
                  >撤销会话与 AI 连接</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="未找到匹配的人员" />
        </template>
      </el-table>
    </LiquidGlassTable>

    <AppDialog
      v-model="accountDialogOpen"
      :title="accountDialogMode === 'create' ? '新建人员' : '编辑人员资料'"
      :description="accountDialogMode === 'create' ? '新建后即有个人空间，项目和工作台按角色开放。' : '用户名和身份来源不可修改；停用后撤销其平台会话和 AI 连接。'"
      width="720px"
      destroy-on-close
    >
      <el-form label-position="top" class="account-form">
        <div class="form-grid">
          <el-form-item label="用户名" required>
            <el-input
              v-model="accountForm.username"
              :disabled="accountDialogMode === 'edit'"
              maxlength="96"
              placeholder="例如 zhang.san"
            />
          </el-form-item>
          <el-form-item label="姓名 / 显示名" required>
            <el-input v-model="accountForm.displayName" maxlength="128" />
          </el-form-item>
          <el-form-item label="邮箱">
            <el-input v-model="accountForm.email" maxlength="128" />
          </el-form-item>
          <el-form-item label="手机号">
            <el-input v-model="accountForm.mobile" maxlength="64" />
          </el-form-item>
          <el-form-item label="企业微信 UserID">
            <el-input
              v-model="accountForm.wecomUserId"
              clearable
              maxlength="128"
              placeholder="企微通讯录成员账号，清空则解绑"
            />
          </el-form-item>
          <el-form-item label="飞书用户 ID / OpenID">
            <el-input
              v-model="accountForm.feishuUserId"
              clearable
              maxlength="128"
              placeholder="飞书 user_id 或 ou_...，清空则解绑"
            />
          </el-form-item>
          <el-form-item v-if="accountDialogMode === 'create' && ssoOptions.length" label="登录方式">
            <el-radio-group v-model="accountForm.loginMode">
              <el-radio-button value="LOCAL">平台密码</el-radio-button>
              <el-radio-button value="SSO">用业务系统账号</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <template v-if="accountDialogMode === 'create' && accountForm.loginMode === 'SSO'">
            <el-form-item label="业务系统登录" required>
              <el-select v-model="accountForm.loginProvider" placeholder="选择">
                <el-option v-for="item in ssoOptions" :key="item.code" :label="item.label" :value="item.code" />
              </el-select>
            </el-form-item>
            <el-form-item label="业务系统账号 ID" required>
              <el-input v-model="accountForm.loginSubject" maxlength="128" placeholder="例如芋道用户编号 1" />
              <div class="field-help">这个人用业务系统账号登录后直接进管理端，不需要平台密码。</div>
            </el-form-item>
          </template>
          <el-form-item v-if="accountDialogMode === 'create' && accountForm.loginMode === 'LOCAL'" label="初始密码" required>
            <el-input v-model="accountForm.password" type="password" show-password autocomplete="new-password" />
            <div class="field-help" :class="{ 'has-error': accountForm.password && passwordIssues.length }">
              12–128 位，至少包含大写、小写、数字、符号中的三类
            </div>
          </el-form-item>
          <el-form-item label="账号状态">
            <el-radio-group v-model="accountForm.status">
              <el-radio-button value="ACTIVE">启用</el-radio-button>
              <el-radio-button
                value="INACTIVE"
                :disabled="accountDialogMode === 'edit' && editingAccountId === currentUserId"
              >停用</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </div>

        <ResourceImpactPanel v-if="deactivating && editingAccountId" subject-type="USER" :subject-id="editingAccountId"
          @checked="handoffClear = $event" />
        <el-alert v-if="accountError" type="warning" :closable="false" :title="accountError" />
        <template v-if="accountDialogMode === 'create'">
          <el-divider content-position="left">初始角色授权（可选）</el-divider>
          <PlatformGrantEditor v-model="accountGrants" :roles="roles" />
        </template>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="accountDialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :disabled="deactivating && !handoffClear" :loading="saving" @click="submitAccount">
          {{ accountDialogMode === 'create' ? '创建账号' : '保存资料' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>

    <AppDialog
      v-model="grantDialogOpen"
      title="角色与数据范围"
      :description="grantAccount ? `为 ${grantAccount.displayName || grantAccount.username} 配置权限包及其生效范围。项目权限优先使用指定项目，避免无意授予全局访问。` : ''"
      width="920px"
      destroy-on-close
    >
      <LiquidGlassNotice
        v-if="grantAccount?.status !== 'ACTIVE'"
        type="warning"
        title="停用账号不能调整授权；请先启用账号。"
        source="backdrop"
      />
      <LiquidGlassNotice
        v-else-if="!canSaveGrants"
        type="warning"
        title="授权数据已变化或不完整，请刷新后重新编辑。"
        source="backdrop"
      />
      <PlatformGrantEditor v-else v-model="editingGrants" :roles="roles" />
      <template #footer>
        <LiquidGlassButton @click="grantDialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :loading="saving"
          :disabled="!canSaveGrants"
          @click="saveGrants"
        >保存授权</LiquidGlassButton>
      </template>
    </AppDialog>

    <AppDialog
      v-model="passwordDialogOpen"
      title="重置本地密码"
      :description="passwordAccount ? `将为 ${passwordAccount.displayName || passwordAccount.username} 设置新密码，并立即撤销其全部登录会话。` : ''"
      width="500px"
      destroy-on-close
    >
      <el-form label-position="top">
        <el-form-item label="新密码" required>
          <el-input v-model="newPassword" type="password" show-password autocomplete="new-password" />
          <div class="field-help" :class="{ 'has-error': newPassword && resetPasswordIssues.length }">
            12–128 位，至少包含大写、小写、数字、符号中的三类
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="passwordDialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="danger" :loading="saving" @click="submitPasswordReset">重置并下线</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Connection,
  Edit,
  Key,
  MoreFilled,
  Search,
  SwitchButton,
} from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect, LiquidGlassTable, LiquidGlassNotice } from '@/components/common/liquid-glass'
import {
  createPlatformAccount,
  listBusinessSsoProviders,
  type BusinessSsoProviderView,
  resetPlatformAccountPassword,
  revokePlatformAccountSessions,
  savePlatformUserRoleGrants,
  updatePlatformAccount,
  type PlatformAccountUserView,
  type PlatformRoleManagementView,
} from '@/api/platformAuth'
import ResourceImpactPanel from '../personnel/ResourceImpactPanel.vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { passwordPolicyIssues } from '@/auth/platformAccountManagement'
import { useProjectStore } from '@/store/project'
import {
  editorRowsToCommands,
  grantsToEditorRows,
  groupGrantsForDisplay,
  supportsIndependentScope,
  type PlatformGrantEditorRow,
} from '@/utils/platformUserGrants'
import { directoryIndex, type Directory } from '../personnel/directory'
import PlatformGrantEditor from './PlatformGrantEditor.vue'

const props = defineProps<{
  accounts: PlatformAccountUserView[]
  roles: PlatformRoleManagementView[]
  loading: boolean
  directory: Directory
  audit?: boolean
}>()

const emit = defineEmits<{ changed: []; inspect: [PlatformAccountUserView] }>()
const directoryIndexValue = computed(() => directoryIndex(props.directory))
function sourceName(row: PlatformAccountUserView) {
  const labels: Record<string, string> = { IAM: 'IAM 同步', SDK: '业务系统', EXCEL: 'Excel 导入', LOCAL: '本地', MANUAL: '手动建档' }
  const source = directoryIndexValue.value.profiles.get(row.id)?.origin ?? row.sourceProvider
  return labels[source] || ssoSourceLabel(row)
}
defineExpose({ openCreate })
const projectStore = useProjectStore()
const keyword = ref('')
const statusFilter = ref('ALL')
const sourceFilter = ref('ALL')
const currentPage = ref(1)
const pageSize = ref(20)
const saving = ref(false)
const accountDialogOpen = ref(false)
const accountDialogMode = ref<'create' | 'edit'>('create')
const editingAccountId = ref<number | null>(null)
const accountGrants = ref<PlatformGrantEditorRow[]>([])
const grantRevision = ref('')
const grantDialogOpen = ref(false)
const grantAccount = ref<PlatformAccountUserView | null>(null)
const editingGrants = ref<PlatformGrantEditorRow[]>([])
const passwordDialogOpen = ref(false)
const passwordAccount = ref<PlatformAccountUserView | null>(null)
const newPassword = ref('')

interface AccountFormState {
  username: string
  displayName: string
  email: string
  mobile: string
  wecomUserId: string
  feishuUserId: string
  password: string
  status: 'ACTIVE' | 'INACTIVE'
  loginMode: 'LOCAL' | 'SSO'
  loginProvider: string
  loginSubject: string
}

const accountForm = reactive<AccountFormState>({
  username: '',
  displayName: '',
  email: '',
  mobile: '',
  wecomUserId: '',
  feishuUserId: '',
  password: '',
  status: 'ACTIVE',
  loginMode: 'LOCAL',
  loginProvider: '',
  loginSubject: '',
})
const startedActive = ref(false)
const handoffClear = ref(false)
const accountError = ref('')
const deactivating = computed(() => accountDialogOpen.value && accountDialogMode.value === 'edit'
  && startedActive.value && accountForm.status === 'INACTIVE')
watch([editingAccountId, deactivating], () => {
  handoffClear.value = false
  accountError.value = ''
}, { flush: 'sync' })
watch(platformSessionId, () => {
  accountDialogOpen.value = false
  grantDialogOpen.value = false
  grantAccount.value = null
  editingGrants.value = []
}, { flush: 'sync' })
const ssoOptions = ref<BusinessSsoProviderView[]>([])

async function loadSsoOptions() {
  try {
    const { data } = await listBusinessSsoProviders()
    ssoOptions.value = data?.providers ?? []
  } catch {
    ssoOptions.value = []
  }
}

function ssoSourceLabel(account: PlatformAccountUserView) {
  const provider = ssoOptions.value.find((item) => item.code === account.sourceProvider)
  const name = provider?.label ?? account.sourceProvider
  return account.loginSubject ? `${name}（${account.loginSubject}）` : name
}

onMounted(loadSsoOptions)

const currentUserId = computed(() => platformSessionUser.value?.userId ?? null)
const passwordIssues = computed(() => passwordPolicyIssues(accountForm.password))
const resetPasswordIssues = computed(() => passwordPolicyIssues(newPassword.value))

const filteredAccounts = computed(() => {
  const term = keyword.value.trim().toLowerCase()
  return props.accounts.filter((account) => {
    if (statusFilter.value !== 'ALL' && account.status !== statusFilter.value) return false
    if (sourceFilter.value === 'LOCAL' && account.sourceProvider !== 'LOCAL') return false
    if (sourceFilter.value === 'EXTERNAL' && account.sourceProvider === 'LOCAL') return false
    if (!term) return true
    return [account.username, account.displayName, account.email, account.mobile, account.wecomUserId, account.feishuUserId,
      directoryIndexValue.value.profiles.get(account.id)?.employeeNo,
      ...(directoryIndexValue.value.identities.get(account.id) ?? []).flatMap(i => [i.projectCode, i.externalUserId])]
      .some((value) => value?.toLowerCase().includes(term))
  })
})

const pagedAccounts = computed(() => {
  const offset = (currentPage.value - 1) * pageSize.value
  return filteredAccounts.value.slice(offset, offset + pageSize.value)
})

watch([keyword, statusFilter, sourceFilter, () => props.accounts], () => { currentPage.value = 1 })

function resetAccountForm() {
  Object.assign(accountForm, {
    username: '', displayName: '', email: '', mobile: '', wecomUserId: '', feishuUserId: '',
    password: '', status: 'ACTIVE', loginMode: 'LOCAL', loginProvider: '', loginSubject: '',
  })
  accountGrants.value = []
  editingAccountId.value = null
}

function openCreate() {
  resetAccountForm()
  accountDialogMode.value = 'create'
  accountDialogOpen.value = true
}

function openEdit(account: PlatformAccountUserView) {
  accountDialogMode.value = 'edit'
  editingAccountId.value = account.id
  startedActive.value = account.status === 'ACTIVE'
  Object.assign(accountForm, {
    username: account.username,
    displayName: account.displayName || account.username,
    email: account.email || '',
    mobile: account.mobile || '',
    wecomUserId: account.wecomUserId || '',
    feishuUserId: account.feishuUserId || '',
    password: '',
    status: account.status as 'ACTIVE' | 'INACTIVE',
  })
  accountDialogOpen.value = true
}

function hasGrantSnapshot(account: PlatformAccountUserView) {
  return Array.isArray(account.grants) && account.grants.every(grant =>
    Number.isSafeInteger(grant?.roleId) && grant.roleId > 0
    && typeof grant.scopeType === 'string' && !!grant.scopeType.trim()
    && typeof grant.scopeValue === 'string' && !!grant.scopeValue.trim())
}

function canOpenGrants(account: PlatformAccountUserView) {
  const revision = props.directory.revision
  return !props.audit && !props.loading && typeof revision === 'string' && !!revision.trim() && hasGrantSnapshot(account)
}

const canSaveGrants = computed(() => {
  const account = props.accounts.find(item => item.id === grantAccount.value?.id)
  return grantDialogOpen.value && grantRevision.value === props.directory.revision
    && grantAccount.value?.status === 'ACTIVE' && account?.status === 'ACTIVE' && canOpenGrants(account)
})

function openGrants(account: PlatformAccountUserView) {
  if (!canOpenGrants(account)) return
  grantAccount.value = account
  grantRevision.value = props.directory.revision
  editingGrants.value = grantsToEditorRows(account.grants, projectStore.projects)
  grantDialogOpen.value = true
}

function openPasswordReset(account: PlatformAccountUserView) {
  passwordAccount.value = account
  newPassword.value = ''
  passwordDialogOpen.value = true
}

function grantSummaries(account: PlatformAccountUserView) {
  return groupGrantsForDisplay(account.grants, projectStore.projects)
}

function grantCommands(rows: PlatformGrantEditorRow[]) {
  if (rows.some(row => row.preservedGrants?.length)) {
    ElMessage.warning('存在冲突或不支持的角色范围，请先核对并处理原授权')
    return
  }
  if (rows.some((row) => !row.roleId)) {
    ElMessage.warning('每条授权都需要选择角色')
    return
  }
  if (rows.some((row) => row.scopeType === 'PROJECT' && !row.projectIds.length)) {
    ElMessage.warning('指定项目的授权至少需要选择一个项目')
    return
  }
  if (rows.some(row => row.scopeType === 'INDEPENDENT'
    && !supportsIndependentScope(props.roles.find(role => role.id === row.roleId)))) {
    ElMessage.warning('独立资源仅支持权限匹配的自定义角色，请检查角色权限。')
    return
  }
  const roleIds = rows.map((row) => row.roleId)
  if (new Set(roleIds).size !== roleIds.length) {
    ElMessage.warning('同一角色请只添加一次；多个项目可在同一行多选')
    return
  }
  try {
    return editorRowsToCommands(rows, projectStore.projects)
  } catch (error) {
    ElMessage.warning(error instanceof Error ? error.message : '请检查授权项目编码')
  }
}

async function submitAccount() {
  if (!accountDialogOpen.value || saving.value || (deactivating.value && !handoffClear.value)) return
  const session = platformSessionId.value
  const targetId = editingAccountId.value
  accountError.value = ''
  if (!accountForm.displayName.trim()) return ElMessage.warning('请输入姓名或显示名')
  if (accountDialogMode.value === 'create') {
    if (!accountForm.username.trim()) return ElMessage.warning('请输入用户名')
    if (accountForm.loginMode === 'SSO') {
      if (!accountForm.loginProvider) return ElMessage.warning('请选择业务系统登录')
      if (!accountForm.loginSubject.trim()) return ElMessage.warning('请输入业务系统账号 ID')
    } else if (passwordIssues.value.length) {
      return ElMessage.warning(passwordIssues.value[0])
    }
  }

  saving.value = true
  try {
    if (accountDialogMode.value === 'create') {
      const grants = grantCommands(accountGrants.value)
      if (!grants) return
      await createPlatformAccount({
        username: accountForm.username,
        displayName: accountForm.displayName,
        email: accountForm.email || undefined,
        mobile: accountForm.mobile || undefined,
        password: accountForm.loginMode === 'SSO' ? undefined : accountForm.password,
        status: accountForm.status,
        grants,
        loginProvider: accountForm.loginMode === 'SSO' ? accountForm.loginProvider : undefined,
        loginSubject: accountForm.loginMode === 'SSO' ? accountForm.loginSubject.trim() : undefined,
        wecomUserId: accountForm.wecomUserId.trim() || undefined,
        feishuUserId: accountForm.feishuUserId.trim() || undefined,
      })
      ElMessage.success('人员已创建')
    } else if (editingAccountId.value != null) {
      await updatePlatformAccount(editingAccountId.value, {
        displayName: accountForm.displayName,
        email: accountForm.email || undefined,
        mobile: accountForm.mobile || undefined,
        status: accountForm.status,
        wecomUserId: accountForm.wecomUserId.trim(),
        feishuUserId: accountForm.feishuUserId.trim(),
      })
      if (session !== platformSessionId.value || targetId !== editingAccountId.value) return
      ElMessage.success('账号资料已保存')
    }
    accountDialogOpen.value = false
    emit('changed')
  } catch (cause) {
    if (session !== platformSessionId.value || targetId !== editingAccountId.value) return
    const status = (cause as { response?: { status?: number } })?.response?.status
    if (deactivating.value && status === 409) {
      handoffClear.value = false
      accountError.value = '停用未完成，请重新检查负责的独立资源并核对账号状态。'
    } else accountError.value = '无法确认账号保存结果，请刷新人员列表核对。'
  } finally {
    saving.value = false
  }
}

async function saveGrants() {
  if (saving.value || !grantAccount.value || !canSaveGrants.value) return
  const grants = grantCommands(editingGrants.value)
  if (!grants) return
  saving.value = true
  try {
    await savePlatformUserRoleGrants(
      grantAccount.value.id,
      grants,
      grantRevision.value,
    )
    ElMessage.success('角色授权已更新')
    grantDialogOpen.value = false
    emit('changed')
  } finally {
    saving.value = false
  }
}

async function submitPasswordReset() {
  if (!passwordAccount.value) return
  if (resetPasswordIssues.value.length) return ElMessage.warning(resetPasswordIssues.value[0])
  saving.value = true
  try {
    const { data } = await resetPlatformAccountPassword(passwordAccount.value.id, newPassword.value)
    ElMessage.success(`密码已重置，已撤销 ${data.revokedSessions} 个会话，并断开平台 AI 连接`)
    passwordDialogOpen.value = false
    emit('changed')
  } finally {
    saving.value = false
  }
}

async function revokeSessions(account: PlatformAccountUserView) {
  try {
    await ElMessageBox.confirm(
      `将立即撤销 ${account.displayName || account.username} 的 ${account.activeSessionCount} 个平台登录会话，并断开其所有平台 AI 连接。是否继续？`,
      '撤销登录会话',
      { type: 'warning', confirmButtonText: '确认撤销' },
    )
  } catch {
    return
  }
  const { data } = await revokePlatformAccountSessions(account.id)
  ElMessage.success(`已撤销 ${data.revokedSessions} 个会话，并断开平台 AI 连接`)
  emit('changed')
}

function handleAccountCommand(command: string, account: PlatformAccountUserView) {
  if (command === 'edit') openEdit(account)
  if (command === 'password') openPasswordReset(account)
  if (command === 'revoke') void revokeSessions(account)
}

function initials(account: PlatformAccountUserView) {
  return (account.displayName || account.username).trim().slice(0, 2).toUpperCase()
}

function formatTime(value?: string, fallback = '-') {
  if (!value) return fallback
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false })
}
</script>

<style scoped lang="scss">
.identity-panel {
  display: flex;
  min-height: 100%;
  flex-direction: column;
  gap: 16px;
}

.panel-toolbar,
.panel-toolbar__filters {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.panel-toolbar__filters {
  flex: 1;
  justify-content: flex-start;

  > .liquid-glass-input {
    width: min(420px, 100%);
  }
}

.compact-filter {
  width: 132px;
}

.panel-toolbar {
  width: 100%;
}

.account-table {
  min-height: 0;
}

.identity-cell {
  background:none; border:none; padding:0; font:inherit; color:inherit; text-align:left; cursor:pointer; max-width:100%;
  display: flex;
  align-items: center;
  gap: 11px;

  > div {
    display: grid;
    min-width: 0;
    gap: 2px;
  }

  strong,
  span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  span {
    color: var(--text-secondary);
    font-size: 12px;
  }
}

.identity-avatar {
  display: grid;
  width: 34px;
  height: 34px;
  flex: 0 0 auto;
  place-items: center;
  border: 1px solid rgb(var(--brand-primary-rgb) / 0.22);
  border-radius: 10px;
  color: var(--brand-active);
  background: rgb(var(--brand-selected-rgb) / 0.52);
  font-size: 12px;
  font-weight: 800;
}

.source-label,
.tag-list {
  display: flex;
  align-items: center;
  gap: 6px;
}

.tag-list {
  flex-wrap: wrap;
}

.muted,
.field-help {
  color: var(--text-secondary);
  font-size: 12px;
}

.session-count {
  display: inline-grid;
  min-width: 28px;
  height: 28px;
  place-items: center;
  border-radius: 8px;
  background: var(--surface-glass-control);

  &.active {
    color: var(--brand-active);
    background: rgb(var(--brand-selected-rgb) / 0.62);
    font-weight: 700;
  }
}

.account-form {
  min-height: 260px;
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 18px;
}

.field-help {
  margin-top: 5px;
  line-height: 1.45;
}

.field-help.has-error {
  color: var(--el-color-danger);
}

@media (max-width: 820px) {
  .panel-toolbar,
  .panel-toolbar__filters {
    align-items: stretch;
    flex-direction: column;
  }

  .panel-toolbar__filters > .liquid-glass-input,
  .compact-filter,
  .panel-toolbar > .liquid-glass-button {
    width: 100%;
  }

  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
