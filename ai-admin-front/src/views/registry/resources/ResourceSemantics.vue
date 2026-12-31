<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { getProjectSemantics, type DisplayItem, type ProjectSemantics } from '@/api/projectSemantics'
import type { BusinessResource, ResourceWorkspace, StageFilter } from '@/api/projectBusinessResources'
import type { PendingMethodChange } from '@/types/registry'
import ProjectSemanticsDrawer from '../components/ProjectSemanticsDrawer.vue'
import { inModule, projectError } from './resourceModel'
import type { ReleaseSnapshot } from './resourceAccess'
import type { SemanticDirectory } from './semanticDirectory'
import SemanticWorkbench from './SemanticWorkbench.vue'
import type { SemanticTab } from './semanticWorkbench'
import DisplayExplorer from './DisplayExplorer.vue'
import DisplayReview from './DisplayReview.vue'
import { currentInventory, validInventory } from './displayInventory'

const props = defineProps<{
  workspace: ResourceWorkspace; scope: string; scopeLabel?: string; directory?: SemanticDirectory
  directoryError: string; loading: boolean; graph?: boolean; focus?: boolean
  stage?: StageFilter; release?: ReleaseSnapshot; pendingChanges?: Map<string, PendingMethodChange>
}>()
const emit = defineEmits<{
  detail: [row: BusinessResource]
  refresh: []
  shared: [value: boolean]
  clearStage: []
  semantics: [overview: ProjectSemantics | undefined]
}>()
const section = ref<SemanticTab>('dictionary')
watch(() => !props.graph && (section.value === 'dictionary' || section.value === 'rules'),
  shared => emit('shared', shared), { immediate: true })
const router = useRouter()
const route = useRoute()
const project = computed(() => props.workspace.projectCode)
const overview = shallowRef<ProjectSemantics>()
const error = ref('')
const refreshing = ref(false)
const request = ref(0)
const pending = computed(() => props.loading || refreshing.value)
type Section = 'dictionary' | 'rules' | 'disputes'
const drawer = ref<{ section: Section; key?: string }>()
const review = shallowRef<{ item?: DisplayItem }>()
const inventoryValid = computed(() => !!overview.value && validInventory(overview.value, props.workspace.projectCode, props.workspace.projectId))
const directoryProblem = computed(() => props.directoryError ||
  (!refreshing.value && overview.value && props.directory && props.directory.revision !== overview.value.revision
    ? '项目语义已更新，请刷新后核对关联。' : ''))

watch([project, () => props.workspace.projectId, () => props.scope, () => props.graph], () => {
  drawer.value = undefined
  review.value = undefined
})
watch([() => props.workspace, request], async (_, __, cleanup) => {
  if (!overview.value || overview.value.projectCode !== props.workspace.projectCode || overview.value.projectId !== props.workspace.projectId) {
    overview.value = undefined
    review.value = undefined
  }
  let active = true
  cleanup(() => { active = false })
  refreshing.value = true
  error.value = ''
  try {
    const { data } = await getProjectSemantics(project.value)
    if (!active) return
    if (data.projectCode !== project.value || data.projectId !== props.workspace.projectId ||
        !Array.isArray(data.glossary) || !Array.isArray(data.disputes) || !Array.isArray(data.domains) ||
        !Array.isArray(data.objects) ||
        !Number.isSafeInteger(data.revision)) throw new Error('Invalid project semantics')
    overview.value = validInventory(data, project.value, props.workspace.projectId) ? currentInventory(data, props.workspace) : data
    emit('semantics', overview.value)
  } catch (cause) {
    if (active) {
      error.value = projectError(cause, '无法读取项目业务语义，请重新加载。')
      emit('semantics', undefined)
    }
  } finally { if (active) refreshing.value = false }
}, { immediate: true })
watch(() => props.directory?.revision, revision => {
  if (revision !== undefined && overview.value && revision !== overview.value.revision && !refreshing.value) request.value++
})
function refresh() {
  request.value++
  emit('refresh')
}
function manage(target: Section, key?: string) {
  if (!error.value && overview.value) drawer.value = { section: target, key }
}
function navigate(tab: 'graph' | 'semantics', query: { termKey?: string; displayKey?: string } = {}, all = false) {
  void router.push({ name: 'ProjectBusinessResources', params: { projectCode: project.value },
    query: { tab, ...query, moduleKey: all ? undefined : props.scope || undefined,
      stage: props.stage || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined } })
}
function jump(row: BusinessResource) {
  if (row.subjectType !== 'PAGE') {
    emit('detail', row)
    return
  }
  void router.push({ name: 'ProjectBusinessResources', params: { projectCode: project.value },
    query: { tab: 'pages', pageKey: row.qualifiedName, pageId: String(row.subjectId),
      moduleKey: props.scope && inModule(row, props.scope) ? props.scope : undefined, panel: 'actions' } })
}
</script>

<template>
  <LiquidGlassCard v-if="error || !overview" source="wallpaper" class="semantic-loading">
    <LiquidGlassNotice v-if="error" type="error" :title="error">
      <template #actions><LiquidGlassButton :icon="Refresh" :loading="pending" @click="refresh">刷新业务语义</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <el-skeleton v-else :rows="5" animated />
  </LiquidGlassCard>
  <template v-else>
    <LiquidGlassNotice v-if="directoryProblem" type="warning" :title="directoryProblem">
      <template #actions><LiquidGlassButton :loading="pending" @click="refresh">重新读取语义</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <template v-if="graph">
      <el-skeleton v-if="pending" :rows="5" animated />
      <DisplayExplorer v-else-if="inventoryValid && !directoryProblem" :key="JSON.stringify([workspace.projectId, scope])"
        :overview="overview" :workspace="workspace" :scope="scope" :focus="focus"
        :stage="stage" :release="release" :pending-changes="pendingChanges"
        @clear-stage="emit('clearStage')"
        @jump="jump" @edit="review = { item: $event }" @term="navigate('semantics', { termKey: $event })" @all="navigate('graph', {}, true)" />
      <LiquidGlassNotice v-else-if="!directoryProblem" type="warning" title="页面数据项盘点不完整或修订不一致，请刷新后核对关系。">
        <template #actions><LiquidGlassButton @click="refresh">重新读取语义</LiquidGlassButton></template>
      </LiquidGlassNotice>
    </template>
    <SemanticWorkbench v-else v-model:section="section" :overview="overview" :workspace="workspace" :scope="scope" :scope-label="scopeLabel"
      :directory="directoryProblem || pending ? undefined : directory" :pending="pending"
      :inventory-valid="inventoryValid && !directoryProblem && !pending"
      :stage="stage" :release="release" :pending-changes="pendingChanges"
      :term-key="typeof route.query.termKey === 'string' ? route.query.termKey : ''"
      @clear-stage="emit('clearStage')"
      @refresh="refresh" @manage="manage" @jump="jump" @graph="navigate('graph', $event)" />
  </template>
  <DisplayReview v-if="review && overview && workspace.canManage" :overview="overview" :item="review.item" :scope="scope"
    :blocked="pending || !!error || !!directoryProblem || !inventoryValid" @close="review = undefined" @refresh="refresh" />
  <ProjectSemanticsDrawer v-if="drawer && overview" :overview="overview" :can-write="workspace.canManage"
    :initial-section="drawer.section" :initial-term-key="drawer.key" :refreshing="refreshing" :refresh-error="error"
    @close="drawer = undefined" @refresh="refresh" />
</template>

<style scoped>
.semantic-loading { flex: 1; min-height: 0; }
</style>
