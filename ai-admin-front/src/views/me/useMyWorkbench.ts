import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { usePersonalWork } from '@/store/personalWork'
import { useRoute, useRouter } from 'vue-router'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { getScanProjects } from '@/api/scanProject'
import {
  employeePortalRequest, EmployeePortalError,
  type EmployeeProfile, type EmployeeCapabilities,
} from '@/api/employeePortal'
import {
  businessSystemUrl, readPortalToken, readWorkbenchConnections, writeWorkbenchConnections,
  readWorkbenchPreferences, writeWorkbenchPreferences, MAX_WORKBENCH_SYSTEMS,
  type WorkbenchConnection,
} from './myWorkbench'

export interface WorkbenchSystem {
  code: string
  name: string
  url?: string
  connection?: WorkbenchConnection
}

const catalogReaders = new Set(['*', 'platform:read', 'agent:read', 'workflow:read', 'runops:read',
  'automation:read', 'knowledge:read', 'model:read', 'tool-acl:read', 'embed:read', 'skill:read', 'mcp-hub:read'])

export function useMyWorkbench(withSuggestions = true) {
  const route = useRoute()
  const router = useRouter()
  const catalog = ref<WorkbenchSystem[]>([])
  const connections = ref<WorkbenchConnection[]>([])
  const selectedCode = ref('')
  const pinned = ref<string[]>([])
  const loading = ref(false)
  const loadError = ref('')
  const connectionNotice = ref('')
  const busy = ref(false)
  const capabilities = ref<EmployeeCapabilities[]>([])
  let controller: AbortController | undefined
  let activityController: AbortController | undefined
  let generation = 0
  let activityGeneration = 0
  let pendingImport = ''

  const owner = computed(() => platformSessionId.value)
  const userId = computed(() => platformSessionUser.value?.userId ?? 0)
  const systems = computed(() => {
    const merged = new Map(catalog.value.map(system => [system.code, { ...system }]))
    for (const connection of connections.value) {
      const code = connection.profile.projectCode
      merged.set(code, { ...merged.get(code), code, name: connection.profile.systemName, connection })
    }
    return [...merged.values()].sort((a, b) => Number(pinned.value.includes(b.code)) - Number(pinned.value.includes(a.code)))
  })
  const work = usePersonalWork()
  // Only verified business connections become shortcuts. A catalog entry alone grants no access.
  watch(systems, rows => {
    work.systems = rows.filter(row => row.connection && !row.connection.expired)
      .map(({ code, name }) => ({ code, name }))
  }, { deep:true })
  const selected = computed(() => systems.value.find(system => system.code === selectedCode.value))
  const suggestions = computed(() => {
    const current = capabilities.value.find(system => system.projectCode === selectedCode.value)
    // Queries explain real published capabilities; clicking only fills the input, never runs a write.
    return (current?.tools ?? []).filter(tool => tool.readOnly && tool.description?.trim())
      .slice(0, 3).map(tool => ({ label: tool.description!.trim(), prompt: `请帮我${tool.description!.trim()}` }))
  })
  function persist() { writeWorkbenchConnections(owner.value, connections.value) }
  function savePreferences() {
    if (userId.value) writeWorkbenchPreferences(userId.value, { selected: selectedCode.value, pinned: pinned.value })
  }

  async function load() {
    controller?.abort()
    activityController?.abort()
    ++activityGeneration
    capabilities.value = []
    controller = new AbortController()
    const signal = controller.signal
    const current = ++generation
    loading.value = true
    loadError.value = ''
    connectionNotice.value = ''
    catalog.value = []
    connections.value = []
    const saved = readWorkbenchPreferences(userId.value)
    pinned.value = saved.pinned
    const stored = readWorkbenchConnections(owner.value)
    const importing = route.query.connect === 'business'
    if (importing) pendingImport = readPortalToken()
    const incoming = pendingImport
    const tokens = [...new Set([...stored.map(item => item.token), ...(incoming ? [incoming] : [])])].slice(-MAX_WORKBENCH_SYSTEMS)
    if (route.query.connect === 'business') {
      const query = { ...route.query }
      delete query.connect
      void router.replace({ path: route.path, query })
    }
    if (incoming === '' && importing) connectionNotice.value = '请先从业务系统的 AI 面板打开个人页，再选择「在工作台中使用」。'
    const canReadCatalog = platformSessionUser.value?.permissions?.some(permission => catalogReaders.has(permission))
    const results = await Promise.allSettled([
      canReadCatalog ? getScanProjects({}, { signal, errorFeedback: 'local' }) : Promise.resolve({ data: [] }),
      ...tokens.map(async token => ({ token, profile: await employeePortalRequest<EmployeeProfile>(token, '/me', signal) })),
    ] as const)
    if (signal.aborted || current !== generation) return
    const projects = results[0]
    if (projects.status === 'fulfilled') {
      catalog.value = projects.value.data.filter(project => project.projectCode).map(project => ({
        code: project.projectCode!, name: project.name, url: businessSystemUrl(project.businessPageUrl),
      }))
    } else loadError.value = '系统入口暂时无法加载，请重试。'
    const verified = new Map<string, WorkbenchConnection>()
    let transientFailure = false
    const retryableTokens = new Set<string>()
    for (const [index, result] of results.slice(1).entries()) {
      if (result.status === 'fulfilled') {
        const connection = result.value as WorkbenchConnection
        if (connection.profile?.projectCode) verified.set(connection.profile.projectCode, connection)
      } else if (!(result.reason instanceof EmployeePortalError && result.reason.status === 401)) {
        transientFailure = true
        retryableTokens.add(tokens[index])
      } else {
        if (tokens[index] === pendingImport) pendingImport = ''
        connectionNotice.value = '部分业务登录已过期，请从对应业务系统重新连接。'
      }
    }
    connections.value = [...verified.values()]
    // Preserve unverified credentials after a transient outage so an explicit retry can recover them.
    writeWorkbenchConnections(owner.value, [
      ...stored.filter(connection => retryableTokens.has(connection.token)), ...connections.value,
    ])
    if (transientFailure) connectionNotice.value = '业务连接暂时无法验证，请重试；验证通过后即可对话。'
    if (incoming && connections.value.some(connection => connection.token === incoming)) {
      selectedCode.value = connections.value.find(connection => connection.token === incoming)!.profile.projectCode
      pendingImport = ''
    } else selectedCode.value = systems.value.find(system => system.code === saved.selected)?.code
      ?? systems.value.find(system => system.connection)?.code ?? systems.value[0]?.code ?? ''
    loading.value = false
    savePreferences()
    if (withSuggestions) void loadSuggestions()
  }

  async function loadSuggestions() {
    activityController?.abort()
    activityController = new AbortController()
    const signal = activityController.signal
    const current = ++activityGeneration
    capabilities.value = []
    const token = selected.value?.connection?.expired ? undefined : selected.value?.connection?.token
    if (!token) return
    try {
      const result = await employeePortalRequest<EmployeeCapabilities[]>(token, '/capabilities', signal)
      if (!signal.aborted && current === activityGeneration) capabilities.value = result
    } catch (error) {
      if (signal.aborted || current !== activityGeneration) return
      if (error instanceof EmployeePortalError && error.status === 401) expireConnection(token)
    }
  }

  function expireConnection(token: string) {
    const connection = connections.value.find(connection => connection.token === token)
    // Keep the mounted conversation/draft readable, but never restore an expired credential.
    if (connection) connection.expired = true
    persist()
    capabilities.value = []
    busy.value = false
    connectionNotice.value = '业务登录已过期，请从业务系统重新连接。'
  }

  function selectSystem(code: string) {
    if (busy.value || loading.value || code === selectedCode.value || !systems.value.some(system => system.code === code)) return
    selectedCode.value = code
    savePreferences()
    if (withSuggestions) void loadSuggestions()
  }

  function togglePinned(code: string) {
    pinned.value = pinned.value.includes(code) ? pinned.value.filter(item => item !== code) : [...pinned.value, code].slice(-MAX_WORKBENCH_SYSTEMS)
    savePreferences()
  }

  watch([owner, userId], () => {
    pendingImport = ''
    busy.value = false
    selectedCode.value = ''
    activityController?.abort()
    ++activityGeneration
    capabilities.value = []
    if (owner.value && userId.value) void load()
    else {
      controller?.abort(); ++generation
      loading.value = false
      connections.value = []; catalog.value = []
      writeWorkbenchConnections('', [])
    }
  }, { immediate: true })
  onBeforeUnmount(() => { controller?.abort(); activityController?.abort() })

  return { systems, selected, selectedCode, pinned, loading, loadError, connectionNotice,
    busy, suggestions, connections, load, selectSystem, togglePinned, expireConnection }
}
