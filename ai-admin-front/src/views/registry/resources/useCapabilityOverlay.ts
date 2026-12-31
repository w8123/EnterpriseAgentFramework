import { computed } from 'vue'
import { useRoute, useRouter, type LocationQueryRaw } from 'vue-router'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { BusinessMethodInfo } from '@/types/businessMethod'
import { linkedCapability, withoutCapabilityOverlay } from './resourceModel'

export function useCapabilityOverlay(props: { workspace: ResourceWorkspace; rows: BusinessResource[]; tab: string }) {
  const route = useRoute()
  const router = useRouter()
  const detailRequested = computed(() => props.tab !== 'pages' &&
    ['methodDetail', 'methodAssetId', 'apiDetail'].some(key => route.query[key] !== undefined))
  const detail = computed(() => detailRequested.value ? linkedCapability(props.rows, route.query) : undefined)
  const tool = computed(() => {
    if (detailRequested.value || props.tab !== 'capabilities') return ''
    const { tool, changes, changeSearch } = route.query
    if (typeof tool === 'string') return tool
    return changes === 'open' || changes === 'history' || changeSearch ? 'changes' : ''
  })
  function overlay(fields: LocationQueryRaw) {
    const query = { ...withoutCapabilityOverlay(route.query), ...fields }
    if (tool.value || detailRequested.value) void router.replace({ query })
    else void router.push({ query, state: { resourceOrigin: route.fullPath } })
  }
  function close() {
    const query = withoutCapabilityOverlay(route.query)
    const original = router.options.history.state?.resourceOrigin
    if (original && original === router.resolve({ query }).fullPath) router.back()
    else void router.replace({ query })
  }
  function setTool(value: string) {
    if (value === 'history') overlay({ tool: 'changes', changes: 'history' })
    else if (value) overlay({ tool: value })
    else if (tool.value) close()
  }
  function reviewMethod(qualifiedName: string) {
    overlay({ tool: 'changes', changeMethod: qualifiedName })
  }
  function inspect(row: BusinessResource, capabilityPanel?: 'semantics') {
    if (row.subjectType === 'HTTP_API') overlay({ apiDetail: String(row.subjectId), capabilityPanel })
    if (row.subjectType === 'BUSINESS_METHOD') overlay({ methodDetail: row.qualifiedName, methodAssetId: String(row.subjectId), capabilityPanel })
  }
  function inspectCreated(id: number) {
    if (!Number.isSafeInteger(id) || id < 1) return
    // Newly added APIs are project assets and may not belong to the selected module yet.
    overlay({ apiDetail: String(id), moduleKey: undefined, type: undefined })
  }
  function inspectSearchResult(method: BusinessMethodInfo) {
    const row = props.rows.find(r => r.subjectType === 'BUSINESS_METHOD' && r.subjectId === method.assetId
      && r.qualifiedName === method.qualifiedName)
    if (row && props.workspace.projectId === method.projectId && props.workspace.projectCode === method.projectCode) {
      inspect(row)
      return
    }
    void router.push(methodResourceLocation(method))
  }
  return { detailRequested, detail, tool, inspect, inspectCreated, inspectSearchResult, setTool, reviewMethod, close }
}

export function methodResourceLocation(method: BusinessMethodInfo) {
  return { name: 'ProjectBusinessResources', params: { projectCode: method.projectCode },
    query: { tab: 'capabilities', projectId: String(method.projectId), methodDetail: method.qualifiedName,
      methodAssetId: String(method.assetId) } }
}
