import { computed, ref, watch, type Ref } from 'vue'
import type { ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'

// Active batches already carry these rows. The published and ready reports omit them.
export function useOnboardingExclusions(checkpoint: Ref<ProjectOnboardingCheckpointView | null>) {
  const visible = ref(false)
  const page = ref(1)
  const pageSize = 50
  const rows = computed(() => visible.value
    ? checkpoint.value?.coverage?.items?.filter(row => row.status === 'EXCLUDED') ?? []
    : [])
  const result = computed(() => ({
    page: page.value, pageSize, total: rows.value.length,
    items: rows.value.slice((page.value - 1) * pageSize, page.value * pageSize),
    skippedItems: checkpoint.value?.excludedItems ?? [],
  }))
  watch(visible, () => { page.value = 1 })
  return { visible, result, page }
}
