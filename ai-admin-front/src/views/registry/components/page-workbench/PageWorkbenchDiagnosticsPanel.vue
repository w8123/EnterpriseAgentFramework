<script setup lang="ts">
import { computed } from 'vue'
import {
  CircleCheck,
  CircleClose,
  InfoFilled,
  Monitor,
  Refresh,
  Warning,
} from '@element-plus/icons-vue'
import type {
  PageIntegrationReadiness,
  PageIntegrationReadinessItem,
  ProjectPage,
} from '@/types/pageWorkbench'
import { pageWorkbenchReadinessStatusLabel } from '@/utils/pageWorkbenchPresentation'

const props = defineProps<{
  page: ProjectPage
  readiness?: PageIntegrationReadiness | null
  readinessLoading?: boolean
}>()

const emit = defineEmits<{
  check: [page: ProjectPage]
}>()

const statusCounts = computed(() => {
  const counts: Record<PageIntegrationReadinessItem['status'], number> = {
    PASS: 0,
    PENDING: 0,
    FAIL: 0,
    WARN: 0,
    NOT_REQUIRED: 0,
  }
  for (const item of props.readiness?.items || []) {
    counts[item.status] += 1
  }
  return counts
})

const recommendedNextStep = computed(() => {
  const readiness = props.readiness
  if (!readiness) return null

  const firstAttentionItem = readiness.items.find(
    (item) => !['PASS', 'NOT_REQUIRED'].includes(item.status),
  )
  if (!firstAttentionItem) {
    return {
      status: 'PASS' as const,
      title: '接入检查已通过',
      message: '页面信息、动作注册和最近一次真实执行均已验证。可在「使用引用」核对关联流程与 Agent，或继续接入下一个页面。',
    }
  }

  const guidanceByKey: Record<string, { title: string; message: string }> = {
    PAGE_DEFINITION_READY: {
      title: '先补齐页面定位信息',
      message: '补充页面路由或入口组件路径后重新检查。ReachAI 需要这一信息将页面动作、浏览器会话和验收证据归到同一个业务页面。',
    },
    PAGE_ACTION_CATALOG_READY: {
      title: '先建立可调用的页面动作',
      message: '通过 AI 编程工具生成页面动作，或在业务前端页面通过 Page Bridge registerAction(...) 上报至少一个只读动作后重新检查。',
    },
    PAGE_BRIDGE_SESSION_READY: {
      title: '打开目标业务页面建立会话',
      message: '确认业务页面已挂载 ReachAI Embed SDK 和对话入口，然后在该页面刷新一次。平台观测到真实 Page Bridge 会话后，会自动更新此项。',
    },
    PAGE_ACTION_BINDING_READY: {
      title: '对齐页面操作的 actionKey',
      message: '在业务页面的 registerAction(...) 中注册目录里的每个页面操作，并确保 actionKey 完全一致；刷新业务页面后重新检查。',
    },
    PAGE_ACTION_RUNTIME_READY: {
      title: '执行一次真实页面操作',
      message: '在业务页面的嵌入对话中发起一个已发布的只读查询，例如“查询课程列表”。收到真实结果后重新检查，平台不会把模拟结果当作验收证据。',
    },
    PAGE_BROWSER_E2E_READY: {
      title: '完成浏览器端真实对话验收',
      message: '在当前业务页面通过 ReachAI 对话入口发送一条真实消息并收到回复，再刷新验收任务。只有浏览器侧实际会话会让这项通过。',
    },
  }

  const guidance = guidanceByKey[firstAttentionItem.key]
  return {
    status: firstAttentionItem.status,
    title: guidance?.title || '处理当前待确认项',
    message: guidance?.message
      || `${firstAttentionItem.message} 处理完成后重新检查，以平台观测到的事实为准。`,
  }
})

function readinessType(item: PageIntegrationReadinessItem) {
  if (item.status === 'PASS') return 'success'
  if (item.status === 'FAIL') return 'danger'
  if (item.status === 'WARN') return 'warning'
  return 'info'
}

function readinessIcon(status: PageIntegrationReadinessItem['status']) {
  if (status === 'PASS') return CircleCheck
  if (status === 'FAIL') return CircleClose
  if (status === 'WARN') return Warning
  return InfoFilled
}

function formatDateTime(value?: string) {
  if (!value) return '尚未记录'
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
  <section
    v-loading="readinessLoading"
    class="page-diagnostics-inline"
    role="region"
    aria-label="接入诊断"
  >
    <header class="page-diagnostics-inline__hero">
      <span class="page-diagnostics-inline__hero-icon" aria-hidden="true">
        <el-icon><Monitor /></el-icon>
      </span>
      <div class="page-diagnostics-inline__hero-copy">
        <small>接入诊断</small>
        <h2>页面接入状态</h2>
        <p>以 ReachAI 平台观测到的事实为准，异常只影响对应能力。</p>
      </div>
      <el-button
        :icon="Refresh"
        :loading="readinessLoading"
        @click="emit('check', page)"
      >
        重新检查
      </el-button>
    </header>

    <template v-if="readiness">
      <div
        class="embedded-readiness-summary"
        :class="`is-${readiness.status.toLowerCase()}`"
      >
        <div class="embedded-readiness-summary__main">
          <strong>{{ readiness.message }}</strong>
          <small>检查于 {{ formatDateTime(readiness.checkedAt) }}</small>
        </div>
        <dl class="embedded-readiness-metrics" aria-label="检查项统计">
          <div>
            <dt>通过</dt>
            <dd>{{ statusCounts.PASS }}</dd>
          </div>
          <div>
            <dt>待确认</dt>
            <dd>{{ statusCounts.PENDING }}</dd>
          </div>
          <div>
            <dt>需注意</dt>
            <dd>{{ statusCounts.WARN }}</dd>
          </div>
          <div>
            <dt>未通过</dt>
            <dd>{{ statusCounts.FAIL }}</dd>
          </div>
          <div>
            <dt>无需验收</dt>
            <dd>{{ statusCounts.NOT_REQUIRED }}</dd>
          </div>
        </dl>
      </div>

      <section
        v-if="recommendedNextStep"
        class="page-diagnostics-next-step"
        :class="`is-${recommendedNextStep.status.toLowerCase()}`"
        aria-live="polite"
      >
        <el-icon aria-hidden="true">
          <CircleCheck v-if="recommendedNextStep.status === 'PASS'" />
          <InfoFilled v-else />
        </el-icon>
        <div>
          <small>建议下一步</small>
          <strong>{{ recommendedNextStep.title }}</strong>
          <p>{{ recommendedNextStep.message }}</p>
        </div>
      </section>

      <div class="embedded-readiness-grid">
        <article
          v-for="item in readiness.items"
          :key="item.key"
          :class="`is-${item.status.toLowerCase()}`"
        >
          <span class="embedded-readiness-mark" aria-hidden="true">
            <el-icon>
              <component :is="readinessIcon(item.status)" />
            </el-icon>
          </span>
          <span class="embedded-readiness-copy">
            <header>
              <strong>{{ item.label }}</strong>
              <el-tag
                :type="readinessType(item)"
                effect="light"
                size="small"
                round
              >
                {{ pageWorkbenchReadinessStatusLabel(item.status) }}
              </el-tag>
            </header>
            <p>{{ item.message }}</p>
          </span>
        </article>
      </div>

      <p class="page-diagnostics-inline__note">
        <el-icon><InfoFilled /></el-icon>
        <span>异常只影响对应能力，不会伪造其他区域状态。</span>
      </p>
    </template>

    <div
      v-else-if="!readinessLoading"
      class="page-diagnostics-inline__empty"
    >
      <el-icon><Monitor /></el-icon>
      <strong>还没有诊断结果</strong>
      <p>重新检查以读取页面接入状态</p>
      <el-button
        type="primary"
        :icon="Refresh"
        @click="emit('check', page)"
      >
        重新检查
      </el-button>
    </div>
  </section>
</template>

<style scoped>
.page-diagnostics-inline {
  min-width: 0;
  min-height: 0;
  flex: 1;
  padding: var(--layout-panel-padding);
  overflow-y: auto;
  background: transparent;
  scrollbar-gutter: stable;
  scrollbar-width: thin;
}

.page-diagnostics-inline__hero {
  display: grid;
  align-items: center;
  gap: 14px;
  margin-bottom: 16px;
  padding: 16px 18px;
  border: 1px solid color-mix(in srgb, var(--brand-primary) 16%, var(--border-subtle));
  border-radius: 14px;
  background: var(--surface-reading-header);
  box-shadow: 0 10px 24px rgb(var(--brand-primary-rgb) / 0.05);
  grid-template-columns: 44px minmax(0, 1fr) auto;
}

.page-diagnostics-inline__hero-icon {
  display: inline-grid;
  width: 44px;
  height: 44px;
  border-radius: 13px;
  background: linear-gradient(145deg, var(--brand-primary), var(--brand-hover));
  color: var(--text-inverse);
  box-shadow: 0 8px 18px rgb(var(--brand-primary-rgb) / 0.24);
  place-items: center;
}

.page-diagnostics-inline__hero-icon .el-icon {
  font-size: 1.15rem;
}

.page-diagnostics-inline__hero-copy,
.page-diagnostics-inline__hero-copy small,
.page-diagnostics-inline__hero-copy h2,
.page-diagnostics-inline__hero-copy p {
  display: block;
  min-width: 0;
  margin: 0;
}

.page-diagnostics-inline__hero-copy small {
  margin-bottom: 3px;
  color: var(--brand-active);
  font-size: 0.66rem;
  font-weight: 760;
  letter-spacing: 0.02em;
}

.page-diagnostics-inline__hero-copy h2 {
  color: var(--text-primary);
  font-size: 1.05rem;
  line-height: 1.35;
}

.page-diagnostics-inline__hero-copy p {
  margin-top: 5px;
  color: var(--text-secondary);
  font-size: 0.72rem;
  line-height: 1.5;
}

.page-diagnostics-inline__note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 14px 0 0;
  padding: 10px 12px;
  border-radius: 10px;
  background: color-mix(
    in srgb,
    var(--brand-primary) 6%,
    var(--surface-solid-panel)
  );
  color: var(--text-secondary);
  font-size: 0.7rem;
  line-height: 1.5;
}

.page-diagnostics-inline__note .el-icon {
  flex: 0 0 auto;
  margin-top: 1px;
  color: var(--brand-active);
}

.page-diagnostics-next-step {
  display: grid;
  align-items: start;
  gap: 10px;
  margin-top: 12px;
  padding: 12px 14px;
  border: 1px solid color-mix(in srgb, var(--brand-primary) 22%, var(--border-subtle));
  border-radius: 12px;
  background: color-mix(in srgb, var(--brand-primary) 5%, var(--surface-solid-panel));
  grid-template-columns: 28px minmax(0, 1fr);
}

.page-diagnostics-next-step > .el-icon {
  display: grid;
  width: 28px;
  height: 28px;
  border-radius: 9px;
  background: color-mix(in srgb, var(--brand-primary) 12%, var(--surface-solid-control));
  color: var(--brand-active);
  place-items: center;
}

.page-diagnostics-next-step.is-pass {
  border-color: color-mix(in srgb, var(--status-success) 28%, var(--border-subtle));
  background: color-mix(in srgb, var(--status-success) 6%, var(--surface-solid-panel));
}

.page-diagnostics-next-step.is-pass > .el-icon {
  background: color-mix(in srgb, var(--status-success) 14%, var(--surface-solid-control));
  color: var(--status-success);
}

.page-diagnostics-next-step.is-fail {
  border-color: color-mix(in srgb, var(--status-danger) 28%, var(--border-subtle));
  background: color-mix(in srgb, var(--status-danger) 5%, var(--surface-solid-panel));
}

.page-diagnostics-next-step.is-pending,
.page-diagnostics-next-step.is-warn {
  border-color: color-mix(in srgb, var(--status-warning) 28%, var(--border-subtle));
  background: color-mix(in srgb, var(--status-warning) 5%, var(--surface-solid-panel));
}

.page-diagnostics-next-step small,
.page-diagnostics-next-step strong,
.page-diagnostics-next-step p {
  display: block;
  margin: 0;
}

.page-diagnostics-next-step small {
  color: var(--brand-active);
  font-size: 0.62rem;
  font-weight: 760;
}

.page-diagnostics-next-step strong {
  margin-top: 2px;
  color: var(--text-primary);
  font-size: 0.78rem;
  line-height: 1.45;
}

.page-diagnostics-next-step p {
  margin-top: 4px;
  color: var(--text-secondary);
  font-size: 0.69rem;
  line-height: 1.55;
}

.page-diagnostics-inline__empty {
  display: flex;
  min-height: 280px;
  align-items: center;
  justify-content: center;
  flex-direction: column;
  gap: 8px;
  padding: 28px 18px;
  border: 1px dashed var(--border-subtle);
  border-radius: 14px;
  background: color-mix(
    in srgb,
    var(--surface-solid-disabled) 34%,
    var(--surface-solid-panel)
  );
  text-align: center;
}

.page-diagnostics-inline__empty > .el-icon {
  color: var(--brand-active);
  font-size: 1.45rem;
}

.page-diagnostics-inline__empty strong {
  color: var(--text-primary);
  font-size: 0.88rem;
}

.page-diagnostics-inline__empty p {
  margin: 0 0 8px;
  color: var(--text-muted);
  font-size: 0.74rem;
}

.embedded-readiness-summary {
  display: grid;
  align-items: center;
  gap: 16px;
  margin-top: 0;
  padding: 16px 18px;
  border: 1px solid var(--border-subtle);
  border-radius: 14px;
  background: color-mix(in srgb, var(--surface-solid-overlay) 90%, transparent);
  box-shadow: 0 10px 24px rgb(var(--brand-primary-rgb) / 0.04);
  grid-template-columns: minmax(0, 1fr) auto;
}

.embedded-readiness-summary.is-pass {
  border-color: color-mix(
    in srgb,
    var(--status-success) 28%,
    var(--border-subtle)
  );
  background:
    linear-gradient(
      135deg,
      color-mix(in srgb, var(--status-success) 10%, var(--surface-solid-panel)),
      var(--surface-solid-panel)
    );
}

.embedded-readiness-summary.is-fail {
  border-color: color-mix(
    in srgb,
    var(--status-danger) 28%,
    var(--border-subtle)
  );
  background:
    linear-gradient(
      135deg,
      color-mix(in srgb, var(--status-danger) 10%, var(--surface-solid-panel)),
      var(--surface-solid-panel)
    );
}

.embedded-readiness-summary.is-pending {
  border-color: color-mix(
    in srgb,
    var(--status-warning) 28%,
    var(--border-subtle)
  );
  background:
    linear-gradient(
      135deg,
      color-mix(in srgb, var(--status-warning) 10%, var(--surface-solid-panel)),
      var(--surface-solid-panel)
    );
}

.embedded-readiness-summary__main,
.embedded-readiness-summary__main strong,
.embedded-readiness-summary__main small {
  display: block;
  min-width: 0;
  margin: 0;
}

.embedded-readiness-summary strong {
  color: var(--text-primary);
  font-size: 0.86rem;
  line-height: 1.45;
}

.embedded-readiness-summary small {
  margin-top: 6px;
  color: var(--text-muted);
  font-size: 0.68rem;
}

.embedded-readiness-metrics {
  display: grid;
  margin: 0;
  grid-template-columns: repeat(4, minmax(52px, auto));
  gap: 8px;
}

.embedded-readiness-metrics > div {
  min-width: 56px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  background: color-mix(in srgb, var(--surface-solid-panel) 88%, transparent);
  text-align: center;
}

.embedded-readiness-metrics dt,
.embedded-readiness-metrics dd {
  margin: 0;
}

.embedded-readiness-metrics dt {
  color: var(--text-muted);
  font-size: 0.62rem;
  font-weight: 700;
}

.embedded-readiness-metrics dd {
  margin-top: 4px;
  color: var(--text-primary);
  font-size: 0.92rem;
  font-weight: 780;
}

.embedded-readiness-grid {
  display: grid;
  margin-top: 12px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.embedded-readiness-grid article {
  display: grid;
  min-width: 0;
  align-items: start;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background:
    linear-gradient(
      90deg,
      color-mix(in srgb, var(--brand-primary) 5%, transparent),
      transparent 36%
    ),
    var(--surface-solid-panel);
  box-shadow: 0 8px 18px rgb(var(--brand-primary-rgb) / 0.03);
  grid-template-columns: 36px minmax(0, 1fr);
  transition:
    border-color var(--motion-duration-fast) ease,
    box-shadow var(--motion-duration-fast) ease,
    transform var(--motion-duration-fast) ease;
}

.embedded-readiness-grid article:hover {
  border-color: color-mix(in srgb, var(--brand-primary) 24%, var(--border-subtle));
  box-shadow: 0 10px 22px rgb(var(--brand-primary-rgb) / 0.06);
  transform: translateY(-1px);
}

.embedded-readiness-grid article.is-pass {
  border-color: color-mix(in srgb, var(--status-success) 24%, var(--border-subtle));
  background:
    linear-gradient(
      90deg,
      color-mix(in srgb, var(--status-success) 8%, transparent),
      transparent 36%
    ),
    var(--surface-solid-panel);
}

.embedded-readiness-grid article.is-fail {
  border-color: color-mix(in srgb, var(--status-danger) 26%, var(--border-subtle));
  background:
    linear-gradient(
      90deg,
      color-mix(in srgb, var(--status-danger) 8%, transparent),
      transparent 36%
    ),
    var(--surface-solid-panel);
}

.embedded-readiness-grid article.is-warn,
.embedded-readiness-grid article.is-pending {
  border-color: color-mix(in srgb, var(--status-warning) 26%, var(--border-subtle));
  background:
    linear-gradient(
      90deg,
      color-mix(in srgb, var(--status-warning) 8%, transparent),
      transparent 36%
    ),
    var(--surface-solid-panel);
}

.embedded-readiness-mark {
  display: inline-grid;
  width: 36px;
  height: 36px;
  border-radius: 11px;
  background: color-mix(
    in srgb,
    var(--brand-primary) 10%,
    var(--surface-solid-control)
  );
  color: var(--brand-active);
  place-items: center;
}

.embedded-readiness-grid article.is-pass .embedded-readiness-mark {
  background: color-mix(in srgb, var(--status-success) 14%, var(--surface-solid-control));
  color: var(--status-success);
}

.embedded-readiness-grid article.is-fail .embedded-readiness-mark {
  background: color-mix(in srgb, var(--status-danger) 14%, var(--surface-solid-control));
  color: var(--status-danger);
}

.embedded-readiness-grid article.is-warn .embedded-readiness-mark,
.embedded-readiness-grid article.is-pending .embedded-readiness-mark {
  background: color-mix(in srgb, var(--status-warning) 14%, var(--surface-solid-control));
  color: var(--status-warning);
}

.embedded-readiness-grid .embedded-readiness-copy {
  min-width: 0;
  flex: 1;
}

.embedded-readiness-copy > header {
  display: flex;
  min-width: 0;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.embedded-readiness-grid strong,
.embedded-readiness-grid p {
  display: block;
  margin: 0;
}

.embedded-readiness-grid strong {
  color: var(--text-primary);
  font-size: 0.8rem;
  line-height: 1.4;
}

.embedded-readiness-grid p {
  margin-top: 6px;
  color: var(--text-secondary);
  font-size: 0.7rem;
  line-height: 1.5;
}

@media (max-width: 720px) {
  .embedded-readiness-grid {
    grid-template-columns: 1fr;
  }

  .page-diagnostics-inline__hero {
    grid-template-columns: 44px minmax(0, 1fr);
  }

  .page-diagnostics-inline__hero > .el-button {
    grid-column: 1 / -1;
    width: 100%;
  }

  .embedded-readiness-summary {
    grid-template-columns: 1fr;
  }

  .embedded-readiness-metrics {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }

  .page-diagnostics-inline {
    padding: 14px;
  }
}

@media (max-width: 620px) {
  .page-diagnostics-inline__hero { grid-template-columns: minmax(0, 1fr); }
  .page-diagnostics-inline { padding: 0; }
}
</style>
