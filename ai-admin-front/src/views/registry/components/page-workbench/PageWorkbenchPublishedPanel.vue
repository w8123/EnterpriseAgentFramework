<script setup lang="ts">
import { computed } from 'vue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import { Refresh } from '@element-plus/icons-vue'
import type { ProjectPage, PublishedPageWorkflow } from '@/types/pageWorkbench'
import {
  pageWorkbenchActionTitle,
  pageWorkbenchHumanText,
  pageWorkbenchModuleName,
  pageWorkbenchPageName,
  pageWorkbenchRiskLabel,
  pageWorkbenchSourceLabel,
} from '@/utils/pageWorkbenchPresentation'

const props = defineProps<{
  workflows: PublishedPageWorkflow[]
  onboardedPages?: ProjectPage[]
  unavailable?: boolean
  loading?: boolean
}>()

const emit = defineEmits<{
  refresh: []
  accept: [workflow: PublishedPageWorkflow]
  run: [workflow: PublishedPageWorkflow]
  openPage: [page: ProjectPage]
  debugPage: [page: ProjectPage]
}>()

const hasAnyOnline = computed(() => (
  props.workflows.length > 0 || (props.onboardedPages?.length ?? 0) > 0
))

function formatDateTime(value?: string) {
  if (!value) return '暂无调用'
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  }).format(new Date(value))
}
</script>

<template>
  <section class="page-workbench-section published-section" v-loading="loading">
    <div class="page-workbench-section__header">
      <div>
        <h2>在线能力</h2>
        <p>查看已通过项目接入工作台开放的页面操作能力，以及已发布的专属页面工作流和运行表现。</p>
      </div>
      <el-button :icon="Refresh" @click="emit('refresh')">刷新</el-button>
    </div>

    <LiquidGlassNotice
      v-if="unavailable"
      class="published-unavailable"
      type="warning"
      source="backdrop"
      title="运行服务的发布数据当前不可用"
      description="已发布工作流列表不会使用缓存或模拟指标。请确认运行服务可访问后重试。"
    />

    <div v-if="onboardedPages?.length" class="published-list published-list--pages">
      <article v-for="page in onboardedPages" :key="`page:${page.id}`">
        <header>
          <div>
            <small>{{ pageWorkbenchModuleName(page.moduleName, page.moduleKey) }} · {{ page.routePattern || page.pageKey }}</small>
            <h3>{{ pageWorkbenchPageName(page) }}</h3>
            <p>
              来源：{{ pageWorkbenchSourceLabel(page.sourceType) }} · 已登记 {{ page.actions.length }} 个可执行页面操作，可直接用于嵌入式页面助手与员工 AI 工具协同。
            </p>
          </div>
          <el-tag type="success" effect="plain">已接入</el-tag>
        </header>

        <div v-if="page.actions.length" class="published-detail">
          <span v-for="action in page.actions.slice(0, 6)" :key="action.id">
            <strong>{{ pageWorkbenchActionTitle(action) }}</strong>
            {{ action.actionKey }}
          </span>
        </div>

        <footer>
          <span>页面标识：{{ page.pageKey }}</span>
          <div class="published-actions">
            <el-button plain @click="emit('openPage', page)">查看页面详情</el-button>
            <el-button type="primary" plain @click="emit('debugPage', page)">在线调试操作</el-button>
          </div>
        </footer>
      </article>
    </div>

    <div v-if="workflows.length" class="published-list">
      <article v-for="workflow in workflows" :key="`${workflow.workflowId}:${workflow.pageKey}`">
        <header>
          <div>
            <small>{{ workflow.pageKey }}</small>
            <h3>
              {{
                pageWorkbenchHumanText(
                  workflow.workflowName,
                  `页面工作流 · ${workflow.pageKey}`,
                )
              }}
            </h3>
            <p>
              {{
                pageWorkbenchHumanText(
                  workflow.workflowDescription,
                  '当前工作流尚未提供中文说明。',
                )
              }}
            </p>
          </div>
          <el-tag type="success" effect="plain">运行中</el-tag>
        </header>

        <dl class="published-metrics">
          <div>
            <dt>工作流版本</dt>
            <dd>{{ workflow.workflowVersion }}</dd>
          </div>
          <div>
            <dt>关联智能体</dt>
            <dd>
              {{
                pageWorkbenchHumanText(
                  workflow.agentName,
                  `智能体 · ${workflow.agentKeySlug}`,
                )
              }}
            </dd>
          </div>
          <div>
            <dt>近 30 天调用</dt>
            <dd>{{ workflow.recentCallCount }}</dd>
          </div>
          <div>
            <dt>成功率</dt>
            <dd>{{ workflow.successRate == null ? '暂无数据' : `${workflow.successRate}%` }}</dd>
          </div>
        </dl>

        <div class="published-detail">
          <span>
            <strong>发布时间</strong>
            {{ formatDateTime(workflow.publishedAt) }}
          </span>
          <span>
            <strong>最近调用</strong>
            {{ formatDateTime(workflow.latestCallAt) }}
          </span>
          <span>
            <strong>调用名称</strong>
            {{ workflow.toolName }}
          </span>
        </div>

        <footer>
          <span>
            风险：{{ pageWorkbenchRiskLabel(workflow.riskLevel) }}
            <template v-if="workflow.permissionKey"> · 权限：{{ workflow.permissionKey }}</template>
          </span>
          <div class="published-actions">
            <el-button
              v-if="workflow.latestTraceId"
              plain
              @click="emit('run', workflow)"
            >
              查看最近运行
            </el-button>
            <el-button type="primary" plain @click="emit('accept', workflow)">
              发起浏览器验收
            </el-button>
          </div>
        </footer>
      </article>
    </div>

    <el-empty
      v-else-if="!unavailable && !hasAnyOnline"
      :image-size="108"
      description="还没有已开放的页面能力或已发布的业务页面工作流"
    >
      <p class="published-empty-hint">在项目接入工作台确认开放模块，或完成单页工作流发布后，在线能力会出现在这里。</p>
    </el-empty>
  </section>
</template>
