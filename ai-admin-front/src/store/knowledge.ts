import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { KnowledgeBase } from '@/types/knowledge'
import { getKnowledgeList } from '@/api/knowledge'

export const useKnowledgeStore = defineStore('knowledge', () => {
  const knowledgeList = ref<KnowledgeBase[]>([])
  const loading = ref(false)

  const loadError = ref(false)
  let generation = 0
  async function fetchList() {
    const id = ++generation
    loadError.value = false
    loading.value = true
    try {
      const { data } = await getKnowledgeList()
      if (id === generation) knowledgeList.value = Array.isArray(data) ? data : []
    } catch {
      if (id === generation) {
        loadError.value = true
        knowledgeList.value = []
      }
    } finally {
      if (id === generation) loading.value = false
    }
  }

  return {
    knowledgeList,
    loading,
    loadError,
    fetchList,
  }
})
