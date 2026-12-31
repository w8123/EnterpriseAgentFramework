import { ref, watch } from 'vue'
import { getModelInstances } from '@/api/model'
import { canLoadModelCatalog } from '@/auth/modelCatalogAccess'
import type { ModelInstance } from '@/types/model'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'

export function useKnowledgeModels(modelType: 'EMBEDDING' | 'RERANKER', scope: () => string | undefined) {
  const models = ref<ModelInstance[]>([])
  const loading = ref(false)
  const failed = ref(false)
  let generation = 0

  async function load() {
    const requested = scope()
    const sequence = ++generation
    failed.value = false
    const forUse = requested === 'RESOURCE'
    if (!requested || (!forUse && !canLoadModelCatalog())) {
      models.value = []
      loading.value = false
      return
    }
    loading.value = true
    try {
      const { data } = await getModelInstances(forUse ? { modelType, forUse: true } : { modelType })
      if (sequence === generation && requested === scope()) models.value = normalizeActiveModelInstances(data, modelType)
    } catch {
      if (sequence === generation && requested === scope()) {
        models.value = []
        failed.value = true
      }
    } finally {
      if (sequence === generation) loading.value = false
    }
  }
  watch(scope, () => {
    models.value = []
    void load()
  }, { immediate: true })
  return { models, loading, failed, load }
}
