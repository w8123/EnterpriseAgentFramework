const TOOL_RUNTIME_CONFIG_FIELDS = new Set([
  'configVersion', 'inputMapping', 'args', 'outputAlias', 'needsConfiguration',
  'placeholderReason', 'marketRef', 'description', 'mappingNote',
  'maxRequestTimeMs', 'credentialRef', 'toolConfig', 'ref', 'toolName',
  'qualifiedName', 'projectCode',
  'httpApiAssetId', 'businessBinding', 'sopRequirement',
])

/** Preserves unowned Runtime fields for Tool/API refs without giving them a new UI owner. */
export function toolRuntimeConfigExtras(config: Record<string, unknown>) {
  return Object.fromEntries(Object.entries(config).filter(([key]) => !TOOL_RUNTIME_CONFIG_FIELDS.has(key)))
}
