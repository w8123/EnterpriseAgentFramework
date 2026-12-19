import { controlRequest } from './request'
import type { DocumentImportJob } from '@/types/import'

/**
 * Upload once into the durable import lifecycle. Preview and commit read the
 * same stored parse result; neither endpoint asks the browser for the file a
 * second time.
 */
export function submitDocumentImportJob(params: {
  file: File
  knowledgeBaseCode: string
  chunkStrategy?: string
  chunkSize?: number
  chunkOverlap?: number
  /** 控制台当前要求解析后确认；服务端会将该值固定为 false。 */
  autoCommit?: boolean
}) {
  const formData = new FormData()
  formData.append('file', params.file)
  formData.append('knowledgeBaseCode', params.knowledgeBaseCode)
  if (params.chunkStrategy) {
    formData.append('chunkStrategy', params.chunkStrategy)
  }
  if (params.chunkSize != null) {
    formData.append('chunkSize', String(params.chunkSize))
  }
  if (params.chunkOverlap != null) {
    formData.append('chunkOverlap', String(params.chunkOverlap))
  }
  formData.append('autoCommit', params.autoCommit ? 'true' : 'false')
  return controlRequest.post<DocumentImportJob>('/api/knowledge/import-jobs', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
  })
}

export function listDocumentImportJobs(code: string) {
  return controlRequest.get<DocumentImportJob[]>('/api/knowledge/bases/' + encodeURIComponent(code) + '/import-jobs', {
    errorFeedback: 'local',
  })
}

export function getDocumentImportJob(jobId: string, includePreview = false) {
  return controlRequest.get<DocumentImportJob>(`/api/knowledge/import-jobs/${encodeURIComponent(jobId)}`, {
    params: { includePreview },
    errorFeedback: 'local',
    timeout: 30000,
  })
}

export function commitDocumentImportJob(jobId: string) {
  return controlRequest.post<DocumentImportJob>(`/api/knowledge/import-jobs/${encodeURIComponent(jobId)}/commit`, null, {
    timeout: 30000,
  })
}

export function retryDocumentImportJob(jobId: string) {
  return controlRequest.post<DocumentImportJob>(`/api/knowledge/import-jobs/${encodeURIComponent(jobId)}/retry`, null, {
    timeout: 30000,
  })
}

export function cancelDocumentImportJob(jobId: string) {
  return controlRequest.post<void>(`/api/knowledge/import-jobs/${encodeURIComponent(jobId)}/cancel`, null, {
    timeout: 30000,
  })
}
