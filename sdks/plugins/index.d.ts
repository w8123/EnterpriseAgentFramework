export type Extension =
  | { kind: 'agentTool'; content: { tool: string; name: `plugin_${string}`; description: string } }
  | { kind: 'page'; content: { tool: string; description: string; fields: Record<string, string>; resultLabel: string } }
  | { kind: 'messageEvent'; content: { on: 'message.received' | 'message.completed'; containsAny: string[]; tag: string } }
  | { kind: 'tool'; content: { runtime: 'javascript'; code: string; example: Record<string, string | number | boolean>; output: 'number' | 'string' | 'boolean' } }
  | { kind: 'skill'; content: Record<string, string> & { 'SKILL.md': string } }
  | { kind: 'mcp'; content: { toolName: string; arguments: string[] } }
  | { kind: 'openapi' | 'workflow'; content: Record<string, unknown> }
export interface Plugin {
  id: string
  name: string
  description: string
  version: string
  contributes: (Extension & { id: string; title: string })[]
}
export function packPlugin(plugin: Plugin): { json: string; sha256: string }
