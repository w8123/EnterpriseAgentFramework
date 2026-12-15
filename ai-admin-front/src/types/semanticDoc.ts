export interface ScanModule {
  id: number
  projectId: number
  name: string
  displayName: string
  sourceClasses: string[]
}

export type CatalogClassificationSubjectType = 'BUSINESS_METHOD' | 'HTTP_API'
export interface CatalogClassificationGroup extends ScanModule { memberCount: number }
/** Complete, typed owner memberships for one authorized project; never a page projection. */
export interface CatalogClassificationIndex {
  projectId: number
  subjectType: CatalogClassificationSubjectType
  groups: CatalogClassificationGroup[]
  memberships: Array<{ subjectId: number; groupIds: number[] }>
  ungroupedCount: number
}
