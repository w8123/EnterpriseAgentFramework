<template>
  <LiquidGlassPage class="platform-identity-page">
    <PageHeader variant="overview" height-preset="compact" presentation="plain" action-presentation="inline"
      domain="platform" :title="heading.title" :description="heading.description">
      <template #meta>
        <MetricStrip v-if="ready" presentation="inline" source="wallpaper" :items="metrics" aria-label="身份治理概览" />
      </template>
      <template #actions>
        <LiquidGlassButton v-if="page === 'people'" :icon="Upload" source="wallpaper" :disabled="!ready" @click="importOpen = true">Excel 导入</LiquidGlassButton>
        <LiquidGlassButton v-if="page === 'people'" :icon="Plus" type="primary" :disabled="!ready" @click="create">新建人员</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" circle :icon="Refresh" :loading="loading" aria-label="刷新" @click="reload" />
      </template>
    </PageHeader>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon>
      <el-button link type="primary" @click="reload">重新加载</el-button>
    </el-alert>
    <section v-if="ready" class="identity-workbench workbench-list-surface" :class="{ 'identity-workbench--roles': activeTab === 'roles' }">
      <LiquidGlassTabs v-model="activeTab" source="wallpaper" class="identity-tabs">
        <el-tab-pane v-if="page === 'people'" name="accounts">
          <template #label><span class="tab-label"><el-icon><User /></el-icon>人员目录<em>{{ accounts.length }}</em></span></template>
          <div class="directory-split">
            <DirectoryUnits v-model="filter" :directory="directory" tree kind="ORG" @changed="reload" @manage="activeTab = 'ORG'" />
            <AccountDirectoryPanel ref="accountPanel" :accounts="visibleAccounts" :roles="roles" :loading="loading"
              :directory="directory" @changed="reload" @inspect="inspect" />
          </div>
        </el-tab-pane>
        <template v-if="page === 'people'">
          <el-tab-pane v-for="(label, kind) in kinds" :key="kind" :name="kind"
            :label="kind === 'ORG' ? '组织架构' : kind === 'POSITION' ? '岗位管理' : label">
            <DirectoryUnits v-if="activeTab === kind" v-model="filter" :directory="directory" :kind="kind" @changed="reload" @manage="activeTab = 'accounts'" />
          </el-tab-pane>
        </template>
        <el-tab-pane v-if="page === 'roles'" name="roles" label="角色权限矩阵" class="identity-role-pane">
          <RolePermissionPanel :roles="roles" :permissions="permissions" :loading="loading" @changed="reload" />
        </el-tab-pane>
        <el-tab-pane v-if="page === 'roles'" name="check" label="权限检查">
          <div class="check-panel">
            <el-select v-model="checkId" filterable placeholder="查找人员" aria-label="查找人员" style="max-width: 360px">
              <el-option v-for="u in accounts" :key="u.id" :value="u.id" :label="(u.displayName || u.username) + ' · ' + u.username" />
            </el-select>
            <AccessCheck v-if="checkId" :key="checkId" :user-id="checkId" />
            <el-empty v-else description="选择人员，检查具体项目的权限及授权来源" />
          </div>
        </el-tab-pane>
        <el-tab-pane v-if="page === 'audit'" name="audit" label="操作记录">
          <AuthorizationAuditPanel :events="auditEvents" :loading="loading" />
        </el-tab-pane>
        <template v-if="page === 'audit'">
          <el-tab-pane v-for="kind in ['sessions', 'connections']" :key="kind" :name="kind" :label="kind === 'sessions' ? '在线会话' : 'AI 连接'">
            <AccountDirectoryPanel :accounts="kind === 'sessions' ? online : connected" :directory="directory" :roles="roles"
              :loading="loading" audit @changed="reload" @inspect="inspect" />
          </el-tab-pane>
        </template>
      </LiquidGlassTabs>
    </section>
    <el-skeleton v-else-if="loading" animated :rows="7" />
    <PersonnelDrawer v-if="selected" :key="selected.id" :account="selected" :directory="directory" :accounts="accounts"
      @close="selected = undefined" @changed="selected = undefined; reload()" />
    <PersonnelImport v-model="importOpen" @saved="reload" />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { computed, ref, watch, nextTick } from 'vue'
import { useRoute } from 'vue-router'
import { Upload, Plus, Refresh, User } from '@element-plus/icons-vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { LiquidGlassButton, LiquidGlassPage, LiquidGlassTabs } from '@/components/common/liquid-glass'
import {
  listPlatformAccounts, listPlatformAuthAuditEvents, listPlatformManagedRoles, listPlatformPermissions,
  type PlatformAccountUserView, type PlatformAuthAuditEventView, type PlatformPermissionView, type PlatformRoleManagementView,
} from '@/api/platformAuth'
import { useProjectStore } from '@/store/project'
import AccountDirectoryPanel from './platform-identity/AccountDirectoryPanel.vue'
import AuthorizationAuditPanel from './platform-identity/AuthorizationAuditPanel.vue'
import RolePermissionPanel from './platform-identity/RolePermissionPanel.vue'
import DirectoryUnits from './personnel/DirectoryUnits.vue'
import PersonnelDrawer from './personnel/PersonnelDrawer.vue'
import AccessCheck from './personnel/AccessCheck.vue'
import PersonnelImport from './personnel/PersonnelImport.vue'
import { directoryIndex, emptyDirectory, kinds, loadDirectory } from './personnel/directory'

const route = useRoute()
const page = computed(() => route.name === 'AccessRoles' ? 'roles' : route.name === 'AccessAudit' ? 'audit' : 'people')
const heading = computed(() => ({
  people: { title: '组织与人员', description: '统一管理企业人员、组织架构、岗位与团队。' },
  roles: { title: '角色与授权', description: '维护角色权限，核对人员可以进入的项目和可执行的操作。' },
  audit: { title: '安全审计', description: '追溯身份与授权变更，管理登录会话和平台 AI 连接。' },
})[page.value])
const projectStore = useProjectStore()
const activeTab = ref('accounts')
const filter = ref(0)
const importOpen = ref(false)
const selected = ref<PlatformAccountUserView>()
const accountPanel = ref<InstanceType<typeof AccountDirectoryPanel>>()
const checkId = ref<number>()
const loading = ref(false)
const ready = ref(false)
const error = ref('')
const directory = ref(emptyDirectory())
const index = computed(() => directoryIndex(directory.value))
const accounts = ref<PlatformAccountUserView[]>([])
const visibleAccounts = computed(() => !filter.value ? accounts.value : accounts.value.filter(u => index.value.affiliations.get(filter.value)?.has(u.id)))
const online = computed(() => accounts.value.filter(u => u.activeSessionCount > 0))
const connected = computed(() => accounts.value.filter(u => directory.value.connected.includes(u.id)))
const roles = ref<PlatformRoleManagementView[]>([])
const permissions = ref<PlatformPermissionView[]>([])
const auditEvents = ref<PlatformAuthAuditEventView[]>([])
const metrics = computed<MetricStripItem[]>(() => {
  const active = accounts.value.filter(u => u.status === 'ACTIVE')
  const entries: [string, number][] = page.value === 'people'
    ? [['人员总数', accounts.value.length], ['在职人员', active.length], ...Object.entries(kinds).map(([key, label]) =>
      [label, directory.value.units.filter(item => item.kind === key).length] as [string,number])]
    : page.value === 'roles'
      ? [['系统角色', roles.value.filter(r => r.roleKind === 'SYSTEM').length], ['自定义角色', roles.value.filter(r => r.roleKind === 'CUSTOM').length],
        ['权限项', permissions.value.length], ['平台管理员', active.filter(u => u.grants.some(g => g.roleCode === 'PLATFORM_ADMIN' && g.scopeType === 'GLOBAL')).length]]
      : [['最近记录', auditEvents.value.length], ['活跃会话', online.value.reduce((sum,u) => sum+u.activeSessionCount,0)], ['已连接人员',connected.value.length]]
  return entries.map(([label,value]) => ({ key: label, label, value }))
})
async function create() {
  activeTab.value = 'accounts'
  await nextTick()
  accountPanel.value?.openCreate()
}
function inspect(user: PlatformAccountUserView) { selected.value = user }
let loadId = 0
async function reload() {
  const turn = ++loadId
  loading.value = true
  error.value = ''
  try {
    const [users, managed, data, perms, events] = await Promise.all([
      listPlatformAccounts(), listPlatformManagedRoles(), loadDirectory(),
      page.value === 'roles' ? listPlatformPermissions() : null,
      page.value === 'audit' ? listPlatformAuthAuditEvents({ limit: 200 }) : null,
    ])
    if (turn !== loadId) return
    const revision = users.headers['x-reachai-directory-revision']
    if (typeof revision !== 'string' || !revision.trim() || revision !== data.data.revision) {
      ready.value = false
      selected.value = undefined
      error.value = '账号与人员目录版本不一致，请重新加载后再编辑。'
      return
    }
    if (directory.value.revision !== revision) selected.value = undefined
    directory.value = data.data
    accounts.value = users.data.filter(u => u.sourceProvider !== 'ARCHIVED_SDK')
    roles.value = managed.data
    permissions.value = perms?.data ?? []
    auditEvents.value = events?.data ?? []
    if (!index.value.byId.has(filter.value)) filter.value = 0
    ready.value = true
  } catch {
    if (turn === loadId) {
      ready.value = false
      selected.value = undefined
      error.value = '加载失败，请检查服务连接及人员目录升级状态。'
    }
  } finally {
    if (turn === loadId) loading.value = false
  }
}
watch(page, () => {
  ready.value = false
  selected.value = undefined
  activeTab.value = page.value === 'people' ? 'accounts' : page.value
  void reload()
  void projectStore.fetchProjects().catch(() => { /* 目录可用，授权编辑器保留未加载的项目 */ })
}, { immediate: true })
</script>

<style scoped lang="scss">
.directory-split { display: grid; grid-template-columns: clamp(205px, 19vw, 284px) minmax(0, 1fr); gap: var(--layout-section-gap); align-items: start; }
.check-panel { padding: 20px; border-radius: 22px; background: var(--bg-surface, rgb(255 255 255 / 20%)); }
@media (max-width: 1000px) { .directory-split { grid-template-columns: minmax(0,1fr); } }
.platform-identity-page {
  color: var(--text-primary);
}

.identity-workbench {
  position: relative;
  display: flex;
  flex: 1;
  min-width: 0;
  min-height: 0;
  flex-direction: column;
}

.identity-tabs {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
}

.identity-tabs :deep(.el-tabs__header) {
  flex: 0 0 auto;
  margin-bottom: var(--layout-section-gap);
}

.identity-tabs :deep(.el-tabs__content) {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
  overflow-y: auto;
  padding-bottom: var(--layout-list-page-end);
}

.identity-tabs :deep(.el-tab-pane) {
  display: flex;
  flex: 1 0 auto;
  flex-direction: column;
}

.identity-tabs :deep(.el-tab-pane > *) {
  flex: 1 0 auto;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 7px;

  em {
    display: inline-grid;
    min-width: 20px;
    height: 20px;
    place-items: center;
    padding: 0 5px;
    border-radius: 10px;
    background: color-mix(in srgb, currentColor 14%, transparent);
    font-size: 11px;
    font-style: normal;
  }
}

@media (min-width: 1081px) and (min-height: 741px) {
  .identity-workbench.identity-workbench--roles {
    flex: 1 1 0;
  }

  .identity-workbench--roles :deep(.el-tabs__content) {
    overflow: hidden;
    padding-bottom: 0;
  }

  .identity-workbench--roles :deep(.identity-role-pane),
  .identity-workbench--roles :deep(.identity-role-pane > *) {
    flex: 1 1 0;
    min-height: 0;
  }
}

@media (max-width: 760px) {
  .identity-workbench,
  .identity-tabs,
  .identity-tabs :deep(.el-tabs__content) {
    flex: 0 0 auto;
    overflow: visible;
  }

  .identity-tabs :deep(.el-tab-pane > *) {
    min-height: 420px;
  }
}

@media (max-width: 720px) {
  .identity-tabs :deep(.el-tabs__item) {
    padding: 0 10px !important;
  }

  .tab-label > .el-icon {
    display: none;
  }
}
</style>
