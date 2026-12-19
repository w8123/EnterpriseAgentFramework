import { computed, reactive, ref, watch } from 'vue'
import { useCatalogQuery } from '@/composables/useCatalogQuery'
import { platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformGlobalPermissionGrant,
  platformProjectPermissionScopes,
  PLATFORM_PERMISSION_MCP_HUB_READ,
} from '@/auth/platformAccess'
import { getAiUsageRange, getAiUsageReport } from '@/api/mcp'
import type { AiUsageReport } from '@/types/mcp'
import { periodOptions } from './aiUsageView'
import { useUsageReport } from './useUsageReport'

export function useUsageScope() {
  const catalog = useCatalogQuery('usage', ['days', 'system', 'tab', 'keyword', 'channel', 'sort', 'operation', 'order'])
  const globalAccess = computed(() => {
    const profile = platformSessionUser.value
    return (
      !!profile?.permissions?.includes('*') ||
      hasPlatformGlobalPermissionGrant(profile?.permissionGrants, PLATFORM_PERMISSION_MCP_HUB_READ)
    )
  })
  const projects = computed(() =>
    platformProjectPermissionScopes(platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_MCP_HUB_READ),
  )
  const period = computed(
    () => periodOptions.find((p) => String(p.value) === catalog.filters.value.days) ?? periodOptions[1],
  )
  const projectCode = computed(() => {
    const code = catalog.filters.value.system.trim()
    if (globalAccess.value || projects.value.includes(code)) return code || undefined
    return !code && projects.value.length === 1 ? projects.value[0] : undefined
  })
  const activeTab = computed({
    get: () => {
      const { tab, channel, keyword, sort } = catalog.filters.value
      if (['people', 'operations', 'skills', 'cost', 'activity', 'overview'].includes(tab)) return tab
      if (channel || keyword || sort) return 'people'
      return catalog.filters.value.operation || catalog.filters.value.order ? 'operations' : 'overview'
    },
    set: (value: string) => { void catalog.applyField('tab', value) },
  })
  const query = computed(() => {
    const { keyword, channel, sort, operation, order } = catalog.filters.value
    const view = activeTab.value
    const paging = { page: catalog.page.value, size: catalog.size.value }
    if (view === 'people') return { view, ...paging, keyword, channel, sort }
    if (view === 'operations') return { view, ...paging, keyword: operation, sort: order }
    if (view === 'cost' || view === 'activity') return { view: 'range' }
    return { view: view === 'skills' ? 'skills' : 'overview' }
  })
  const cutoff = ref<number>()
  const scope = reactive({
    asOf: cutoff,
    view: computed(() => query.value.view),
    days: computed(() => period.value.value),
    projectCode,
    enabled: computed(() => globalAccess.value || !!projectCode.value),
    requestKey: computed(() => JSON.stringify(query.value)),
    viewer: computed(() => {
      const user = platformSessionUser.value
      return JSON.stringify([user?.userId, user?.permissions, user?.permissionGrants])
    }),
    refreshVersion: 0,
  })
  watch([() => scope.days, () => scope.projectCode, () => scope.refreshVersion, () => scope.viewer], () => {
    cutoff.value = undefined
  }, { flush: 'sync' })
  const options = ref<AiUsageReport['systems']>([])
  const costSystems = ref<string[]>([])
  function rememberCostSystems(codes: string[]) {
    if (!scope.projectCode && globalAccess.value) costSystems.value = codes
  }
  type Range = Pick<AiUsageReport, 'asOf' | 'systems'>
  const { report: result, loading, loadError } = useUsageReport<Range | AiUsageReport>(scope, async (range, signal) => {
    if (query.value.view === 'range') {
      if (cutoff.value) return { data: { asOf: cutoff.value, systems: options.value } }
      return getAiUsageRange(range, signal)
    }
    return getAiUsageReport({ ...range, ...query.value, asOf: cutoff.value }, signal)
  })
  const report = computed(() => result.value && 'summary' in result.value ? result.value : null)
  const updatedAt = computed(() => cutoff.value ? new Date(cutoff.value).toLocaleTimeString('zh-CN', { hour12: false }) : '')
  watch(result, (data) => {
    if (!data) return
    cutoff.value = data.asOf
    options.value = data.systems
  })
  watch(() => scope.viewer, () => {
    options.value = []
    costSystems.value = []
  })
  const systems = computed(() => {
    const names = new Map(options.value.map((s) => [s.projectCode, s.name]))
    const codes = globalAccess.value ? [...new Set([...names.keys(), ...costSystems.value])] : [...projects.value]
    if (projectCode.value && !codes.includes(projectCode.value)) codes.push(projectCode.value)
    return codes.map((code) => ({ projectCode: code, name: names.get(code) || code }))
  })
  const scopeLabel = computed(() => {
    const name = systems.value.find((s) => s.projectCode === projectCode.value)?.name
    return [period.value.label, name || '全部业务系统'].join(' · ')
  })
  return { catalog, scope, globalAccess, systems, rememberCostSystems, scopeLabel, report, loading, loadError, updatedAt, activeTab }
}
