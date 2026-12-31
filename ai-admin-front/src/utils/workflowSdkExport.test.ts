import { describe, expect, it } from 'vitest'
import { generateJavaReachGraphCode } from './workflowJavaCodegen'
import { generatePythonReachGraphCode, generateTypeScriptReachGraphCode } from './workflowPolyglotCodegen'

function sources(graphSpec: Record<string, unknown>) {
  return {
    java: generateJavaReachGraphCode({ graphSpec }).javaSource,
    py: generatePythonReachGraphCode({ graphSpec }).definitionSource,
    ts: generateTypeScriptReachGraphCode({ graphSpec }).definitionSource,
  }
}

describe('Studio GraphSpec SDK export', () => {
  it.each([undefined, 'RUNNER', 'assigned'])('exports only active reviewers for mode %s', (approverMode) => {
    const config = {
      approverMode, approverUsers: [{ username: 'alice' }], approverRoles: ['MANAGER'], allowRunnerApprove: true,
    }
    const outputs = sources({ nodes: [{ id: 'review', type: 'HUMAN_APPROVAL', config }] })
    for (const output of Object.values(outputs)) {
      if (approverMode === 'assigned') {
        expect(output).toContain('"ASSIGNED"')
        expect(output).toContain('alice')
        expect(output).toContain('MANAGER')
        expect(output).toMatch(/allowRunnerApprove|allow_runner_approve/)
      } else {
        expect(output).toContain('"RUNNER"')
        expect(output).not.toMatch(/alice|MANAGER|allowRunnerApprove|allow_runner_approve|ASSIGNED/)
      }
    }
    expect(config.approverUsers).toHaveLength(1)
    expect(config.approverMode).toBe(approverMode)
  })

  it('preserves graph constraints and USER_INPUT bindings, including false, 0 and empty defaults', () => {
    const inputSchema = {
      type: 'object', additionalProperties: false, required: ['count'],
      properties: {
        count: { type: 'integer', enum: [0, 1], minimum: 0, maximum: 1, default: 0 },
        ok: { type: 'boolean', default: false },
        question: { type: 'string', default: '' },
      },
    }
    const fields = [
      { name: 'count', type: 'integer', source: 'input.count', required: true, options: [0, 1], defaultValue: 0 },
      { name: 'ok', type: 'boolean', source: 'input.ok', defaultValue: false },
      { name: 'question', type: 'string', source: 'input.message', defaultValue: '' },
    ]
    const { java, py, ts } = sources({ inputSchema, nodes: [{ id: 'start', type: 'USER_INPUT', config: { fields } }] })
    expect(ts).toContain('.setInputSchema(' + JSON.stringify(inputSchema) + ')')
    expect(ts).toContain('.userInput("start", ' + JSON.stringify(fields) + ')')
    expect(py).toContain('.input_schema({"type": "object", "additionalProperties": False, "required": ["count"]')
    expect(py).toContain('"enum": [0, 1], "minimum": 0, "maximum": 1, "default": 0')
    expect(py).toContain('"default": False')
    expect(py).toContain('"source": "input.message", "defaultValue": ""')
    expect(java).toContain('.inputSchema(mapOf("type", "object", "additionalProperties", Boolean.FALSE')
    expect(java).toContain('"minimum", Integer.valueOf(0), "maximum", Integer.valueOf(1), "default", Integer.valueOf(0)')
    expect(java).toContain('"default", Boolean.FALSE')
    expect(java).toContain('.config("fields", Arrays.<Object>asList(')
    expect(java).toContain('"options", Arrays.<Object>asList(Integer.valueOf(0), Integer.valueOf(1))')
    expect(java).toContain('"source", "input.message", "defaultValue", ""')
    for (const output of [java, py, ts]) expect(output).not.toMatch(/\.inputField\(|\.input_field\(/)
  })

  it('does not silently discard non-object GraphSpec input schemas', () => {
    const input = { graphSpec: { inputSchema: [{ name: 'count' }], nodes: [] } }
    for (const generator of [generateJavaReachGraphCode, generatePythonReachGraphCode, generateTypeScriptReachGraphCode]) {
      expect(() => generator(input)).toThrow('GraphSpec.inputSchema')
    }
  })

  it('distinguishes an empty array, a single null and mixed nulls in Java varargs', () => {
    const inputMapping = { nothing: [], one: [null], values: [null, 0, null] }
    const { java } = sources({ nodes: [{ id: 'lookup', type: 'TOOL', ref: { qualifiedName: 'demo:lookup' }, config: { inputMapping } }] })
    expect(java).toContain('"nothing", Collections.<Object>emptyList()')
    expect(java).toContain('"one", Arrays.<Object>asList((Object) null)')
    expect(java).toContain('"values", Arrays.<Object>asList(null, Integer.valueOf(0), null)')
  })
})
