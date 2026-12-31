import { describe, expect, it } from 'vitest'
import { publishedWorkflowRisk } from './publishedWorkflowRisk'
import type { WorkflowVersion } from '@/types/workflow'

function version(snapshot: unknown, nodes = ['USER_INPUT', 'TOOL', 'ANSWER']): WorkflowVersion {
  return { id: 1, workflowId: 'shop', version: '1', status: 'ACTIVE',
    snapshotJson: JSON.stringify(snapshot), graphSpecSnapshotJson: JSON.stringify({ nodes: nodes.map(type => type === 'PARAMETER_EXTRACT'
      ? { type, config: { extractMode: 'expression', inputExpression: 'input', fields: [{ name: 'productId', type: 'string', source: 'input' }] } }
      : { type }) }) }
}

describe('published Workflow risk', () => {
  it('uses the highest declared owner floor of the active published version', () => {
    expect(publishedWorkflowRisk([version({ businessMethodRiskFloor: 'WRITE', httpApiRiskClassified: true })])).toBe('WRITE')
    expect(publishedWorkflowRisk([version({ businessMethodRiskFloor: 'IRREVERSIBLE', httpApiRiskFloor: 'WRITE' })])).toBe('IRREVERSIBLE')
    expect(publishedWorkflowRisk([version({ businessMethodRiskFloor: 'READ', httpApiRiskFloor: 'WRITE' })])).toBe('WRITE')
  })

  it('does not classify retired node configuration as safe to read', () => {
    for (const node of [
      { type: 'LLM', config: { llmConfig: { agentTools: ['orders:write'] } } },
      { type: 'INTERACTION', config: { interactionType: 'PRESENT_OUTPUT', interactionConfig: { interactionType: 'CONFIRM_ACTION' } } },
    ]) {
      expect(publishedWorkflowRisk([{ ...version({}), graphSpecSnapshotJson: JSON.stringify({ nodes: [node] }) }])).toBeUndefined()
    }
  })

  it('only proposes read when the declared floors and simple graph support it', () => {
    const snapshot = { businessMethodRiskFloor: 'READ', httpApiRiskClassified: true }
    expect(publishedWorkflowRisk([version(snapshot)])).toBe('READ')
    expect(publishedWorkflowRisk([version(snapshot, ['USER_INPUT', 'HTTP_REQUEST', 'ANSWER'])])).toBeUndefined()
    expect(publishedWorkflowRisk([version({})])).toBeUndefined()
    expect(publishedWorkflowRisk([{ ...version(snapshot), snapshotJson: '{' }])).toBeUndefined()
    expect(publishedWorkflowRisk([{ ...version(snapshot), status: 'RETIRED' }])).toBeUndefined()
    expect(publishedWorkflowRisk([version(snapshot), version(snapshot)])).toBeUndefined()
  })

  it('recognizes pure deterministic/RAG/LLM and PRESENT_OUTPUT nodes as READ while keeping action/external nodes conservative', () => {
    const readSnapshot = { businessMethodRiskFloor: 'READ', httpApiRiskClassified: true }
    expect(publishedWorkflowRisk([version(readSnapshot, [
      'USER_INPUT', 'TOOL', 'IF_ELSE', 'INTENT_CLASSIFIER', 'PARAMETER_EXTRACT',
      'LLM', 'VARIABLE_ASSIGN', 'TEMPLATE', 'VARIABLE_AGGREGATOR', 'CODE',
      'LIST_OPERATOR', 'FILE_INPUT', 'DOCUMENT_EXTRACT', 'KNOWLEDGE_RETRIEVAL', 'LOOP', 'PARALLEL', 'ANSWER',
    ])])).toBe('READ')

    // Pure RAG workflow without TOOL nodes
    const rag = ['USER_INPUT', 'KNOWLEDGE_RETRIEVAL', 'LLM', 'ANSWER']
    expect(publishedWorkflowRisk([version({ httpApiRiskClassified: true }, rag)])).toBe('READ')
    expect(publishedWorkflowRisk([version({}, rag)])).toBeUndefined()
    const llm = { type: 'LLM', config: { agentTools: ['unclassified'] } }
    expect(publishedWorkflowRisk([{ ...version({ httpApiRiskClassified: true }),
      graphSpecSnapshotJson: JSON.stringify({ nodes: [llm] }) }])).toBeUndefined()

    // INTERACTION is only READ when PRESENT_OUTPUT
    const presentVersion: WorkflowVersion = {
      id: 2,
      workflowId: 'shop',
      version: '1',
      status: 'ACTIVE',
      snapshotJson: JSON.stringify(readSnapshot),
      graphSpecSnapshotJson: JSON.stringify({
        nodes: [
          { type: 'USER_INPUT' },
          { type: 'INTERACTION', config: { interactionType: 'PRESENT_OUTPUT' } },
          { type: 'ANSWER' },
        ],
      }),
    }
    expect(publishedWorkflowRisk([presentVersion])).toBe('READ')

    const confirmInteractionVersion: WorkflowVersion = {
      ...presentVersion,
      graphSpecSnapshotJson: JSON.stringify({
        nodes: [
          { type: 'USER_INPUT' },
          { type: 'INTERACTION', config: { interactionType: 'CONFIRM_ACTION' } },
          { type: 'ANSWER' },
        ],
      }),
    }
    expect(publishedWorkflowRisk([confirmInteractionVersion])).toBeUndefined()

    for (const nonReadType of ['FILE_OUTPUT', 'HTTP_REQUEST', 'MCP_CALL', 'KNOWLEDGE_WRITE', 'HUMAN_APPROVAL', 'PAGE_ACTION', 'SUB_WORKFLOW']) {
      expect(publishedWorkflowRisk([version(readSnapshot, ['USER_INPUT', nonReadType, 'ANSWER'])])).toBeUndefined()
    }
  })
})
