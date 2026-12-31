<script setup lang="ts">
import { computed, ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Delete } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { controlRequest } from '@/api/request'
import { listBusinessSsoProviders, type BusinessSsoProviderView, type PlatformAccountUserView } from '@/api/platformAuth'
import { passwordPolicyIssues } from '@/auth/platformAccountManagement'
import { directoryIndex, root, type Directory, type Derived, type Identity } from './directory'
import AccessCheck from './AccessCheck.vue'

const props = defineProps<{ account: PlatformAccountUserView; accounts: PlatformAccountUserView[]; directory: Directory }>()
const emit = defineEmits<{ close: []; changed: [] }>()
const tab = ref('profile')
const index = directoryIndex(props.directory)
const id = props.account.id
const profile = index.profiles.get(id)
const person = index.people.get(id)
const identities = index.identities.get(id) ?? []
const url = root + '/' + id
const revision = props.directory.revision
const draft = reactive({
  revision, employeeNo: profile?.employeeNo ?? '',
  appointments: (person?.appointments ?? []).map(a => ({ ...a })),
  teamIds: [...(person?.teamIds ?? [])],
})
const orgs = props.directory.units.filter(u => u.kind === 'ORG')
const positions = props.directory.units.filter(u => u.kind === 'POSITION')
const teams = props.directory.units.filter(u => u.kind === 'TEAM')
const busy = ref(false)
const login = reactive({ username: '', password: '', loginProvider: '', loginSubject: '' })
const options = ref<BusinessSsoProviderView[]>([])
const canEnable = ['EXCEL', 'SDK', 'IAM'].includes(props.account.sourceProvider)
const linkTarget = ref<number>()
const reason = ref('')
const candidates = computed(() => props.accounts.filter(u => u.id !== id && u.status === 'ACTIVE'))
const grouped = new Map<number, Identity[]>()
for (const identity of identities) {
  if (!grouped.has(identity.businessId)) grouped.set(identity.businessId, [])
  grouped.get(identity.businessId)!.push(identity)
}
const businessGroups = Array.from(grouped, ([businessId, rows]) => ({
  businessId,
  rows,
  detachable: rows.every(row => row.detachable),
  accounts: rows.map(({ projectCode, externalUserId }) => ({ projectCode, externalUserId })),
  summary: rows.map(row => `${row.projectCode} · ${row.externalUserId}`).join('、'),
}))
onMounted(async () => {
  if (canEnable) options.value = (await listBusinessSsoProviders()).data.providers
})
async function commit(action: () => Promise<unknown>) {
  if (busy.value) return
  busy.value = true
  try {
    await action()
    ElMessage.success('变更已保存')
    emit('changed')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error('未能保存，请核对资料和最新授权后重试')
  } finally { busy.value = false }
}
function save() {
  if (draft.appointments.some(a => !a.orgId)) return ElMessage.warning('请选择任职组织')
  return commit(async () => {
    const payload = JSON.parse(JSON.stringify(draft))
    const { data } = await controlRequest.post<{ before: Derived[]; after: Derived[] }>(url + '/preview', payload)
    const key = (d: Derived) => d.project + ' · ' + d.rule + ' → ' + d.role
    const old = new Set(data.before.map(key))
    const next = new Set(data.after.map(key))
    const changes = [...[...old].filter(s => !next.has(s)).map(s => '移除 ' + s), ...[...next].filter(s => !old.has(s)).map(s => '新增 ' + s)]
    await ElMessageBox.confirm(changes.length ? changes.join('；') : '自动授权来源无变化，直接授权保持不变。', '保存任职与团队', {
      type: changes.length ? 'warning' : 'info', confirmButtonText: '确认保存',
    })
    await controlRequest.put(url, payload)
  })
}
function configure() {
  if (!login.username.trim()) return ElMessage.warning('请填写用户名')
  if (login.loginProvider && !login.loginSubject) return ElMessage.warning('请填写登录身份标识')
  const issues = passwordPolicyIssues(login.password)
  if (!login.loginProvider && issues.length) return ElMessage.warning(issues[0])
  return commit(async () => {
    await ElMessageBox.confirm('该登录身份将获得此人的个人空间和现有权限，请核对身份归属。', '开通登录', { type: 'warning' })
    await controlRequest.post(url + '/sign-in', { ...login, password: login.loginProvider ? undefined : login.password, revision })
    login.password = ''
  })
}
function associate() {
  if (!linkTarget.value || !reason.value.trim()) return ElMessage.warning('请选择人员并填写依据')
  const user = candidates.value.find(u => u.id === linkTarget.value)
  const group = businessGroups[0]
  if (!user || businessGroups.length !== 1 || !group) return ElMessage.warning('请重新核对人员和业务账号')
  return commit(async () => {
    await ElMessageBox.confirm(
      `将业务身份 #${group.businessId} 下的全部 ${group.rows.length} 个账号（${group.summary}）关联到 ${user.displayName}（${user.username}），原空白档案归档。业务权限仍由原系统决定。`,
      '确认关联', { type: 'warning' },
    )
    await controlRequest.post(root + '/' + user.id + '/associate', {
      revision, businessId: group.businessId, previousUserId: id, reason: reason.value, accounts: group.accounts,
    })
  })
}
function unbindIdentity(businessId: number) {
  const group = businessGroups.find(item => item.businessId === businessId)
  if (!group?.detachable) return
  return commit(async () => {
    const { value } = await ElMessageBox.prompt(
      `业务身份 #${group.businessId} 下的全部 ${group.rows.length} 个账号（${group.summary}）将一并移至独立档案。当前人员的自动化将无法再使用这些账号。请填写解除原因。`,
      '解除业务身份关联',
      {
        confirmButtonText: '确认解除',
        cancelButtonText: '取消',
        type: 'warning',
        inputPlaceholder: '填写核验依据或变更单号',
        inputValidator: (v) => (v && v.trim().length > 0 && v.trim().length <= 256 ? true : '请填写 1 至 256 个字符的解除原因'),
      },
    )
    await controlRequest.post(`${url}/identities/${businessId}/unbind`, {
      revision,
      accounts: group.accounts,
      reason: value.trim(),
    })
  })
}
</script>

<template>
  <AppDrawer :model-value="true" :title="account.displayName || account.username" size="min(620px, 96vw)"
    :description="'人员 #' + id + ' · ' + account.username + ' · ' + (account.status === 'ACTIVE' ? '在职' : '已停用')"
    @update:model-value="emit('close')">
    <LiquidGlassTabs v-model="tab">
      <el-tab-pane label="任职与团队" name="profile">
        <el-form label-position="top" :disabled="busy" class="fields">
          <el-form-item label="企业工号">
            <el-input v-model.trim="draft.employeeNo" :disabled="!!profile" placeholder="选填，绑定后用于目录同步" maxlength="64" />
          </el-form-item>
          <div class="line"><strong>组织与岗位</strong><el-button link type="primary" :icon="Plus" @click="draft.appointments.push({ orgId: 0, positionId: null })">添加任职</el-button></div>
          <p class="hint">同一条任职中的组织和岗位一起参与匹配。没有组织也能使用个人空间。</p>
          <div v-for="(job,n) in draft.appointments" :key="n" class="line">
            <el-select v-model="job.orgId" placeholder="组织" filterable aria-label="任职组织">
              <el-option v-for="org in orgs" :key="org.id" :value="org.id" :label="index.paths.get(org.id)" />
            </el-select>
            <el-select v-model="job.positionId" placeholder="岗位（选填）" filterable clearable aria-label="岗位">
              <el-option v-for="position in positions" :key="position.id" :value="position.id" :label="position.name" />
            </el-select>
            <el-button circle text :icon="Delete" aria-label="移除任职" @click="draft.appointments.splice(n,1)" />
          </div>
          <el-form-item label="所属团队">
            <el-select v-model="draft.teamIds" multiple filterable placeholder="可加入多个团队">
              <el-option v-for="team in teams" :key="team.id" :value="team.id" :label="team.name" />
            </el-select>
          </el-form-item>
          <LiquidGlassButton type="primary" :loading="busy" @click="save">预览授权变化并保存</LiquidGlassButton>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="登录与业务身份" name="identity">
        <div class="fields">
          <strong>{{ canEnable ? '尚未开通平台登录' : '登录方式 · ' + (account.sourceProvider === 'LOCAL' ? '本地密码' : account.sourceProvider) }}</strong>
          <el-form v-if="canEnable && account.status === 'ACTIVE'" label-position="top" :disabled="busy">
            <el-form-item label="用户名"><el-input v-model.trim="login.username" maxlength="96" autocomplete="off" /></el-form-item>
            <el-form-item label="登录方式">
              <el-select v-model="login.loginProvider" @change="login.password = ''; login.loginSubject = ''">
                <el-option label="本地密码" value="" />
                <el-option v-for="provider in options" :key="provider.code" :value="provider.code" :label="provider.label" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="login.loginProvider" label="认证源返回的唯一标识"><el-input v-model.trim="login.loginSubject" /></el-form-item>
            <el-form-item v-else label="初始密码"><el-input v-model="login.password" type="password" show-password autocomplete="new-password" /></el-form-item>
            <LiquidGlassButton type="primary" :loading="busy" @click="configure">开通登录</LiquidGlassButton>
          </el-form>
          <strong>业务身份 · {{ businessGroups.length }}</strong>
          <section v-for="group in businessGroups" :key="group.businessId" class="identity-group">
            <div class="line">
              <strong>业务身份 #{{ group.businessId }} · {{ group.rows.length }} 个账号</strong>
              <el-button v-if="group.detachable" link type="danger" :disabled="busy"
                @click="unbindIdentity(group.businessId)">解除关联</el-button>
            </div>
            <div v-for="identity in group.rows" :key="JSON.stringify([identity.projectCode, identity.externalUserId])" class="line">
              <span>{{ identity.projectCode }} · {{ identity.externalUserId }}</span>
              <el-tag>{{ identity.status === 'ACTIVE' ? '已关联' : '已停用' }}</el-tag>
            </div>
          </section>
          <template v-if="account.sourceProvider === 'SDK' && businessGroups.length === 1">
            <el-divider />
            <strong>关联到已有人员</strong>
            <p class="hint">仅限未登录、未任职、未授权的 SDK 档案。请先通过业务系统核实身份。</p>
            <el-select v-model="linkTarget" filterable placeholder="选择已有人员">
              <el-option v-for="u in candidates" :key="u.id" :value="u.id" :label="u.displayName + ' · ' + u.username" />
            </el-select>
            <el-input v-model="reason" maxlength="256" placeholder="填写核验依据" />
            <LiquidGlassButton :loading="busy" @click="associate">核对并关联</LiquidGlassButton>
          </template>
          <div class="line">
            <router-link to="/settings/business-users">管理业务身份</router-link>
            <router-link to="/settings/auth-providers">身份接入</router-link>
          </div>
        </div>
      </el-tab-pane>
      <el-tab-pane label="生效权限" name="access" lazy><AccessCheck :user-id="id" /></el-tab-pane>
    </LiquidGlassTabs>
  </AppDrawer>
</template>

<style scoped>
.fields { padding:16px 2px; display:flex; flex-direction:column; gap:16px; align-items:stretch; }
.fields :deep(.el-form-item) { margin:0 0 12px; }
.line { display:flex; gap:10px; align-items:center; justify-content:space-between; }
.identity-group { display:grid; gap:8px; overflow-wrap:anywhere; }
.identity-group .line { flex-wrap:wrap; }
.line :deep(.el-select) { min-width:0; flex:1; }
.hint { font-size:13px; line-height:1.7; color:var(--text-secondary); margin:0; }
a { color:var(--brand-active); }
</style>
