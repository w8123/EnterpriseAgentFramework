import { computed } from 'vue'
import { useCatalogQuery } from '@/composables/useCatalogQuery'

export function useUsagePagination(total: () => number) {
  const catalog = useCatalogQuery('usage', [])
  const pageSize = catalog.size
  const currentPage = computed(() => Math.min(catalog.page.value, Math.max(1, Math.ceil(total() / pageSize.value))))
  function changePage(page: number, size: number) {
    if (size !== pageSize.value) void catalog.changeSize(size)
    else void catalog.changePage(page)
  }
  return { currentPage, pageSize, changePage }
}
