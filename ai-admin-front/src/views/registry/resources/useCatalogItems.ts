import { computed, ref, shallowRef, watch } from 'vue'
import { getProjectSemantics } from '@/api/projectSemantics'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import { currentInventory, inventoryScope, validInventory } from './displayInventory'
import { indexDisplayPaths, type DisplayPath } from './displayPath'

type Catalog = { workspace: ResourceWorkspace; rows: BusinessResource[]; scope: string }

// Share the read with the semantic search. A plain directory visit needs no project-wide inventory.
export function useCatalogItems(props: Catalog, needed: () => boolean) {
  const version = ref(0)
  const error = ref('')
  const pending = ref(false)
  const index = shallowRef<ReturnType<typeof indexDisplayPaths>>()
  const revision = ref<number>()
  const reload = () => { version.value++ }
  let request: ReturnType<typeof getProjectSemantics> | undefined
  watch([() => props.workspace, version], () => { request = undefined }, { flush: 'sync' })
  function metadataFor(project: string) {
    if (project !== props.workspace.projectCode) throw new Error('Project changed')
    return request ??= getProjectSemantics(project)
  }

  watch([() => props.workspace, () => props.scope, version, needed], async (_, __, cleanup) => {
    let active = true
    cleanup(() => { active = false })
    index.value = undefined
    revision.value = undefined
    pending.value = false
    error.value = ''
    if (!needed()) return
    const workspace = props.workspace
    pending.value = true
    try {
      const { data } = await metadataFor(workspace.projectCode)
      if (!active) return
      if (!validInventory(data, workspace.projectCode, workspace.projectId) || !Array.isArray(data.glossary)) {
        throw new Error('Invalid inventory')
      }
      const current = currentInventory(data, workspace)
      revision.value = current.revision
      index.value = indexDisplayPaths(inventoryScope(current.displayItems ?? [], props.scope), current, props.rows)
    } catch {
      if (active) {
        request = undefined
        error.value = '未能核对关联的页面数据项，搜索结果可能不完整。'
      }
    } finally { if (active) pending.value = false }
  }, { immediate: true })

  const byResource = computed(() => {
    const links = new Map<BusinessResource, DisplayPath[]>()
    if (index.value) for (const row of props.rows) {
      const paths = index.value.forResource(row)
      if (paths.length) links.set(row, paths)
    }
    return links
  })
  return { byResource, metadataFor, revision, pending, error, reload }
}

export function matchesItem(path: DisplayPath, words: string[], owner: BusinessResource) {
  const { row, term, pageTitle, sources } = path
  const text = [owner.title, owner.qualifiedName, row.title, row.key, row.component, row.routePath, pageTitle,
    term?.term, ...term?.aliases ?? [], ...sources.flatMap(s => [s.binding.path, s.binding.qualifiedName, s.capability?.title])]
    .join(' ').toLowerCase()
  return words.every(word => text.includes(word))
}
