<script setup lang="ts">
import AppDrawer from '@/components/common/AppDrawer.vue'
import type { AnalysisFindingStatus, PageAnalysisFinding } from '@/types/pageWorkbench'
import { pageWorkbenchHumanText } from '@/utils/pageWorkbenchPresentation'

defineProps<{
  modelValue: boolean
  finding: PageAnalysisFinding | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'status-change': [finding: PageAnalysisFinding, status: AnalysisFindingStatus]
  'create-task': [finding: PageAnalysisFinding]
}>()

function findingStatusLabel(status?: string) {
  return (
    {
      UNREAD: '待确认',
      KEPT: '已加入',
      IGNORED: '已忽略',
    }[status || ''] || status || '—'
  )
}

function findingMetaLabel(value?: string, partialLabel = '部分满足') {
  if (value === 'PARTIAL') return partialLabel
  return (
    {
      PENDING: '待确认',
      CONFIRMED: '已确认',
      REJECTED: '不采用',
      FEASIBLE: '可实施',
      NOT_FEASIBLE: '不可实施',
      UNKNOWN: '待评估',
      LOW: '低',
      MEDIUM: '中',
      HIGH: '高',
      COMPLETE: '完整',
      MISSING: '信息不足',
    }[value || ''] || value || '—'
  )
}

function jsonText(value: unknown) {
  if (value == null) return '暂无'
  if (typeof value === 'string') return value
  return JSON.stringify(value, null, 2)
}
</script>

<template>
  <AppDrawer
    :model-value="modelValue"
    title="分析结果详情"
    size="680px"
    class="page-workbench-drawer"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <article v-if="finding" class="finding-detail">
      <header>
        <span>{{ finding.pageKey }}</span>
        <h2>{{ pageWorkbenchHumanText(finding.title, '页面分析结果') }}</h2>
        <el-tag effect="plain">{{ findingStatusLabel(finding.status) }}</el-tag>
      </header>

      <dl class="finding-detail__summary">
        <div>
          <dt>业务确认状态</dt>
          <dd>{{ findingMetaLabel(finding.businessConfirmStatus) }}</dd>
        </div>
        <div>
          <dt>技术可行性</dt>
          <dd>{{ findingMetaLabel(finding.technicalFeasibility, '部分可实施') }}</dd>
        </div>
        <div>
          <dt>操作风险</dt>
          <dd>{{ findingMetaLabel(finding.operationRisk) }}</dd>
        </div>
        <div>
          <dt>信息完整度</dt>
          <dd>{{ findingMetaLabel(finding.informationCompleteness, '部分完整') }}</dd>
        </div>
      </dl>

      <section>
        <h3>使用示例</h3>
        <p>{{ pageWorkbenchHumanText(finding.useCase, '尚未提供中文使用示例。') }}</p>
      </section>
      <section>
        <h3>已确认事实</h3>
        <p>{{ pageWorkbenchHumanText(finding.confirmedFact, '当前结果未提供中文事实说明，请重新发起页面分析。') }}</p>
      </section>
      <section v-if="finding.technicalInference">
        <h3>技术推断</h3>
        <p>{{ pageWorkbenchHumanText(finding.technicalInference, '当前结果未提供中文技术推断。') }}</p>
      </section>
      <section v-if="finding.openQuestion">
        <h3>仍需确认</h3>
        <p>{{ pageWorkbenchHumanText(finding.openQuestion, '当前结果未提供中文待确认事项。') }}</p>
      </section>
      <section>
        <h3>分析依据</h3>
        <pre>{{ jsonText(finding.evidence) }}</pre>
      </section>
      <section>
        <h3>相关代码和已有配置</h3>
        <pre>{{ jsonText(finding.codeReferences) }}</pre>
      </section>
      <section>
        <h3>实现参考</h3>
        <p>{{ pageWorkbenchHumanText(finding.implementationReference, '尚未提供中文实现参考。') }}</p>
      </section>
      <section>
        <h3>验收条件</h3>
        <p>{{ pageWorkbenchHumanText(finding.acceptanceCriteria, '尚未提供中文验收条件。') }}</p>
      </section>

      <footer>
        <el-button
          v-if="finding.status === 'KEPT'"
          @click="emit('status-change', finding, 'UNREAD')"
        >
          移出目标
        </el-button>
        <el-button
          v-else
          @click="emit('status-change', finding, 'KEPT')"
        >
          加入目标
        </el-button>
        <el-button
          v-if="finding.status === 'KEPT'"
          type="primary"
          @click="emit('update:modelValue', false); emit('create-task', finding)"
        >
          新建 AI 编程任务
        </el-button>
      </footer>
    </article>
  </AppDrawer>
</template>
