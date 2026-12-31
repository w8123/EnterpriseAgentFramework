import { ref } from 'vue'
import { expect, it } from 'vitest'
import type { WorkflowWorkingCopy } from '@/types/workflow'
import { useWorkflowListPresentation } from './useWorkflowListPresentation'

it('keeps manually named workflows visible and makes generated knowledge flows searchable', () => {
  const rows = ref([
    { keySlug: 'kb-qa-human' },
    { keySlug: 'kb-qa-old', extraJson: '{bad' },
    { keySlug: 'generated', extraJson: '{"source":"KNOWLEDGE_QA"}' },
  ] as WorkflowWorkingCopy[])
  const query = ref('')
  const { filteredWorkflows } = useWorkflowListPresentation(rows, query)
  const keys = () => filteredWorkflows.value.map(flow => flow.keySlug)
  expect(keys()).toEqual(['kb-qa-human', 'kb-qa-old'])
  query.value = 'kb-qa-human'
  expect(keys()).toEqual(['kb-qa-human'])
  query.value = 'generated'
  expect(keys()).toEqual(['generated'])
})
