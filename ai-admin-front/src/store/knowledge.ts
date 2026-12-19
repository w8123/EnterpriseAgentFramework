import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { KnowledgeBase } from '@/types/knowledge'
import { getKnowledgeList } from '@/api/knowledge'

export const useKnowledgeStore = defineStore('knowledge', () => {
  const knowledgeList = ref<KnowledgeBase[]>([])
  const currentKnowledge = ref<KnowledgeBase | null>(null)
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

  function setCurrent(kb: KnowledgeBase | null) {
    currentKnowledge.value = kb
  }

  function findByCode(code: string): KnowledgeBase | undefined {
    return knowledgeList.value.find((kb) => kb.code === code)
  }

  return {
    knowledgeList,
    currentKnowledge,
    loading,
    loadError,
    fetchList,
    setCurrent,
    findByCode,
  }
})
