import type { ProjectInstance } from '@/types/registry'
import type { ScanProjectUpsertRequest } from '@/types/scanProject'

export function isSdkBackedProjectKind(kind: string): boolean {
  return kind === 'REGISTERED' || kind === 'HYBRID'
}

export function emptyRegistryProjectEditForm(): ScanProjectUpsertRequest {
  return {
    name: '',
    projectCode: '',
    projectKind: 'REGISTERED',
    environment: 'dev',
    owner: '',
    visibility: 'PRIVATE',
    baseUrl: '',
    businessPageUrl: '',
    contextPath: '',
    specFile: '',
    specContent: '',
  }
}

export function countOfflineInstances(instances: ProjectInstance[]): number {
  return instances.filter((item) => item.status === 'OFFLINE' || item.status === 'STALE').length
}
