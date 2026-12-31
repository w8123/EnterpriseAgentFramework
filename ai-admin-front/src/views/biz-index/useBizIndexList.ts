import { ref } from 'vue'
import type { BizIndex } from '@/types/bizIndex'
import { getBizIndexList } from '@/api/bizIndex'
import { errorText } from './indexAccess'

// 列表只服务当前页面，不把上个账号或项目的数据留在全局缓存。
export function useBizIndexList(inScope: (row: BizIndex) => boolean) {
  const indexes = ref<BizIndex[]>([])
  const loading = ref(false)
  const error = ref('')
  let generation = 0

  function reset() {
    generation++
    indexes.value = []
    loading.value = false
    error.value = ''
  }

  async function fetchList() {
    const request = ++generation
    loading.value = true
    error.value = ''
    try {
      const { data } = await getBizIndexList()
      if (!Array.isArray(data)) throw new Error('索引列表格式异常，请刷新。')
      if (request === generation) indexes.value = data.filter(inScope)
    } catch (e) {
      if (request === generation) {
        error.value = errorText(e)
        indexes.value = []
      }
    } finally {
      if (request === generation) loading.value = false
    }
  }
  return { indexes, loading, error, fetchList, reset }
}
