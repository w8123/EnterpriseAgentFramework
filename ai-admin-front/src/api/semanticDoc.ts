import { controlRequest } from './request'
import type { CatalogClassificationIndex, CatalogClassificationSubjectType, ScanModule } from '@/types/semanticDoc'

const projectPath = (projectId: number) => `/api/business-capabilities/projects/${projectId}`

export function listScanModules(projectId: number) {
  return controlRequest.get<ScanModule[]>(`${projectPath(projectId)}/groups`, { errorFeedback: 'local' })
}
export function createScanModule(projectId: number, displayName: string) {
  return controlRequest.post<ScanModule>(`${projectPath(projectId)}/groups`, { displayName }, { errorFeedback: 'local' })
}
export function getCatalogClassificationIndex(projectId: number, subjectType: CatalogClassificationSubjectType) {
  return controlRequest.get<CatalogClassificationIndex>(`${projectPath(projectId)}/classification/${subjectType}`, { errorFeedback: 'local' })
}
export interface ClassificationAssignment {
  projectId: number; subjectType: CatalogClassificationSubjectType; subjectId: number; revision: number; groupIds: number[]
}
export function getClassificationAssignments(projectId: number, type: CatalogClassificationSubjectType, subjectIds: number[]) {
  return controlRequest.get<ClassificationAssignment[]>(`${projectPath(projectId)}/classification/${type}/assignments`,
    { params: { subjectIds: subjectIds.join(',') }, errorFeedback: 'local' })
}
export function replaceClassifications(projectId: number, type: CatalogClassificationSubjectType,
  body: { subjects: { subjectId: number; expectedRevision: number }[]; groupIds: number[]; newNames: string[] }) {
  return controlRequest.put<ClassificationAssignment[]>(`${projectPath(projectId)}/classification/${type}`, body, { errorFeedback: 'local' })
}
export function renameScanModule(projectId: number, id: number, displayName: string) {
  return controlRequest.put<ScanModule>(`${projectPath(projectId)}/groups/${id}`, { displayName })
}
