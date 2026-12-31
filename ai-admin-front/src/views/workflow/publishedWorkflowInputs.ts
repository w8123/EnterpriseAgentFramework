import type { WorkflowVersion } from '@/types/workflow'

export function publishedInputProperties(version: WorkflowVersion | undefined) {
  type Field = { type?: string; default?: unknown }
  try {
    const explicit = JSON.parse(version?.snapshotJson || '{}')?.inputSchemaJson
    const schema = explicit != null && explicit !== ''
      ? (typeof explicit === 'string' ? JSON.parse(explicit) : explicit)
      : JSON.parse(version?.graphSpecSnapshotJson || '{}')?.inputSchema
    const fields = schema?.properties
    return (fields && typeof fields === 'object' && !Array.isArray(fields) ? fields : {}) as Record<string, Field>
  } catch {
    return {}
  }
}
