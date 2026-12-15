import { computed } from 'vue'
import type { Ref } from 'vue'
import type { Component } from 'vue'
import {
  Briefcase,
  ChatDotRound,
  Coin,
  Collection,
  Connection,
  Document,
  Finished,
  Files,
  Filter,
  Guide,
  Link,
  MagicStick,
  Operation,
  SetUp,
  Switch,
  Share,
} from '@element-plus/icons-vue'
import LlmModelIcon from '@/components/icons/LlmModelIcon.vue'
import type { WorkflowGraphNodeTypeDescriptor as NodeTypeDescriptor } from '@/types/workflow'
import type { CanvasNodeKind } from '@/types/studio'
import { STUDIO_NODE_GROUPS, STUDIO_NODE_REGISTRY, enabledStudioNodeKinds, studioNodeCapabilityMap } from '@/utils/studioNodeRegistry'

export type WorkflowStudioPaletteItem = {
  kind: CanvasNodeKind
  label: string
  meta: string
  icon: Component
  hint: string
}

export type WorkflowStudioPaletteGroup = {
  title: string
  icon: Component
  items: WorkflowStudioPaletteItem[]
}

export interface UseWorkflowStudioPaletteDeps {
  nodeSearchKeyword: Ref<string>
  nodeTypes: Ref<NodeTypeDescriptor[]>
  graphNodeTypeCapabilitiesLoaded: Ref<boolean>
}

const nodeIconMap: Record<CanvasNodeKind, Component> = {
  start: SetUp,
  end: Finished,
  userInput: ChatDotRound,
  interaction: SetUp,
  pageAction: Link,
  llm: LlmModelIcon,
  tool: Briefcase,
  knowledge: Coin,
  condition: Switch,
  variable: SetUp,
  template: Document,
  parameter: MagicStick,
  http: Link,
  answer: Finished,
  code: Document,
  classifier: SetUp,
  aggregate: SetUp,
  approval: Finished,
  loop: SetUp,
  parallel: Share,
  listOperator: Filter,
  subWorkflow: Operation,
  knowledgeWrite: Collection,
  fileInput: Files,
  fileOutput: Files,
  documentExtract: Files,
  mcp: Connection,
  skill: Guide,
}

const groupIconMap: Record<string, Component> = {
  Cpu: LlmModelIcon,
  ChatDotRound,
  Connection,
  Collection,
  Operation,
  Document,
}

const kindColorMap: Record<'start'|'end'|'answer'|'approval'|'llm'|'classifier'|'tool'|'http'|'mcp'|'skill'|'knowledge'|'knowledgeWrite'|'fileInput'|'fileOutput'|'documentExtract'|'condition'|'variable'|'aggregate'|'loop'|'parallel'|'listOperator'|'subWorkflow', { border: string; bg: string }> = {
  start: { border: '#34d399', bg: 'rgba(52, 211, 153, 0.12)' },
  end: { border: '#34d399', bg: 'rgba(52, 211, 153, 0.12)' },
  answer: { border: '#34d399', bg: 'rgba(52, 211, 153, 0.12)' },
  approval: { border: '#34d399', bg: 'rgba(52, 211, 153, 0.12)' },
  llm: { border: '#7c6cff', bg: 'rgba(124, 108, 255, 0.12)' },
  classifier: { border: '#7c6cff', bg: 'rgba(124, 108, 255, 0.12)' },
  tool: { border: '#5b8def', bg: 'rgba(91, 141, 239, 0.12)' },
  http: { border: '#5b8def', bg: 'rgba(91, 141, 239, 0.12)' },
  mcp: { border: '#5b8def', bg: 'rgba(91, 141, 239, 0.12)' },
  skill: { border: '#10b981', bg: 'rgba(16, 185, 129, 0.12)' },
  knowledge: { border: '#22c55e', bg: 'rgba(34, 197, 94, 0.12)' },
  knowledgeWrite: { border: '#22c55e', bg: 'rgba(34, 197, 94, 0.12)' },
  fileInput: { border: '#0d9488', bg: 'rgba(13, 148, 136, 0.12)' },
  fileOutput: { border: '#0369a1', bg: 'rgba(3, 105, 161, 0.12)' },
  documentExtract: { border: '#22c55e', bg: 'rgba(34, 197, 94, 0.12)' },
  condition: { border: '#f59e0b', bg: 'rgba(245, 158, 11, 0.12)' },
  variable: { border: '#f59e0b', bg: 'rgba(245, 158, 11, 0.12)' },
  aggregate: { border: '#f59e0b', bg: 'rgba(245, 158, 11, 0.12)' },
  loop: { border: '#f59e0b', bg: 'rgba(245, 158, 11, 0.12)' },
  parallel: { border: '#f59e0b', bg: 'rgba(245, 158, 11, 0.12)' },
  listOperator: { border: '#f59e0b', bg: 'rgba(245, 158, 11, 0.12)' },
  subWorkflow: { border: '#5b8def', bg: 'rgba(91, 141, 239, 0.12)' },
}

export function useWorkflowStudioPalette(deps: UseWorkflowStudioPaletteDeps) {
  const { nodeSearchKeyword, nodeTypes, graphNodeTypeCapabilitiesLoaded } = deps

  const graphNodeCompositionByKind = computed(() => studioNodeCapabilityMap(nodeTypes.value))
  const enabledPaletteKinds = computed(() =>
    enabledStudioNodeKinds(nodeTypes.value, graphNodeTypeCapabilitiesLoaded.value),
  )

  const paletteGroups = computed<WorkflowStudioPaletteGroup[]>(() =>
    STUDIO_NODE_GROUPS.map((group) => ({
      title: group.title,
      icon: groupIconMap[group.icon] || Operation,
      items: Object.values(STUDIO_NODE_REGISTRY)
        .filter((item) =>
          item.group === group.title
          && item.category !== 'system'
          && enabledPaletteKinds.value.has(item.kind),
        )
        .map((item) => {
          const capability = graphNodeCompositionByKind.value[item.kind]
          const baseMeta = item.meta || '通用'
          const meta = capability?.maturity === 'BETA' ? `${baseMeta} · Beta` : baseMeta
          return {
            kind: item.kind,
            label: item.label,
            meta,
            icon: nodeIconMap[item.kind],
            hint: item.hint,
          }
        }),
    })).filter((group) => group.items.length),
  )

  const filteredPaletteGroups = computed<WorkflowStudioPaletteGroup[]>(() => {
    const keyword = nodeSearchKeyword.value.trim().toLowerCase()
    const groups = paletteGroups.value
    if (!keyword) return groups
    return groups
      .map((group) => ({
        ...group,
        items: group.items.filter((item) =>
          [item.label, item.meta, item.hint, item.kind, group.title].some((value) =>
            String(value).toLowerCase().includes(keyword),
          ),
        ),
      }))
      .filter((group) => group.items.length > 0)
  })

  function kindColor(kind: CanvasNodeKind) {
    return kindColorMap[kind as keyof typeof kindColorMap] || { border: '#6f63ff', bg: 'rgba(111, 99, 255, 0.12)' }
  }

  function nodeIcon(kind: CanvasNodeKind): Component {
    return nodeIconMap[kind]
  }

  return {
    paletteGroups,
    filteredPaletteGroups,
    kindColor,
    nodeIcon,
  }
}
