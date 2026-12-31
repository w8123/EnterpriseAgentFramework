import type { GlossaryEntry, PageLocation, RegisteredPage } from '@/api/projectSemantics'

export function termLabel(entry: GlossaryEntry) {
  return [entry.term, entry.key, ...entry.aliases ?? []].join(' · ')
}

export function pageLabel(page: RegisteredPage) {
  return [page.title, page.routePattern, page.pageKey].filter(Boolean).join(' · ')
}

export function pageReferences(pages: RegisteredPage[]) {
  const byKey = new Map(pages.map(page => [page.pageKey, page]))
  const byRoute = new Map<string, RegisteredPage | null>()
  for (const page of pages) {
    const route = page.routePattern
    if (route) byRoute.set(route, byRoute.has(route) ? null : page)
  }
  return (location: PageLocation) => {
    const { pageKey, routePath } = location
    const page = pageKey ? byKey.get(pageKey) : routePath ? byRoute.get(routePath) : undefined
    let warning = ''
    if (pageKey && !page) warning = '未匹配到登记页面 ' + pageKey
    else if (pageKey && routePath && routePath !== page?.routePattern)
      warning = '页面路由已变化 ' + routePath + ' → ' + (page?.routePattern || '无路由')
    else if (routePath && page === null) warning = '多个页面使用路由 ' + routePath + '，请选择登记页面'
    else if (routePath && !page) warning = '路由未登记，请核对 ' + routePath
    return { page, warning }
  }
}
