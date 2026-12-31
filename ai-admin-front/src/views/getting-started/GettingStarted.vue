<template>
  <WorkbenchPage class="getting-started">
    <PageHeader
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="platform"
      title="开始使用"
      description="让员工在业务系统页面或自己的 AI 工具中使用 AI。"
    >
      <template #actions>
        <LiquidGlassButton :loading="loading" @click="reload">
          <el-icon v-if="!loading" aria-hidden="true"><Refresh /></el-icon>
          <span>刷新进度</span>
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <div class="gs-layout">
      <div class="gs-main">
        <LiquidGlassCard as="section" source="wallpaper" class="gs-setup" aria-labelledby="gs-setup-title" :aria-busy="loading">
          <header class="gs-route-head">
            <div class="gs-choices">
              <LiquidGlassSelect v-model="route" aria-label="接入路线" dropdown-title="接入路线" :disabled="loading" @change="reload">
                <el-option value="full" label="模型与员工工具" />
                <el-option value="tools" label="仅用自己的 AI 工具" />
                <el-option value="embed" label="业务页面助手" />
              </LiquidGlassSelect>
              <LiquidGlassSelect v-if="systems.length" v-model="projectCode" filterable aria-label="业务系统" dropdown-title="业务系统"
                placeholder="选择业务系统" :disabled="loading" @change="reload">
                <el-option v-for="system in systems" :key="system.id" :label="system.name" :value="system.projectCode!" />
              </LiquidGlassSelect>
            </div>
            <p class="gs-progress" role="status" aria-live="polite" aria-atomic="true">
              <template v-if="loaded"><strong>{{ progress.doneCount }}</strong><span>/ {{ progress.total }} 已完成</span></template>
              <template v-else>正在检查…</template>
            </p>
          </header>

          <ol class="gs-steps" aria-label="设置步骤">
            <li
              v-for="step in progress.steps"
              :key="step.key"
              class="gs-step"
              :class="loaded ? `is-${step.state}` : 'is-loading'"
              :aria-current="loaded && step.state === 'next' ? 'step' : undefined"
              :data-testid="`gs-step-${step.key}`"
            >
              <component
                :is="loaded ? RouterLink : 'div'"
                :to="loaded ? step.actionPath : undefined"
                class="gs-step__link"
                :aria-label="`${step.order}，${step.title}，${loaded ? STATE_LABELS[step.state] : '检查中'}${step.summary ? `，${step.summary}` : ''}`"
                :title="step.description"
              >
                <span class="gs-step__number" aria-hidden="true">
                  <el-icon v-if="loaded && step.state === 'done'"><Check /></el-icon>
                  <template v-else>{{ step.order }}</template>
                </span>
                <span class="gs-step__copy">
                  <strong>{{ route === 'embed' && step.key === 'employee' ? '页面嵌入' : STEP_NAMES[step.key] }}</strong>
                  <small>
                    {{ !loaded ? '检查中' : route === 'embed' && step.key === 'employee' ? '人工核验' : STATE_LABELS[step.state] }}
                  </small>
                </span>
              </component>
            </li>
          </ol>

          <section class="gs-focus" :class="{ 'is-complete': loaded && progress.allDone }">
            <div class="gs-focus__copy">
              <p class="gs-focus__eyebrow">
                <i aria-hidden="true" />
                {{ !loaded ? '接入准备' : progress.allDone ? '准备就绪' : progress.nextStep ? `下一步 · 第 ${progress.nextStep.order} 步` : '需要确认' }}
              </p>
              <h2 id="gs-setup-title">{{ focusTitle }}</h2>
              <p class="gs-focus__description">{{ focusDescription }}</p>
              <ul v-if="loaded && progress.allDone" class="gs-completed" aria-label="已完成的设置">
                <li v-for="step in progress.steps" :key="step.key"><el-icon aria-hidden="true"><Check /></el-icon>{{ step.summary }}</li>
              </ul>
              <div class="gs-focus__actions">
                <LiquidGlassButton
                  v-if="loaded && progress.nextStep"
                  type="primary"
                  size="large"
                  data-testid="gs-continue"
                  @click="go(progress.nextStep.actionPath)"
                >{{ progress.nextStep.actionLabel }}<el-icon aria-hidden="true"><ArrowRight /></el-icon></LiquidGlassButton>
                <LiquidGlassButton v-else-if="loaded && progress.allDone" type="primary" size="large" @click="go('/dashboard')">查看概览<el-icon aria-hidden="true"><ArrowRight /></el-icon></LiquidGlassButton>
                <LiquidGlassButton v-else :loading="loading" type="primary" size="large" @click="reload">{{ loaded ? '重新检查进度' : '正在检查' }}</LiquidGlassButton>
                <span v-if="loaded && progress.nextStep" class="gs-focus__hint">{{ route === 'embed' && progress.nextStep.key === 'employee' ? '无需生成员工工具连接' : STEP_HINTS[progress.nextStep.key] }}</span>
              </div>
            </div>
            <GettingStartedVisual class="gs-focus__visual" :stage="visualStage" />
          </section>
        </LiquidGlassCard>

        <div class="gs-principles" aria-label="调用保障">
          <div><el-icon aria-hidden="true"><User /></el-icon><span>员工本人的身份</span></div>
          <div><el-icon aria-hidden="true"><Lock /></el-icon><span>写入按配置执行、确认或审批</span></div>
          <div><el-icon aria-hidden="true"><DocumentChecked /></el-icon><span>每次调用有记录</span></div>
        </div>
      </div>

      <SystemCheckPanel class="gs-check" />
    </div>
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ArrowRight, Check, DocumentChecked, Lock, Refresh, User } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassSelect } from '@/components/common/liquid-glass'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import GettingStartedVisual from './GettingStartedVisual.vue'
import SystemCheckPanel from './SystemCheckPanel.vue'
import {
  buildGettingStartedProgress,
  loadGettingStartedFacts,
  type GettingStartedFacts,
  type SetupRoute,
  type GettingStartedStepKey,
  type GettingStartedStepState,
} from './gettingStarted'

const STATE_LABELS: Record<GettingStartedStepState, string> = {
  done: '已完成',
  next: '现在开始',
  todo: '待完成',
  unknown: '暂未确认',
}
const STEP_NAMES: Record<GettingStartedStepKey, string> = {
  model: '连接模型',
  system: '接入系统',
  resources: '业务资源',
  publish: '发布工具集',
  employee: '员工连接',
}
const STEP_HINTS: Record<GettingStartedStepKey, string> = {
  model: '准备一个模型厂商的 API Key',
  system: '支持 Java / Python / Node.js / Go / C# / PHP SDK',
  resources: '可交给 AI 批量接入，也可手动添加',
  publish: '由开发人员或管理人员发布并核对可见范围',
  employee: '由员工生成个人连接，管理员查看连接状态',
}

const router = useRouter()
const loading = ref(false)
const loaded = ref(false)
const route = ref<SetupRoute>('full')
const projectCode = ref('')
const facts = ref<GettingStartedFacts>({ models: [], projects: [], project: null, accepted: null, publication: null, activeEmployeeConnections: null })
const systems = computed(() => facts.value.projects?.filter(item => !!item.projectCode) ?? [])
const progress = computed(() => buildGettingStartedProgress(facts.value, route.value))
const focusTitle = computed(() => {
  if (!loaded.value) return '正在确认接入进度'
  if (progress.value.allDone) return '设置完成，请核对首次查询'
  return progress.value.nextStep?.title ?? '还有一些信息待确认'
})
const focusDescription = computed(() => {
  if (!loaded.value) return '正在读取所选路线和业务系统的接入状态。'
  if (progress.value.allDone) return '请员工在自己的 AI 工具中试一次只读查询，核对业务系统里的数据和调用记录。'
  return progress.value.nextStep?.description ?? '部分接入信息暂时无法获取。请刷新重试，也可以从上方进入对应页面检查。'
})
const visualStage = computed<GettingStartedStepKey>(() => progress.value.allDone ? 'employee' : progress.value.nextStep?.key ?? 'model')

async function reload() {
  if (loading.value) return
  loading.value = true
  try {
    loaded.value = false
    facts.value = await loadGettingStartedFacts(projectCode.value, route.value)
    projectCode.value = facts.value.project?.projectCode ?? ''
    loaded.value = true
  } finally {
    loading.value = false
  }
}

function go(path: string) {
  void router.push(path)
}

onMounted(reload)
</script>

<style scoped lang="scss">
.gs-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 310px;
  align-items: start;
  gap: 20px;
}

.gs-main { display: grid; min-width: 0; gap: 20px; }
.gs-setup { padding: 0; }

.gs-choices {
  display: grid;
  width: min(420px, 100%);
  grid-template-columns: repeat(auto-fit, minmax(min(190px, 100%), 1fr));
  gap: 8px;
  min-width: 0;
  > * { width: 100%; }
}

.gs-route-head {
  flex-wrap: wrap;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 24px 28px 12px;
  color: var(--text-muted);
  font-size: 12px;
}

.gs-progress {
  display: flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  min-height: 24px;
  margin: 0;
  line-height: 20px;

  strong { color: var(--brand-on-surface); font-size: 16px; font-weight: 600; font-variant-numeric: tabular-nums; }
}

.gs-steps {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(155px, 100%), 1fr));
  margin: 0;
  padding: 0 24px 24px;
  list-style: none;
}

.gs-step {
  position: relative;
  min-width: 0;

  &:not(:last-child)::after {
    position: absolute;
    top: 29px;
    right: 6px;
    width: 14px;
    height: 1px;
    background: var(--border-readable);
    content: '';
  }
}

.gs-step__link {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 58px;
  box-sizing: border-box;
  padding: 8px 20px 8px 4px;
  border-radius: var(--radius-md);
  color: var(--text-secondary);
  text-decoration: none;

  &:is(a) {
    cursor: pointer;
    transition: background var(--motion-duration-fast) ease;
    &:hover { background: var(--surface-hover); }
    &:active { background: var(--surface-pressed); }
    &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
  }
}

.gs-step__number {
  display: grid;
  flex: none;
  place-items: center;
  width: 34px;
  height: 34px;
  border: 1px solid var(--border-readable);
  border-radius: 12px;
  color: var(--text-muted);
  font-size: 14px;
  font-variant-numeric: tabular-nums;

  .is-next & {
    border-color: var(--brand-primary);
    background: var(--brand-selected-bg);
    color: var(--brand-on-surface);
    font-weight: 600;
  }

  .is-done & { border-color: var(--status-success-soft); background: var(--status-success-soft); color: var(--status-success); }
}

.gs-step__copy {
  display: grid;
  gap: 4px;
  min-width: 0;

  strong { color: var(--text-primary); font-size: 13px; font-weight: 600; line-height: 1.5; }
  small { color: var(--text-muted); font-size: 11px; line-height: 1.5; }
  .is-next & small { color: var(--brand-on-surface); }
  .is-done & small { color: var(--status-success); }
}

.gs-focus {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  align-items: center;
  gap: 16px;
  min-height: 350px;
  padding: 28px;
  border-top: 1px solid var(--border-divider);
}

.gs-focus__copy { min-width: 0; }

.gs-focus__eyebrow {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0 0 16px;
  color: var(--brand-on-surface);
  font-size: 12px;
  font-weight: 500;

  i { width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
}

.gs-focus h2 {
  margin: 0;
  color: var(--text-primary);
  font-size: clamp(22px, 2vw, 28px);
  font-weight: 600;
  line-height: 1.5;
  letter-spacing: -0.025em;
  text-wrap: balance;
}

.gs-focus__description {
  max-width: 440px;
  min-height: 54px;
  margin: 14px 0 0;
  color: var(--text-secondary);
  font-size: 14px;
  line-height: 1.9;
  text-wrap: balance;
  overflow-wrap: anywhere;
}

.gs-focus__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin-top: 26px;

  .el-icon { margin-left: 8px; }
}

.gs-focus__hint { color: var(--text-muted); font-size: 12px; line-height: 1.7; }

.gs-completed {
  display: grid;
  gap: 8px;
  margin: 16px 0 0;
  padding: 0;
  list-style: none;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.7;

  li { display: flex; align-items: baseline; gap: 7px; }
  .el-icon { flex: none; color: var(--status-success); }
}

.gs-principles {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 16px 28px;
  padding: 2px 16px;
  color: var(--text-on-wallpaper-secondary);
  font-size: 12px;
  text-shadow: var(--text-on-wallpaper-shadow);

  > div { display: flex; align-items: center; gap: 7px; }
  .el-icon { font-size: 15px; }
}

@media (max-width: 1350px) {
  .gs-focus { grid-template-columns: minmax(0, 1fr) 280px; gap: 8px; }
  .gs-focus__visual { transform: scale(0.82); transform-origin: center; }
  .gs-steps { grid-template-columns: repeat(2, minmax(0, 1fr)); row-gap: 8px; }
  .gs-step:nth-child(even)::after { display: none; }
}

@media (max-width: 1180px) {
  .gs-layout { grid-template-columns: minmax(0, 1fr); }
  .gs-focus { grid-template-columns: minmax(0, 1fr) 340px; }
  .gs-focus__visual { transform: none; }
  .gs-steps { grid-template-columns: repeat(auto-fit, minmax(min(155px, 100%), 1fr)); }
  .gs-step:nth-child(even):not(:last-child)::after { display: block; }
}

@media (max-width: 760px) {
  .gs-route-head { padding: 20px 20px 12px; }
  .gs-steps { grid-template-columns: repeat(2, minmax(0, 1fr)); padding: 0 16px 16px; }
  .gs-step:nth-child(even):not(:last-child)::after { display: none; }
  .gs-focus { grid-template-columns: minmax(0, 1fr); min-height: 0; padding: 24px 20px; gap: 24px; }
  .gs-focus__visual { grid-row: 1; }
  .gs-focus__description { min-height: 0; }
}

@media (max-width: 480px) {
  .gs-focus__visual { display: none; }
  .gs-step__link { gap: 7px; padding-right: 8px; }
  .gs-step__number { width: 26px; height: 26px; border-radius: 9px; font-size: 12px; }
  .gs-step:not(:last-child)::after { display: none; }
  .gs-step__copy strong { font-size: 12px; }
  .gs-focus h2 { font-size: 22px; }
  .gs-principles { justify-content: start; gap: 12px; padding-inline: 4px; }
}

@media (prefers-reduced-motion: reduce) {
  .gs-step__link { transition: none; }
}
</style>
