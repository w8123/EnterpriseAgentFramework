import { expect, it } from 'vitest'
import { isInternalTraceSpan, traceNodeTitle } from './traceLabels'

it('labels current spans and keeps real tool names intact', () => {
  expect(traceNodeTitle('span:lookup')).toBe('Graph Span: lookup')
  expect(isInternalTraceSpan('span:lookup')).toBe(true)
  expect(traceNodeTitle('lookup')).toBe('lookup')
  expect(isInternalTraceSpan('lookup')).toBe(false)
  expect(traceNodeTitle('_trace:agentscope.run')).toBe('_trace:agentscope.run')
  expect(isInternalTraceSpan('_trace:agentscope.run')).toBe(true)
})
