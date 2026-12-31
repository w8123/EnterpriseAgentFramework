import type { WorkflowGraphCapabilityRef } from '@/types/agent'
import type { ToolNodeConfig } from '@/types/studio'

type Binding = NonNullable<ToolNodeConfig['businessBinding']>
export function readBusinessBinding(raw: unknown, ref?: WorkflowGraphCapabilityRef): Binding {
  const { projectId, projectCode, key, version } = (raw ?? {}) as Binding
  const reference = 'internal-read:' + projectCode + ':' + key
  if (!Number.isSafeInteger(projectId) || projectId < 1 || typeof projectCode !== 'string' || !/^[\w.-]{1,96}$/.test(projectCode)
    || typeof key !== 'string' || !/^(CAPABILITY|HTTP_API):\S{1,255}$/.test(key)
    || typeof version !== 'string' || !/^[a-f0-9]{64}$/.test(version)
    || (ref && (ref.kind !== 'TOOL' || ref.projectCode !== projectCode || ref.qualifiedName !== reference
      || (ref.name != null && ref.name !== reference) || (ref.assetType != null && ref.assetType !== 'INTERNAL_READ')
      || (ref.contractHash != null && ref.contractHash !== version)
      || [ref.assetId, ref.acceptedRevisionId, ref.definitionId, ref.businessContractHash, ref.bindingHash, ref.executionRevision]
        .some(value => value != null))))
    throw new Error('请重新选择业务系统、只读操作和版本，来源标识或契约不一致。')
  return { projectId, projectCode, key, version }
}
