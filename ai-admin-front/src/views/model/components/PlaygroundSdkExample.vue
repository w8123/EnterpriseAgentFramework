<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CopyDocument, TopRight } from '@element-plus/icons-vue'
import { getScanProjects } from '@/api/scanProject'
import { getProjectResourceGrants } from '@/api/projectResourceGrants'
import {
  hasPlatformGlobalPermissionGrant, hasPlatformResourcePermission, platformProjectPermissionScopes,
  PLATFORM_PERMISSION_READ,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { ModelInstance, ModelType } from '@/types/model'
import type { ScanProject } from '@/types/scanProject'
import { isGrantView } from '@/views/registry/components/projectResourceGrantDraft'
import { sdkDirectGrantLink } from '@/views/registry/sdkDirectGrantLink'
import { modelTypeLabel } from '../modelCenterUi'
import { copyResult, serviceExample } from '../playground'

const props = defineProps<{ type: ModelType; targets: ModelInstance[] }>()
const modelId = ref('')
const model = computed(() => props.targets.find(item => item.id === modelId.value) ?? props.targets[0])
const grants = computed(() => platformSessionUser.value?.permissionGrants)
const projects = ref<(ScanProject & { projectCode: string })[]>([])
const projectCode = ref('')
const project = computed(() => projects.value.find(item => item.projectCode === projectCode.value))
const grantLink = computed(() => sdkDirectGrantLink(project.value))
const loadingProjects = ref(false)
const projectsFailed = ref(false)
const retryProjects = ref(0)
const loadingAliases = ref(false)
const aliasesFailed = ref(false)
const refreshAliases = ref(0)
const aliases = ref<string[]>([])
const alias = ref('')
const code = computed(() => serviceExample(props.type, alias.value))

watch([platformSessionId, grants, model, retryProjects], async ([session, permissions, target], _, onCleanup) => {
  let current = true
  onCleanup(() => { current = false })
  projects.value = []
  projectCode.value = ''
  alias.value = ''
  projectsFailed.value = false
  loadingProjects.value = false
  if (!session || !target) return
  const canRead = target.projectCode
    ? hasPlatformResourcePermission(permissions, PLATFORM_PERMISSION_READ, 'PROJECT', null, target.projectCode)
    : hasPlatformGlobalPermissionGrant(permissions, PLATFORM_PERMISSION_READ)
      || platformProjectPermissionScopes(permissions, PLATFORM_PERMISSION_READ).length > 0
  if (!canRead) return
  loadingProjects.value = true
  try {
    const { data } = await getScanProjects({}, { errorFeedback: 'local' })
    if (!current) return
    projects.value = data.filter((item): item is ScanProject & { projectCode: string } =>
      (!target.projectCode || item.projectCode === target.projectCode) && !!sdkDirectGrantLink(item))
    if (target.projectCode && projects.value.length === 1) projectCode.value = target.projectCode
  } catch {
    if (current) projectsFailed.value = true
  } finally {
    if (current) loadingProjects.value = false
  }
}, { immediate: true })

watch([project, model, refreshAliases], async ([selected, target], _, onCleanup) => {
  let current = true
  onCleanup(() => { current = false })
  aliases.value = []
  alias.value = ''
  aliasesFailed.value = false
  loadingAliases.value = false
  if (!selected || !target) return
  loadingAliases.value = true
  try {
    const { data } = await getProjectResourceGrants(selected.projectCode)
    if (!current) return
    if (!isGrantView(data, selected.projectCode, selected.id) || (data.projectId == null && Object.keys(data.models).length)) {
      throw new Error('无法核对项目授权')
    }
    aliases.value = Object.entries(data.models)
      .filter(([, item]) => item.direct && item.instanceId === target.id)
      .map(([key]) => key)
    alias.value = aliases.value[0] || ''
  } catch {
    if (current) aliasesFailed.value = true
  } finally {
    if (current) loadingAliases.value = false
  }
})
</script>

<template>
  <div class="sdk">
    <strong>{{ modelTypeLabel(type) }}<template v-if="model"> · {{ model.name }}</template></strong>
    <LiquidGlassSelect v-if="targets.length > 1" :model-value="model.id" aria-label="示例模型实例" @change="modelId = $event">
      <el-option v-for="item in targets" :key="item.id" :value="item.id" :label="item.name + ' · ' + item.id" />
    </LiquidGlassSelect>
    <p>在「SDK 资源授权」中为模型别名启用「业务代码直调」。仅在服务端使用项目签名，凭据不要传入浏览器。</p>
    <p v-if="loadingProjects" role="status">正在读取 SDK 项目…</p>
    <div v-else-if="projectsFailed" role="alert">
      无法读取 SDK 项目。<LiquidGlassButton link @click="retryProjects++">重新加载</LiquidGlassButton>
    </div>
    <p v-else-if="!model">请先在调试台选择模型，以核对直调别名。</p>
    <p v-else-if="!projects.length">当前没有可查看此模型授权的 SDK 项目。请联系项目管理员核对项目和权限。</p>
    <LiquidGlassSelect v-else v-model="projectCode" aria-label="SDK 项目" placeholder="选择调用模型的 SDK 项目" filterable>
      <el-option v-for="item in projects" :key="item.id" :value="item.projectCode" :label="item.name + ' · ' + item.projectCode" />
    </LiquidGlassSelect>
    <template v-if="grantLink">
      <div class="actions">
        <router-link :to="grantLink.to" target="_blank" rel="noopener noreferrer">
          {{ grantLink.label }} <el-icon aria-hidden="true"><TopRight /></el-icon>
        </router-link>
        <LiquidGlassButton link :loading="loadingAliases" @click="refreshAliases++">刷新别名</LiquidGlassButton>
      </div>
      <p v-if="loadingAliases" role="status">正在核对直调别名…</p>
      <p v-else-if="aliasesFailed" role="alert">暂时无法核对此项目的授权，请刷新别名重试。</p>
      <p v-else-if="!aliases.length" role="status">此项目尚未为该实例启用业务代码直调。{{ grantLink.canWrite ? '配置后请刷新别名。' : '请联系项目管理员授权。' }}</p>
      <LiquidGlassSelect v-else v-model="alias" aria-label="直调模型别名">
        <el-option v-for="item in aliases" :key="item" :value="item" :label="item" />
      </LiquidGlassSelect>
    </template>
    <template v-else-if="!loadingProjects">
      <LiquidGlassInput v-model="alias" aria-label="模型别名" placeholder="也可手动输入别名预览调用格式" maxlength="64" />
      <small v-if="alias && !code" role="alert">以小写字母开头，只能包含小写字母、数字、下划线和连字符。</small>
      <small v-if="code">手动输入的别名尚未核对授权。</small>
    </template>
    <pre v-if="code">{{ code }}</pre>
    <LiquidGlassButton v-if="code" :icon="CopyDocument" @click="copyResult(code)">复制示例</LiquidGlassButton>
  </div>
</template>

<style scoped>
.sdk { display: grid; gap: 14px; justify-items: start; font-size: 14px; line-height: 1.7; overflow-wrap: anywhere; }
.sdk p, small { margin: 0; color: var(--text-secondary); }
.sdk pre { margin: 0; font-family: var(--font-family-mono); white-space: pre-wrap; }
.actions { display: flex; flex-wrap: wrap; gap: 8px 16px; align-items: center; }
.actions a { display: inline-flex; align-items: center; gap: 4px; color: var(--brand-on-surface); }
</style>
