import type { PersonalMemoryGroup, PersonalMemoryGroupKind, PersonalMemoryLayerView } from '@/types/memory'

export function visibleGroups(layer: PersonalMemoryLayerView) {
  return layer.groups.filter(group => layer.layer === 'PERSONAL' || group.count > 0 || !isSystemGroup(group))
}

function isSystemGroup(group: PersonalMemoryGroup) {
  return group.origin === 'DEFAULT' || group.origin === 'PINNED'
}

export function defaultGroup(layer: PersonalMemoryLayerView, kind: PersonalMemoryGroupKind) {
  return layer.groups.find(g => g.kind === kind && isSystemGroup(g))
}
